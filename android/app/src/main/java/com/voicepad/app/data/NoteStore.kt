package com.voicepad.app.data

import com.voicepad.app.audio.WavFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Persists notes as JSON and audio as WAV files under [baseDir].
 *
 * Notes live in one file per UTC day (`notes/YYYYMMDD.json`, with a `.bak`
 * sibling as crash backup), so a change only rewrites the day it touched
 * instead of the whole history. Each change is written to disk before it is
 * published, so after a crash [recoverAfterRestart] can tell exactly which
 * recordings still need transcription.
 *
 * A `notes.json` from an older version (or from the Mac app) is migrated to
 * day files once, on first start, and kept as `notes.json.deprecated`.
 */
class NoteStore(baseDir: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val legacyIndex = File(baseDir, "notes.json")
    private val notesDir = File(baseDir, "notes")
    val recordingsDir: File = File(baseDir, "recordings").apply { mkdirs() }

    init {
        migrateLegacyIndex()
        notesDir.mkdirs()
    }

    private val _notes = MutableStateFlow(load())
    val notes: StateFlow<List<Note>> = _notes.asStateFlow()

    fun audioFile(note: Note): File? = note.audioFileName?.let { File(recordingsDir, it) }

    fun note(id: String): Note? = _notes.value.firstOrNull { it.id == id }

    fun add(note: Note) = mutate { it + note }

    /** Adds several notes in one save (each touched day file written once, synchronously). */
    fun addAll(notes: List<Note>) {
        if (notes.isNotEmpty()) mutate { it + notes }
    }

    /** Applies [transform] to one note and saves. */
    fun update(id: String, transform: (Note) -> Note) = mutate { list ->
        list.map { if (it.id == id) transform(it) else it }
    }

    /**
     * Appends a revision unless the text is unchanged. Text the user wrote or
     * restored is final: the note is marked done, so no pending or retried
     * transcription comes along later and replaces it.
     */
    fun addRevision(id: String, text: String, source: RevisionSource, engine: String? = null) {
        update(id) { note -> note.withRevision(text, source, engine).settledIfByUser(source) }
        if (source == RevisionSource.EDIT || source == RevisionSource.RESTORE) userRevised(id)
    }

    fun restore(id: String, revision: Revision) {
        update(id) {
            it.withRevision(revision.text, RevisionSource.RESTORE, revision.engine, revision.language)
                .settledIfByUser(RevisionSource.RESTORE)
        }
        userRevised(id)
    }

    /** Told about every edit or restore the user makes (the final-pass log learns from them). */
    var onUserRevision: ((Note) -> Unit)? = null

    private fun userRevised(id: String) {
        note(id)?.let { onUserRevision?.invoke(it) }
    }

    private fun Note.settledIfByUser(source: RevisionSource): Note =
        if (source == RevisionSource.EDIT || source == RevisionSource.RESTORE) {
            copy(status = TranscriptionStatus.DONE, lastError = null, partialText = null)
        } else {
            this
        }

    fun setPinned(id: String, pinned: Boolean) = setPinned(listOf(id), pinned)

    /** Pins or unpins several notes in one save. Unpinning drops a note's place in your order. */
    fun setPinned(ids: Collection<String>, pinned: Boolean) {
        val set = ids.toSet()
        val now = System.currentTimeMillis()
        mutate { list ->
            list.map {
                when {
                    it.id !in set || it.pinned == pinned -> it
                    pinned -> it.copy(pinned = true, pinnedAt = now, pinOrder = null)
                    else -> it.copy(pinned = false, pinnedAt = null, pinOrder = null)
                }
            }
        }
    }

    /** Undoes an unpin: the notes go back with their pin time and place in your order. */
    fun restorePins(snapshots: List<PinBoard.PinSnapshot>) {
        val byId = snapshots.associateBy { it.id }
        mutate { list -> list.map { n -> byId[n.id]?.let { PinBoard.restore(n, it) } ?: n } }
    }

    /** Sets or clears (blank) a note's own title. */
    fun setTitle(id: String, title: String?) = update(id) {
        it.copy(title = title?.trim()?.takeIf(String::isNotEmpty))
    }

    /** Adds [collection] to (or removes it from) every note in [ids]. */
    fun setInCollection(ids: Collection<String>, collection: String, member: Boolean) {
        val name = collection.trim()
        if (name.isEmpty()) return
        val set = ids.toSet()
        mutate { list -> list.map { if (it.id in set) it.copy(collections = PinBoard.withCollection(it.collections, name, member)) else it } }
    }

    /** Renames a collection on every note; renaming onto an existing name merges the two. */
    fun renameCollection(from: String, to: String) {
        val name = to.trim()
        if (name.isEmpty() || name == from) return
        mutate { list ->
            list.map { note ->
                if (from !in note.collections) note
                else note.copy(collections = PinBoard.withCollection(note.collections - from, name, true))
            }
        }
    }

    /** Removes a collection from every note. The notes stay pinned. */
    fun deleteCollection(name: String) = mutate { list ->
        list.map { if (name in it.collections) it.copy(collections = it.collections - name) else it }
    }

    /** Saves [orderedIds] as your order of pinned notes. */
    fun setPinOrder(orderedIds: List<String>) {
        val order = orderedIds.withIndex().associate { (i, id) -> id to i.toLong() }
        mutate { list -> list.map { n -> order[n.id]?.let { n.copy(pinOrder = it) } ?: n } }
    }

    /**
     * Swaps the notes in [ids] for [replacements] in one save, at the place of
     * the first of them (merge and its undo). Audio files are the caller's.
     */
    fun replace(ids: Collection<String>, replacements: List<Note>) {
        val set = ids.toSet()
        mutate { list ->
            val at = list.indexOfFirst { it.id in set }
            if (at < 0) list
            else list.take(at).filterNot { it.id in set } + replacements + list.drop(at).filterNot { it.id in set }
        }
    }

    /** Deletes several notes and their audio in one save. */
    fun deleteMany(ids: Collection<String>) {
        val set = ids.toSet()
        _notes.value.filter { it.id in set }.forEach { audioFile(it)?.delete() }
        mutate { list -> list.filterNot { it.id in set } }
    }

    /** Deletes the note and its audio file. */
    fun delete(id: String) {
        note(id)?.let { audioFile(it)?.delete() }
        mutate { list -> list.filterNot { it.id == id } }
    }

    /** Deletes the audio of these notes and keeps their text: the recording is gone, the words aren't. */
    fun deleteAudio(ids: Collection<String>) {
        val set = ids.toSet()
        val withAudio = _notes.value.filter { it.id in set && it.audioFileName != null }
        if (withAudio.isEmpty()) return
        withAudio.forEach { audioFile(it)?.delete() }
        mutate { list -> list.map { if (it.id in set) it.copy(audioFileName = null) else it } }
    }

    /**
     * Run once at startup, before anything records or transcribes. Repairs
     * whatever an unexpected exit left behind:
     * - a note still RECORDING: the app died mid-recording, so fix the WAV
     *   header from what reached disk and queue it for transcription;
     * - a note still IN_PROGRESS: the app died during a model run (possibly
     *   the model crashed it), so mark it FAILED rather than silently
     *   retrying forever;
     * - an older note saved before statuses existed, with audio but no text:
     *   queue it.
     */
    fun recoverAfterRestart() = mutate { list ->
        list.mapNotNull { note ->
            val audio = audioFile(note)
            when {
                note.status == TranscriptionStatus.RECORDING -> {
                    val duration = audio?.let { WavFile.repair(it) } ?: 0.0
                    if (duration < MIN_SECONDS && note.partialText.isNullOrBlank()) {
                        audio?.delete()
                        null // nothing was said before the app died
                    } else {
                        note.copy(status = TranscriptionStatus.PENDING, durationSeconds = duration)
                    }
                }
                note.status == TranscriptionStatus.IN_PROGRESS -> note.copy(
                    status = if (note.revisions.isEmpty()) TranscriptionStatus.FAILED else TranscriptionStatus.DONE,
                    lastError = "The app closed while transcribing this recording.",
                )
                note.status == TranscriptionStatus.DONE && note.revisions.isEmpty() && audio?.exists() == true ->
                    note.copy(status = TranscriptionStatus.PENDING)
                else -> note
            }
        }
    }

    @Synchronized
    private fun mutate(transform: (List<Note>) -> List<Note>) {
        val previous = _notes.value
        val updated = transform(previous)
        save(previous, updated)
        _notes.value = updated
    }

    // ------------------------------------------------------------------
    // Migration from the old single notes.json
    // ------------------------------------------------------------------

    /**
     * Splits a `notes.json` from an older version into day files, keeping it
     * as `notes.json.deprecated` so a rollback still works. Never overwrites
     * day files that already exist.
     */
    private fun migrateLegacyIndex() {
        if (!legacyIndex.exists()) return
        if (notesDir.isDirectory && notesDir.listFiles()?.any { it.name.endsWith(".json") } == true) return
        // The old store kept the previous version as notes.json.bak: use it
        // when the main file is torn rather than losing the whole history.
        val legacy = decodeNotes(legacyIndex) ?: decodeNotes(File(legacyIndex.path + ".bak")) ?: return
        notesDir.mkdirs()
        legacy.groupBy { dayKey(it.createdAt) }.forEach { (day, dayNotes) -> writeDay(day, dayNotes) }
        File(legacyIndex.path + ".deprecated").delete()
        legacyIndex.renameTo(File(legacyIndex.path + ".deprecated"))
        File(legacyIndex.path + ".bak").delete()
    }

    // ------------------------------------------------------------------
    // Load / save
    // ------------------------------------------------------------------

    private fun load(): List<Note> {
        val files = notesDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") && !it.name.endsWith(".bak") && !it.name.endsWith(".tmp") }
            ?.sortedBy { it.name }
            ?: return emptyList()
        val out = mutableListOf<Note>()
        for (file in files) {
            // A corrupt day file falls back to its own backup, not to losing the day.
            val dayNotes = decodeNotes(file) ?: decodeNotes(File(file.path + ".bak")) ?: continue
            out += dayNotes
        }
        return out
    }

    private fun decodeNotes(file: File): List<Note>? {
        if (!file.exists()) return null
        return try {
            json.decodeFromString<List<Note>>(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Writes every day whose notes changed between [previous] and [updated].
     * Untouched days are never re-encoded, so a live commit costs one day's
     * file rather than the whole history.
     */
    private fun save(previous: List<Note>, updated: List<Note>) {
        val before = previous.groupBy { dayKey(it.createdAt) }
        val after = updated.groupBy { dayKey(it.createdAt) }
        val changed = (before.keys + after.keys).filter { before[it].orEmpty() != after[it].orEmpty() }
        for (day in changed) writeDay(day, after[day].orEmpty())
    }

    /**
     * Atomically writes one day's file (synchronously: a crash right after a
     * change must leave the change on disk). The previous file becomes the
     * `.bak` sibling by rename, which is as crash-safe as a copy and free.
     */
    private fun writeDay(day: String, dayNotes: List<Note>) {
        val target = File(notesDir, "$day.json")
        val bak = File(notesDir, "$day.json.bak")
        if (dayNotes.isEmpty()) {
            target.delete()
            bak.delete()
            return
        }
        val tmp = File(notesDir, "$day.json.tmp")
        tmp.outputStream().use { out ->
            out.write(json.encodeToString(dayNotes).toByteArray())
            out.fd.sync()
        }
        if (target.exists()) {
            bak.delete()
            target.renameTo(bak)
        }
        check(tmp.renameTo(target)) { "Could not save notes." }
    }

    companion object {
        const val MIN_SECONDS = 1.0

        private val DAY_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd")

        /** The UTC calendar day of [createdAt], as the day file's name. */
        private fun dayKey(createdAt: Long): String =
            Instant.ofEpochMilli(createdAt).atZone(ZoneOffset.UTC).toLocalDate().format(DAY_FORMAT)
    }
}

/**
 * Adds a model's transcription without ever losing what the user wrote:
 * - an empty result never replaces existing text;
 * - an automatic result (after stop/split, or a queued retry) that arrives
 *   after the user edited the note goes into the history *behind* their
 *   edits, so their text stays current. A re-transcription they asked for
 *   ([userRequested]) becomes current as usual.
 */
fun Note.withTranscription(
    text: String,
    source: RevisionSource,
    engine: String?,
    language: String?,
    userRequested: Boolean = false,
): Note {
    val trimmed = text.trim()
    if (trimmed.isEmpty() && currentText.isNotBlank()) return this
    val userEdits = revisions.takeLastWhile { it.source == RevisionSource.EDIT || it.source == RevisionSource.RESTORE }
    if (userRequested || userEdits.isEmpty()) return withRevision(trimmed, source, engine, language)
    val machine = Revision(text = trimmed, source = source, engine = engine, language = language)
    return copy(revisions = revisions.dropLast(userEdits.size) + machine + userEdits)
}

fun Note.withRevision(text: String, source: RevisionSource, engine: String?, language: String? = null): Note {
    val trimmed = text.trim()
    if (revisions.isNotEmpty() && currentText == trimmed) return this
    return copy(revisions = revisions + Revision(text = trimmed, source = source, engine = engine, language = language))
}
