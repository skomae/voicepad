package com.voicepad.app.data

import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Imports a VoicePad notes export — the ZIP [NoteExport] writes (notes.json plus
 * optional `audio/…` recordings), or a bare notes.json — back into this app.
 *
 * The merge is by note id: notes whose id is already here are skipped, the rest
 * are added oldest first. Format and version are checked before anything is
 * touched, and a file that can't be read is reported as an [ImportException]
 * with a message for the user, never a crash.
 *
 * Pure Kotlin (java.util.zip) so the merge and parsing can be unit-tested;
 * nothing here writes to the store — the caller adds the plan's notes.
 */
object NoteImport {
    const val FORMAT = "voicepad-notes"
    const val NOTES_ENTRY = "notes.json"

    /** A recording the archive carries that an imported note needs beside it. */
    data class PendingAudio(val entry: String, val fileName: String)

    /** What an import would add: notes (oldest first) and their recordings. */
    data class Plan(
        val notes: List<Note>,
        val audio: List<PendingAudio>,
        val alreadyPresent: Int,
    ) {
        val imported: Int get() = notes.size

        /** The line shown when the import finishes. */
        fun message(): String =
            "Imported $imported note${if (imported == 1) "" else "s"} ($alreadyPresent already present)"
    }

    /** Something the user needs to know about the file they picked. */
    class ImportException(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true }

    /** A notes.json bigger than this isn't a real export; refuse rather than load it all. */
    private const val MAX_JSON_BYTES = 64L * 1024 * 1024

    /**
     * Parses notes.json text, checking that it is a VoicePad notes export this
     * version understands. Throws [ImportException] with a message for the user.
     */
    fun parseExport(text: String): NoteExport.Export {
        val export = try {
            json.decodeFromString(NoteExport.Export.serializer(), text.removePrefix("\uFEFF"))
        } catch (e: Exception) {
            throw ImportException("That file isn't a VoicePad notes export.")
        }
        if (export.format != FORMAT) throw ImportException("That file isn't a VoicePad notes export.")
        if (export.version != NoteExport.FORMAT_VERSION) {
            throw ImportException(
                if (export.version > NoteExport.FORMAT_VERSION) {
                    "These notes are from a newer version of VoicePad (format ${export.version}); update VoicePad to import them."
                } else {
                    "These notes are in an older format (${export.version}) that this version can't import."
                },
            )
        }
        return export
    }

    /**
     * The notes to add from [export]: ids already in [existingIds] are skipped
     * (counted in [Plan.alreadyPresent]), the rest keep their createdAt order.
     * A note whose `audioPath` names an entry in [availableAudio] gets that
     * recording under a free file name (not one of [takenAudio]).
     */
    fun merge(
        export: NoteExport.Export,
        existingIds: Set<String>,
        availableAudio: Set<String> = emptySet(),
        takenAudio: Set<String> = emptySet(),
    ): Plan {
        val seen = HashSet<String>()
        val taken = takenAudio.toMutableSet()
        val notes = mutableListOf<Note>()
        val audio = mutableListOf<PendingAudio>()
        var present = 0
        for (item in export.notes.sortedBy { it.note.createdAt }) {
            val note = item.note
            if (note.id in existingIds) {
                present++
                continue
            }
            // Two entries with one id: the first wins, the duplicate is dropped.
            if (!seen.add(note.id)) continue
            val entry = item.audioPath?.takeIf { it in availableAudio }
            val fileName = entry?.let { freeName(it, note.id, taken) }
            if (entry != null && fileName != null) {
                taken += fileName
                audio += PendingAudio(entry, fileName)
            }
            notes += settled(note.copy(audioFileName = fileName), hasAudio = fileName != null)
        }
        return Plan(notes, audio, present)
    }

    /**
     * Reads [file] — a VoicePad export ZIP, or a bare notes.json — and copies the
     * recordings its new notes need into [recordingsDir]. Returns the plan to
     * add to the store. Throws [ImportException] with a message for the user.
     */
    fun read(
        file: File,
        existingIds: Set<String>,
        takenAudio: Set<String>,
        recordingsDir: File,
    ): Plan {
        val plan = if (isZip(file)) {
            readZip(file, existingIds, takenAudio)
        } else {
            val text = try {
                file.readText()
            } catch (e: IOException) {
                throw ImportException("Couldn't read the file.")
            }
            merge(parseExport(text), existingIds)
        }
        if (plan.audio.isNotEmpty()) copyAudio(file, recordingsDir, plan)
        return plan
    }

    private fun isZip(file: File): Boolean {
        val head = try {
            file.inputStream().use { input -> ByteArray(2).also { input.read(it) } }
        } catch (e: IOException) {
            throw ImportException("Couldn't read the file.")
        }
        return head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
    }

    private fun readZip(file: File, existingIds: Set<String>, takenAudio: Set<String>): Plan {
        val zip = try {
            ZipFile(file)
        } catch (e: IOException) {
            throw ImportException("That ZIP can't be opened.")
        }
        return zip.use { z ->
            val entries = z.entries().toList().filter { !it.isDirectory }
            val names = entries.map { it.name }.toSet()
            val jsonEntry = entries.firstOrNull { it.name == NOTES_ENTRY }
                ?: throw ImportException("That ZIP has no notes.json, so it isn't a VoicePad notes export.")
            if (jsonEntry.size > MAX_JSON_BYTES) throw ImportException("That notes.json is too large to be a VoicePad export.")
            val text = try {
                z.getInputStream(jsonEntry).use { it.readBytes().decodeToString() }
            } catch (e: IOException) {
                throw ImportException("That ZIP can't be read.")
            }
            merge(parseExport(text), existingIds, availableAudio = names, takenAudio = takenAudio)
        }
    }

    /** Copies each needed recording out of the archive into [dir]; cleans up if one fails. */
    private fun copyAudio(file: File, dir: File, plan: Plan) {
        dir.mkdirs()
        val written = mutableListOf<File>()
        try {
            ZipFile(file).use { zip ->
                for (a in plan.audio) {
                    val entry = zip.getEntry(a.entry)
                        ?: throw ImportException("The recording ${a.entry} is missing from the ZIP.")
                    val target = File(dir, a.fileName)
                    zip.getInputStream(entry).use { input ->
                        target.outputStream().use { out -> input.copyTo(out) }
                    }
                    written += target
                }
            }
        } catch (e: IOException) {
            written.forEach { it.delete() }
            throw ImportException("Couldn't copy the recordings out of the ZIP.")
        } catch (e: ImportException) {
            written.forEach { it.delete() }
            throw e
        }
    }

    /**
     * A file name inside the recordings directory for the recording at [entry]:
     * the archive's own file name, or a prefixed one if that name is taken.
     * Only the base name is kept, so a crafted entry path can't escape the directory.
     */
    private fun freeName(entry: String, id: String, taken: MutableSet<String>): String? {
        val base = entry.substringAfterLast('/').substringAfterLast('\\').trim()
        if (base.isEmpty() || base == "." || base == "..") return null
        if (base !in taken) return base
        val prefix = id.take(8).filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "note" }
        var candidate = "$prefix-$base"
        var n = 1
        while (candidate in taken) candidate = "$prefix-${n++}-$base"
        return candidate
    }

    /**
     * Imported notes are settled for the queue: one with text is DONE (nothing
     * left to retry), one with audio but no text is PENDING so it gets
     * transcribed, and one with neither is DONE and has no audio pointer.
     */
    private fun settled(note: Note, hasAudio: Boolean): Note {
        val base = note.copy(attempts = 0, lastError = null)
        return when {
            !hasAudio -> base.copy(status = TranscriptionStatus.DONE, audioFileName = null)
            note.revisions.isNotEmpty() -> base.copy(status = TranscriptionStatus.DONE)
            else -> base.copy(status = TranscriptionStatus.PENDING)
        }
    }
}
