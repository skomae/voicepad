package com.voicepad.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NoteImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_764_000_000_000L
    private val json = Json { encodeDefaults = true }

    private fun note(id: String, created: Long, text: String = "note $id", status: TranscriptionStatus = TranscriptionStatus.DONE) = Note(
        id = id,
        createdAt = created,
        status = status,
        revisions = if (text.isEmpty()) emptyList() else listOf(
            Revision(id = "$id-r", text = text, timestamp = created, source = RevisionSource.TRANSCRIPTION),
        ),
    )

    private fun zipOf(
        notes: List<NoteExport.ExportedNote>,
        files: Map<String, ByteArray> = emptyMap(),
        notesJson: String? = null,
    ): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            files.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            notesJson?.let {
                zip.putNextEntry(ZipEntry("notes.json"))
                zip.write(it.toByteArray())
                zip.closeEntry()
            }
            if (notesJson == null) {
                val export = NoteExport.Export(exportedAt = t0, notes = notes)
                zip.putNextEntry(ZipEntry("notes.json"))
                zip.write(json.encodeToString(NoteExport.Export.serializer(), export).toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun fileOf(bytes: ByteArray): File = File(tmp.root, "export-${System.nanoTime()}.zip").apply { writeBytes(bytes) }

    private fun expectImportError(block: () -> Unit): String {
        try {
            block()
        } catch (e: NoteImport.ImportException) {
            return e.message.orEmpty()
        }
        fail("expected an ImportException")
        return ""
    }

    @Test
    fun `round trip skips ids already present and keeps createdAt order`() {
        val a = note("aaaaaaaaaa", t0 + 20)
        val b = note("bbbbbbbbbb", t0 + 10)
        val c = note("cccccccccc", t0 + 30)
        val bytes = ByteArrayOutputStream().also {
            NoteExport.writeZip(it, listOf(a, b, c), includeAudio = false, now = t0) { null }
        }.toByteArray()

        val plan = NoteImport.read(
            file = fileOf(bytes),
            existingIds = setOf("bbbbbbbbbb"),
            takenAudio = emptySet(),
            recordingsDir = tmp.newFolder("recordings"),
        )

        assertEquals(listOf("aaaaaaaaaa", "cccccccccc"), plan.notes.map { it.id })
        assertEquals(1, plan.alreadyPresent)
        assertEquals(2, plan.imported)
        assertEquals("Imported 2 notes (1 already present)", plan.message())
    }

    @Test
    fun `zip audio comes along for new notes only`() {
        val keep = note("aaaaaaaaaa", t0, text = "old")
        val fresh = note("bbbbbbbbbb", t0 + 1, text = "fresh")
        val wav = ByteArray(80) { i -> i.toByte() }
        val dir = tmp.newFolder("src")
        File(dir, "new.wav").writeBytes(wav)
        val bytes = ByteArrayOutputStream().also {
            NoteExport.writeZip(it, listOf(keep, fresh), includeAudio = true, now = t0) { n ->
                if (n.id == "bbbbbbbbbb") File(dir, "new.wav") else null
            }
        }.toByteArray()

        val recordings = tmp.newFolder("recordings")
        val plan = NoteImport.read(
            file = fileOf(bytes),
            existingIds = setOf("aaaaaaaaaa"),
            takenAudio = emptySet(),
            recordingsDir = recordings,
        )

        assertEquals(listOf("bbbbbbbbbb"), plan.notes.map { it.id })
        val name = plan.notes.single().audioFileName!!
        assertTrue(name.endsWith(".wav"))
        assertTrue(File(recordings, name).readBytes().contentEquals(wav))
        assertEquals(1, recordings.listFiles()!!.size)
    }

    @Test
    fun `an audio name already taken falls back to the note id`() {
        val n = note("deadbeef99", t0)
        val entry = "audio/2025-11-24_16-00-00_deadbeef.wav"
        val bytes = zipOf(
            notes = listOf(NoteExport.ExportedNote(n, entry)),
            files = mapOf(entry to ByteArray(10)),
        )
        val recordings = tmp.newFolder("recordings")
        val plan = NoteImport.read(
            file = fileOf(bytes),
            existingIds = emptySet(),
            takenAudio = setOf("2025-11-24_16-00-00_deadbeef.wav"),
            recordingsDir = recordings,
        )
        val name = plan.notes.single().audioFileName!!
        assertEquals("deadbeef-2025-11-24_16-00-00_deadbeef.wav", name)
        assertTrue(File(recordings, name).exists())
    }

    @Test
    fun `bare notes json imports like a zip`() {
        val n = note("cccccccccc", t0)
        val export = NoteExport.Export(exportedAt = t0, notes = listOf(NoteExport.ExportedNote(n)))
        val text = json.encodeToString(NoteExport.Export.serializer(), export)
        val file = File(tmp.root, "notes.json").apply { writeText(text) }

        val plan = NoteImport.read(file, existingIds = emptySet(), takenAudio = emptySet(), recordingsDir = tmp.newFolder("recordings"))

        assertEquals(listOf("cccccccccc"), plan.notes.map { it.id })
        assertEquals("Imported 1 note (0 already present)", plan.message())
    }

    @Test
    fun `other formats and versions are refused with a clear message`() {
        val export = NoteExport.Export(exportedAt = t0, notes = emptyList())

        val other = json.encodeToString(NoteExport.Export.serializer(), export.copy(format = "something-else"))
        assertTrue(expectImportError { NoteImport.parseExport(other) }.contains("isn't a VoicePad notes export"))

        val newer = json.encodeToString(NoteExport.Export.serializer(), export.copy(version = NoteExport.FORMAT_VERSION + 1))
        val newerMsg = expectImportError { NoteImport.parseExport(newer) }
        assertTrue(newerMsg.contains("newer version"))
        assertTrue(newerMsg.contains("${NoteExport.FORMAT_VERSION + 1}"))

        val older = json.encodeToString(NoteExport.Export.serializer(), export.copy(version = 0))
        assertTrue(expectImportError { NoteImport.parseExport(older) }.contains("older format"))

        assertTrue(expectImportError { NoteImport.parseExport("{not json") }.contains("isn't a VoicePad notes export"))
    }

    @Test
    fun `malformed zips and zips without notes json are refused, not crashed on`() {
        val garbage = fileOf("PK\u0003\u0004 not really a zip".toByteArray())
        val recordings = tmp.newFolder("recordings")
        val msg = expectImportError {
            NoteImport.read(garbage, existingIds = emptySet(), takenAudio = emptySet(), recordingsDir = recordings)
        }
        assertTrue(msg.contains("ZIP"))

        val noJson = fileOf(
            ByteArrayOutputStream().also { out ->
                ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(ZipEntry("audio/x.wav"))
                    zip.write(ByteArray(4))
                    zip.closeEntry()
                }
            }.toByteArray(),
        )
        assertTrue(
            expectImportError {
                NoteImport.read(noJson, existingIds = emptySet(), takenAudio = emptySet(), recordingsDir = recordings)
            }.contains("notes.json"),
        )
        assertEquals(0, recordings.listFiles()!!.size)
    }

    @Test
    fun `imported notes are settled for the transcription queue`() {
        val withText = note("aaaaaaaaaa", t0, text = "kept", status = TranscriptionStatus.IN_PROGRESS)
        val noAudio = note("bbbbbbbbbb", t0 + 1, text = "", status = TranscriptionStatus.PENDING)
        val audioNoText = note("cccccccccc", t0 + 2, text = "", status = TranscriptionStatus.RECORDING)
        val entry = "audio/rec_cccccccc.wav"
        val bytes = zipOf(
            notes = listOf(
                NoteExport.ExportedNote(withText),
                NoteExport.ExportedNote(noAudio),
                NoteExport.ExportedNote(audioNoText, entry),
            ),
            files = mapOf(entry to ByteArray(16)),
        )

        val plan = NoteImport.read(fileOf(bytes), emptySet(), emptySet(), tmp.newFolder("recordings"))
        val byId = plan.notes.associateBy { it.id }
        assertEquals(TranscriptionStatus.DONE, byId.getValue("aaaaaaaaaa").status)
        assertEquals(TranscriptionStatus.DONE, byId.getValue("bbbbbbbbbb").status)
        assertNull(byId.getValue("bbbbbbbbbb").audioFileName)
        assertEquals(TranscriptionStatus.PENDING, byId.getValue("cccccccccc").status)
        assertEquals("rec_cccccccc.wav", byId.getValue("cccccccccc").audioFileName)
    }

    @Test
    fun `merge keeps one copy of a duplicated id and the oldest createdAt first`() {
        val dupOld = note("dup", t0)
        val dupNew = dupOld.copy(
            createdAt = t0 + 1,
            revisions = listOf(Revision(id = "dup-r2", text = "second", source = RevisionSource.EDIT)),
        )
        val export = NoteExport.Export(exportedAt = t0, notes = listOf(NoteExport.ExportedNote(dupNew), NoteExport.ExportedNote(dupOld)))
        val plan = NoteImport.merge(export, existingIds = emptySet())
        assertEquals(listOf("dup"), plan.notes.map { it.id })
        assertEquals("note dup", plan.notes.single().currentText)
    }

    @Test
    fun `plan adds to a real store without touching existing notes`() {
        val storeDir = tmp.newFolder("store")
        val store = NoteStore(storeDir)
        val mine = note("mine", t0 + 5, text = "already here")
        store.add(mine)

        val bytes = ByteArrayOutputStream().also {
            NoteExport.writeZip(it, listOf(mine, note("theirs", t0, text = "imported")), includeAudio = false, now = t0) { null }
        }.toByteArray()
        val plan = NoteImport.read(
            file = fileOf(bytes),
            existingIds = store.notes.value.map { it.id }.toSet(),
            takenAudio = emptySet(),
            recordingsDir = store.recordingsDir,
        )
        store.addAll(plan.notes)

        val reopened = NoteStore(storeDir)
        assertEquals(setOf("mine", "theirs"), reopened.notes.value.map { it.id }.toSet())
        assertEquals("already here", reopened.note("mine")!!.currentText)
        assertEquals("imported", reopened.note("theirs")!!.currentText)
        assertEquals(1, plan.alreadyPresent)
    }
}
