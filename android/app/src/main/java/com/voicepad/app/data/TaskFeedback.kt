package com.voicepad.app.data

import kotlinx.serialization.Serializable

/**
 * What the user swiped away, remembered by content rather than by id.
 *
 * Item ids are regenerated every time a note is extracted again, so a dismissal has to be
 * keyed by the folded words or the same wrong task comes back on the next run. A whole-note
 * dismissal is keyed by the note id and stops extraction for that revision entirely — 54% of
 * notes that a human calls empty still produce items, so a "nothing here" note is worth never
 * reading again.
 *
 * These dismissals are also the honest training signal: (note, item, dismissed) pairs, kept
 * for the day a gate is worth training.
 */
@Serializable
data class TaskFeedback(
    val dismissedNotes: Set<String> = emptySet(),
    val dismissedItems: Set<String> = emptySet(),
) {

    fun isNoteDismissed(noteId: String): Boolean = noteId in dismissedNotes

    fun isItemDismissed(task: NoteTask): Boolean = keyOf(task) in dismissedItems

    /** True when this item should not be shown for [noteId]. */
    fun hides(noteId: String, task: NoteTask): Boolean =
        isNoteDismissed(noteId) || isItemDismissed(task) || task.dismissed

    /** The items of [noteId] that survive the feedback, in order. */
    fun visible(noteId: String, items: List<NoteTask>): List<NoteTask> =
        if (isNoteDismissed(noteId)) emptyList() else items.filterNot { hides(noteId, it) }

    fun dismissItem(task: NoteTask): TaskFeedback =
        copy(dismissedItems = dismissedItems + keyOf(task))

    fun dismissNote(noteId: String): TaskFeedback = copy(dismissedNotes = dismissedNotes + noteId)

    fun undismissNote(noteId: String): TaskFeedback = copy(dismissedNotes = dismissedNotes - noteId)

    /** Forget every dismissal attached to one item, e.g. after an undo. */
    fun undismissItem(task: NoteTask): TaskFeedback =
        copy(dismissedItems = dismissedItems - keyOf(task))

    companion object {
        /**
         * Content key: the folded text only. Kind is left out on purpose — a model that calls
         * the same words a REMINDER on one run and a TODO on the next did not produce a new
         * task, and the user's "no" should still hold.
         */
        fun keyOf(task: NoteTask): String = TaskConfidence.foldForKey(task.text)

        /** Keep at most [limit] keys, oldest dropped first, so the set cannot grow forever. */
        fun trim(feedback: TaskFeedback, limit: Int = 2000): TaskFeedback =
            if (feedback.dismissedNotes.size + feedback.dismissedItems.size <= limit) feedback
            else feedback.copy(
                dismissedNotes = feedback.dismissedNotes.toList().takeLast(limit / 2).toSet(),
                dismissedItems = feedback.dismissedItems.toList().takeLast(limit / 2).toSet(),
            )
    }
}

/** Buckets with the items that belong to them, ready to render. */
data class TaskBuckets(val high: List<NoteTask>, val medium: List<NoteTask>, val low: List<NoteTask>) {
    val all: List<NoteTask> get() = high + medium + low
    val total: Int get() = high.size + medium.size + low.size
    val isEmpty: Boolean get() = total == 0

    companion object {
        fun of(scored: List<TaskConfidence.Scored>): TaskBuckets = TaskBuckets(
            high = scored.filter { it.bucket == TaskConfidence.Bucket.HIGH }.map { it.task },
            medium = scored.filter { it.bucket == TaskConfidence.Bucket.MEDIUM }.map { it.task },
            low = scored.filter { it.bucket == TaskConfidence.Bucket.LOW }.map { it.task },
        )
    }
}
