package com.voicepad.app.data

import com.voicepad.app.data.PinBoard.Sort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PinBoardTest {
    private fun note(
        id: String, text: String = "note $id", pinnedAt: Long? = 1, pinOrder: Long? = null,
        created: Long = 0, collections: List<String> = emptyList(), title: String? = null, archived: Boolean = false,
    ) = Note(
        id = id, createdAt = created, pinned = pinnedAt != null, pinnedAt = pinnedAt, pinOrder = pinOrder,
        collections = collections, title = title, archived = archived,
        revisions = listOf(Revision(text = text, source = RevisionSource.TRANSCRIPTION)),
    )

    private fun ids(list: List<Note>) = list.map { it.id }

    @Test
    fun `my order puts unplaced pins first, newest first, then placed ones in order`() {
        val notes = listOf(
            note("a", pinnedAt = 10, pinOrder = 1),
            note("b", pinnedAt = 20, pinOrder = 0),
            note("c", pinnedAt = 30),
            note("d", pinnedAt = 40),
            note("unpinned", pinnedAt = null),
            note("archived", pinnedAt = 50, archived = true),
        )
        assertEquals(listOf("d", "c", "b", "a"), ids(PinBoard.pinned(notes, Sort.MINE)))
        assertEquals(listOf("d", "c", "b", "a"), ids(PinBoard.pinned(notes, Sort.RECENT)))
    }

    @Test
    fun `filters by collection and search across title, text and collection`() {
        val notes = listOf(
            note("a", text = "buy oat milk", collections = listOf("Groceries")),
            note("b", text = "ship the widget", collections = listOf("Work"), title = "Release plan"),
            note("c", text = "call the dentist"),
        )
        assertEquals(listOf("a"), ids(PinBoard.pinned(notes, Sort.MINE, collection = "Groceries")))
        assertEquals(listOf("b"), ids(PinBoard.pinned(notes, Sort.MINE, query = "release")))
        assertEquals(listOf("b"), ids(PinBoard.pinned(notes, Sort.MINE, query = "work")))
        assertEquals(listOf(Pair("Groceries", 1), Pair("Work", 1)), PinBoard.collections(notes))
    }

    @Test
    fun `titles fall back to the first words`() {
        assertEquals("Mine", PinBoard.title(note("a", title = "Mine")))
        assertEquals("one two three", PinBoard.title(note("a", text = "one two three")))
        assertEquals("one two three four five six…", PinBoard.title(note("a", text = "one two three four five six seven.")))
        assertEquals("这个功能还可以但是就是有点慢然后…", PinBoard.title(note("a", text = "这个功能还可以但是就是有点慢然后那个结果有时候不对")))
    }

    @Test
    fun `moving within a collection keeps other pins in place`() {
        val all = listOf("a", "x", "b", "y", "c")
        val visible = listOf("a", "b", "c")
        val shown = visible.map { note(it) }
        val moved = PinBoard.move(shown, "c", -1)
        assertEquals(listOf("a", "c", "b"), moved)
        assertEquals(listOf("a", "x", "c", "y", "b"), PinBoard.mergeOrder(all, visible, moved))
        assertEquals(visible, PinBoard.move(shown, "a", -1))
    }

    @Test
    fun `store files, renames and deletes collections, and unpinning drops the order`() {
        val dir = Files.createTempDirectory("pinboard").toFile()
        try {
            val store = NoteStore(dir)
            listOf("a", "b").forEach { store.add(note(it)) }
            store.setInCollection(listOf("a", "b"), " Work ", true)
            store.setInCollection(listOf("b"), "Home", true)
            store.renameCollection("Work", "Home")
            assertEquals(listOf("Home"), store.note("a")!!.collections)
            assertEquals(listOf("Home"), store.note("b")!!.collections)
            store.setPinOrder(listOf("b", "a"))
            assertEquals(0L, store.note("b")!!.pinOrder)
            store.setPinned(listOf("b"), false)
            assertEquals(null, store.note("b")!!.pinOrder)
            store.deleteCollection("Home")
            assertEquals(emptyList<String>(), store.note("a")!!.collections)
            store.setTitle("a", "  ")
            assertEquals(null, store.note("a")!!.title)
            // Survives a reload from disk.
            store.setTitle("a", "Kept")
            assertEquals("Kept", NoteStore(dir).note("a")!!.title)
        } finally {
            File(dir.path).deleteRecursively()
        }
    }

    private fun withTask(n: Note, done: Boolean = false) = n.copy(
        extraction = NoteExtraction(
            revisionId = n.revisions.last().id,
            status = ExtractionStatus.DONE,
            items = listOf(NoteTask(kind = TaskKind.TODO, text = "call mum", done = done)),
        ),
    )

    @Test
    fun `board keeps pins apart from the model's suggestions`() {
        val notes = listOf(
            note("pin", pinnedAt = 5),
            withTask(note("old", pinnedAt = null, created = 1)),
            withTask(note("new", pinnedAt = null, created = 2)),
            withTask(note("done", pinnedAt = null, created = 3), done = true),
            note("plain", pinnedAt = null),
        )
        val board = PinBoard.board(notes, Sort.MINE, scanAllNotes = true)
        assertEquals(listOf("pin"), ids(board.pinned))
        assertEquals(listOf("new", "old"), ids(board.suggested))
        // Off, or inside a collection, there are no suggestions.
        assertEquals(emptyList<String>(), ids(PinBoard.board(notes, Sort.MINE, scanAllNotes = false).suggested))
        assertEquals(emptyList<String>(), ids(PinBoard.board(notes, Sort.MINE, collection = "Work", scanAllNotes = true).suggested))
    }

    @Test
    fun `suggestions show with the scan setting on or a manual scan cued`() {
        assertTrue(PinBoard.suggestionsShown(scanAllNotes = true, manualScan = false))
        assertTrue(PinBoard.suggestionsShown(scanAllNotes = false, manualScan = true))
        assertTrue(PinBoard.suggestionsShown(scanAllNotes = true, manualScan = true))
        assertFalse(PinBoard.suggestionsShown(scanAllNotes = false, manualScan = false))
    }

    @Test
    fun `undoing an unpin puts the note back in its place`() {
        val dir = Files.createTempDirectory("pinboard").toFile()
        try {
            val store = NoteStore(dir)
            store.add(note("a", pinnedAt = 10))
            store.add(note("b", pinnedAt = 20))
            store.setPinOrder(listOf("b", "a"))
            val snap = PinBoard.snapshot(store.notes.value, listOf("a", "missing"))
            assertEquals(1, snap.size)
            store.setPinned("a", false)
            assertEquals(false, store.note("a")!!.pinned)
            store.restorePins(snap)
            val a = store.note("a")!!
            assertEquals(true, a.pinned)
            assertEquals(10L, a.pinnedAt)
            assertEquals(1L, a.pinOrder)
            assertEquals(listOf("b", "a"), ids(PinBoard.pinned(store.notes.value, Sort.MINE)))
        } finally {
            File(dir.path).deleteRecursively()
        }
    }
}
