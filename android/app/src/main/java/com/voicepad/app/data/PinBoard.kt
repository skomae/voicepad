package com.voicepad.app.data

/**
 * The rules behind the pinned-notes screen, kept free of UI so they can be tested:
 * how pinned notes are ordered, filtered by collection, titled and moved.
 */
object PinBoard {
    enum class Sort(val label: String) {
        /** Your own order; notes you haven't placed yet come first, newest pin first. */
        MINE("My order"),
        RECENT("Recently pinned"),
        CREATED("Date recorded"),
    }

    /**
     * Pinned, not archived notes in [sort] order, limited to [collection] when
     * given. With [includeUnpinnedWithTasks], unpinned notes the model found
     * tasks worth showing in join the board too (the "scan all notes" setting);
     * a note whose tasks are all done or dismissed doesn't.
     */
    fun pinned(
        notes: List<Note>,
        sort: Sort,
        collection: String? = null,
        query: String = "",
        includeUnpinnedWithTasks: Boolean = false,
    ): List<Note> {
        val terms = NoteSearch.terms(query)
        return notes
            .filter { (it.pinned || (includeUnpinnedWithTasks && it.hasOpenTasks())) && !it.archived }
            .filter { collection == null || collection in it.collections }
            .filter { note -> terms.isEmpty() || terms.all { t -> searchable(note).contains(t, ignoreCase = true) } }
            .sortedWith(comparator(sort))
    }

    /**
     * Whether the suggestions section should be filled at all: the scan-all-notes
     * setting is on, or the user cued a manual scan ([manualScan]), which reads
     * every note — pinned or not — just like the setting does.
     */
    fun suggestionsShown(scanAllNotes: Boolean, manualScan: Boolean): Boolean = scanAllNotes || manualScan

    /**
     * The board split in two: notes you pinned, in [sort] order, and notes the
     * on-device model suggests (unpinned, with open tasks, newest first). The
     * suggestions only show with [scanAllNotes] on (see [suggestionsShown]) and
     * no collection chosen, since an unpinned note isn't filed anywhere on the board.
     */
    data class Board(val pinned: List<Note>, val suggested: List<Note>) {
        val isEmpty get() = pinned.isEmpty() && suggested.isEmpty()
    }

    fun board(
        notes: List<Note>,
        sort: Sort,
        collection: String? = null,
        query: String = "",
        scanAllNotes: Boolean = false,
    ): Board {
        val all = pinned(notes, sort, collection, query, includeUnpinnedWithTasks = scanAllNotes && collection == null)
        val (mine, found) = all.partition { it.pinned }
        return Board(mine, found.sortedByDescending { it.createdAt })
    }

    /** What unpinning loses, kept so an undo puts a note back in the same place. */
    data class PinSnapshot(val id: String, val pinnedAt: Long?, val pinOrder: Long?)

    /** Snapshots of the pinned notes among [ids], taken just before unpinning them. */
    fun snapshot(notes: List<Note>, ids: Collection<String>): List<PinSnapshot> {
        val set = ids.toSet()
        return notes.filter { it.id in set && it.pinned }.map { PinSnapshot(it.id, it.pinnedAt, it.pinOrder) }
    }

    /** [note] pinned again exactly as [snap] recorded it; other notes are unchanged. */
    fun restore(note: Note, snap: PinSnapshot): Note =
        if (note.id != snap.id) note else note.copy(pinned = true, pinnedAt = snap.pinnedAt, pinOrder = snap.pinOrder)

    /**
     * True when the model found at least one task in this note that is worth
     * showing on the board: visible (not dismissed) and not already done. A
     * note whose tasks are all dealt with shouldn't drag itself onto the board.
     */
    private fun Note.hasOpenTasks(): Boolean =
        extraction?.let { extraction -> NoteTasks.visible(extraction.items).any { task -> !task.done } } == true

    fun comparator(sort: Sort): Comparator<Note> = when (sort) {
        Sort.MINE -> compareBy<Note> { it.pinOrder != null }
            .thenBy { it.pinOrder ?: 0L }
            .thenByDescending { it.pinnedAt ?: 0L }
        Sort.RECENT -> compareByDescending { it.pinnedAt ?: 0L }
        Sort.CREATED -> compareByDescending { it.createdAt }
    }

    /** Every collection used by a pinned note, with how many pinned notes are in it, by name. */
    fun collections(notes: List<Note>): List<Pair<String, Int>> =
        notes.filter { it.pinned && !it.archived }
            .flatMap { it.collections }
            .groupingBy { it }.eachCount()
            .toList()
            .sortedBy { it.first.lowercase() }

    /** Your title, else the first few words of the text. */
    fun title(note: Note, maxWords: Int = 6): String {
        note.title?.takeIf { it.isNotBlank() }?.let { return it }
        val text = note.currentText.ifBlank { note.partialText.orEmpty() }.trim()
        if (text.isEmpty()) return "Untitled note"
        // Languages written without spaces (Mandarin, Japanese) are cut by characters.
        val words = text.split(Regex("\\s+"))
        if (words.size == 1 && text.length > 16) return text.take(16) + "…"
        val head = words.take(maxWords).joinToString(" ").trimEnd(',', '.', ';', ':', '，', '。')
        return if (words.size > maxWords) "$head…" else head
    }

    /** [current] with [name] added (kept once, in order) or removed. */
    fun withCollection(current: List<String>, name: String, member: Boolean): List<String> =
        if (member) (current + name).distinct() else current - name

    /**
     * The ids of [shown] after moving [id] by [delta] places (negative is up),
     * ready for [NoteStore.setPinOrder]. Unchanged when the move would leave the list.
     */
    fun move(shown: List<Note>, id: String, delta: Int): List<String> {
        val ids = shown.map { it.id }.toMutableList()
        val from = ids.indexOf(id)
        val to = from + delta
        if (from < 0 || to !in ids.indices) return ids
        ids.add(to, ids.removeAt(from))
        return ids
    }

    /**
     * Your whole order after reordering the [visible] subset (a collection, say)
     * into [newVisible]: other pinned notes keep their places, and the visible
     * ones fill the slots they held, in their new order.
     */
    fun mergeOrder(allInOrder: List<String>, visible: List<String>, newVisible: List<String>): List<String> {
        val visibleSet = visible.toSet()
        val queue = ArrayDeque(newVisible)
        return allInOrder.map { if (it in visibleSet) queue.removeFirst() else it }
    }

    private fun searchable(note: Note) =
        listOfNotNull(note.title, note.currentText, note.currentTranslation?.english).joinToString("\n") +
            "\n" + note.collections.joinToString(" ")
}
