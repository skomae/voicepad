package com.voicepad.app.data

import com.voicepad.app.audio.WavFile
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NoteMergeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun note(id: String, at: Long, text: String) = Note(
        id = id,
        createdAt = at,
        durationSeconds = 2.0,
        audioFileName = "$id.wav",
        revisions = listOf(Revision(id = "r-$id", text = text, source = RevisionSource.TRANSCRIPTION, engine = "parakeet", language = "en")),
    )

    @Test
    fun `previous is the newest earlier note that isn't archived`() {
        val notes = listOf(
            note("a", 100, "one"),
            note("b", 200, "two").copy(archived = true),
            note("c", 300, "three"),
        )
        assertEquals("a", NoteMerge.previousOf(notes, "c")?.id)
        assertNull(NoteMerge.previousOf(notes, "a"))
        assertNull(NoteMerge.previousOf(notes, "b")) // archived notes aren't merged
        assertNull(NoteMerge.previousOf(notes, "c", skip = setOf("a")))
    }

    @Test
    fun `text joins with a space, and without one between Chinese characters`() {
        assertEquals("I was going to say something", NoteMerge.joinText("I was going to", " say something"))
        assertEquals("我们明天去北京", NoteMerge.joinText("我们明天", "去北京"))
        assertEquals("hello", NoteMerge.joinText("", "hello"))
        assertEquals("hello", NoteMerge.joinText("hello", "  "))
    }

    @Test
    fun `merged note keeps the first note's place and history and adds the joined text`() {
        val a = note("a", 100, "I was going to").copy(pinned = true, pinnedAt = 5, collections = listOf("Work"))
        val b = note("b", 300, "say something").copy(collections = listOf("Ideas", "Work"), title = "Thought")
        val m = NoteMerge.merged(a, b, "joined.wav", joinedAudio = true, splitAtSample = 32_000)

        assertEquals("a", m.id)
        assertEquals(100L, m.createdAt)
        assertEquals("I was going to say something", m.currentText)
        assertEquals(listOf("I was going to", "I was going to say something"), m.revisions.map { it.text })
        assertEquals(RevisionSource.EDIT, m.revisions.last().source)
        assertEquals("en", m.revisions.last().language)
        assertEquals(4.0, m.durationSeconds, 0.0)
        assertEquals("joined.wav", m.audioFileName)
        assertTrue(m.pinned)
        assertEquals(listOf("Work", "Ideas"), m.collections)
        assertEquals("Thought", m.title)
        assertEquals(TranscriptionStatus.DONE, m.status)
        val record = m.merge!!
        assertEquals(32_000, record.splitAtSample)
        assertEquals(a, record.first)
        assertEquals(b, record.second)
    }

    @Test
    fun `finished translations are joined so nothing is re-translated`() {
        val a = note("a", 100, "你好").let {
            it.copy(translation = NoteTranslation("r-a", TranslationStatus.DONE, "zh", "Hello", "nǐ hǎo"))
        }
        val b = note("b", 200, "谢谢").let {
            it.copy(translation = NoteTranslation("r-b", TranslationStatus.DONE, "zh", "thank you", "xiè xie"))
        }
        val m = NoteMerge.merged(a, b, null, joinedAudio = false, splitAtSample = null)
        val t = m.currentTranslation!!
        assertEquals(TranslationStatus.DONE, t.status)
        assertEquals("Hello thank you", t.english)
        assertEquals("nǐ hǎo xiè xie", t.romanization)
        assertEquals("zh", t.language)
        assertFalse(m.needsTranslation(3))

        // One side not translated yet: leave it to the translator.
        val m2 = NoteMerge.merged(a, note("c", 300, "谢谢"), null, joinedAudio = false, splitAtSample = null)
        assertNull(m2.currentTranslation)
    }

    @Test
    fun `notes still recording or waiting for text can't be merged`() {
        val done = note("a", 100, "one")
        assertNull(NoteMerge.blocker(done, note("b", 200, "two")))
        assertNotNull(NoteMerge.blocker(done, note("b", 200, "").copy(status = TranscriptionStatus.RECORDING)))
        assertNotNull(NoteMerge.blocker(done, note("b", 200, "").copy(status = TranscriptionStatus.IN_PROGRESS)))
        assertNotNull(NoteMerge.blocker(done, note("b", 200, "").copy(status = TranscriptionStatus.FAILED)))
        assertNotNull(NoteMerge.blocker(done.copy(archived = true), note("b", 200, "two")))
    }

    @Test
    fun `undo is offered until the text or recording changes`() {
        val m = NoteMerge.merged(note("a", 100, "one"), note("b", 200, "two"), "j.wav", joinedAudio = true, splitAtSample = 10)
        assertTrue(NoteMerge.canUndo(m))
        assertTrue(NoteMerge.canUndo(m.copy(audioFileName = null))) // audio deleted: text can still come apart
        assertFalse(NoteMerge.canUndo(m.withRevision("one two!", RevisionSource.EDIT, null)))
        assertFalse(NoteMerge.canUndo(m.copy(audioFileName = "j.m4a"))) // compressed since
        assertFalse(NoteMerge.canUndo(m.copy(archived = true)))
        assertFalse(NoteMerge.canUndo(note("x", 1, "plain")))

        val (first, second) = NoteMerge.undone(m)
        assertEquals("one", first.currentText)
        assertEquals("two", second.currentText)
    }

    @Test
    fun `merged notes survive a save and reload, and nest`() {
        val store = NoteStore(tmp.root)
        val a = note("a", 100, "one")
        val b = note("b", 200, "two")
        val c = note("c", 300, "three")
        listOf(a, b, c).forEach(store::add)
        val ab = NoteMerge.merged(a, b, null, joinedAudio = false, splitAtSample = null)
        store.replace(listOf("a", "b"), listOf(ab))
        val abc = NoteMerge.merged(ab, c, null, joinedAudio = false, splitAtSample = null)
        store.replace(listOf("a", "c"), listOf(abc))

        val reloaded = NoteStore(tmp.root).notes.value
        assertEquals(listOf("a"), reloaded.map { it.id })
        assertEquals("one two three", reloaded.single().currentText)
        // Undoing the second merge gives back the first merged note, which can itself be undone.
        val (back, _) = NoteMerge.undone(reloaded.single())
        assertEquals("one two", back.currentText)
        assertTrue(NoteMerge.canUndo(back))
    }

    @Test
    fun `older notes without a merge field still load`() {
        val json = Json { ignoreUnknownKeys = true }
        val n = json.decodeFromString<Note>("""{"id":"x","revisions":[{"text":"hi","source":"TRANSCRIPTION"}]}""")
        assertNull(n.merge)
    }

    @Test
    fun `replace keeps the merged note where the first one was`() {
        val store = NoteStore(tmp.root)
        listOf(note("a", 100, "1"), note("b", 200, "2"), note("c", 300, "3"), note("d", 400, "4")).forEach(store::add)
        store.replace(listOf("b", "c"), listOf(note("b", 200, "2 3")))
        assertEquals(listOf("a", "b", "d"), store.notes.value.map { it.id })
    }

    private fun wav(name: String, samples: ShortArray): File {
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { pcm.putShort(it) }
        return File(tmp.root, name).apply { writeBytes(WavFile.header(samples.size * 2L) + pcm.array()) }
    }

    @Test
    fun `recordings join and split back to the same samples`() {
        val a = ShortArray(40_000) { (it % 300).toShort() }
        val b = ShortArray(17_001) { (-(it % 700)).toShort() }
        val joined = File(tmp.root, "j.wav")
        val counts = WavFile.concat(listOf(wav("a.wav", a), wav("b.wav", b)), joined)
        assertEquals(listOf(40_000, 17_001), counts)
        assertEquals(57_001, WavFile.sampleCount(joined))
        assertEquals((57_001 * 2), ByteBuffer.wrap(joined.readBytes(), 40, 4).order(ByteOrder.LITTLE_ENDIAN).int)

        val a2 = File(tmp.root, "a2.wav")
        val b2 = File(tmp.root, "b2.wav")
        WavFile.copyRange(joined, 0, counts[0], a2)
        WavFile.copyRange(joined, counts[0], Int.MAX_VALUE, b2)
        assertTrue(File(tmp.root, "a.wav").readBytes().contentEquals(a2.readBytes()))
        assertTrue(File(tmp.root, "b.wav").readBytes().contentEquals(b2.readBytes()))
        assertFalse(File(tmp.root, "j.wav.part").exists())
    }
}
