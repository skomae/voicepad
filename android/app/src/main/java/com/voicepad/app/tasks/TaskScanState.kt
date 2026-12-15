package com.voicepad.app.tasks

/** One note the model just read for tasks, for the activity view. */
data class TaskRead(
    val noteId: String,
    val title: String,
    val reason: String,
    val millis: Long,
    val found: Int,
    val failed: Boolean,
)

/**
 * What the task reader is doing, so the pinned screen can show it: which note
 * it is reading and why that one, what it just read and how long each took,
 * and why it stopped when it did.
 */
data class TaskScanState(
    /** The user asked to read every note once ("Scan all"), not just pinned ones. */
    val manual: Boolean = false,
    val currentNoteId: String? = null,
    val currentTitle: String? = null,
    val currentReason: String? = null,
    val startedAt: Long? = null,
    /** Notes read since the reader last started. */
    val readThisRun: Int = 0,
    /** The last few reads, newest first. */
    val recent: List<TaskRead> = emptyList(),
    /** Why the reader isn't running when there is work left, in words; null when it isn't held back. */
    val paused: String? = null,
) {
    val running get() = currentNoteId != null

    /** Average time per note over [recent] reads, or null before the first. */
    val averageMillis: Long? get() = recent.takeIf { it.isNotEmpty() }?.map { it.millis }?.average()?.toLong()

    fun withRead(read: TaskRead, keep: Int = 8) = copy(
        currentNoteId = null, currentTitle = null, currentReason = null, startedAt = null,
        readThisRun = readThisRun + 1,
        recent = (listOf(read) + recent).take(keep),
    )
}
