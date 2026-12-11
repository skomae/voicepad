package com.voicepad.app.tasks

import com.voicepad.app.data.Note

/**
 * Which note the on-device model reads next for tasks.
 *
 * The newest notes carry the user's current concerns, so the scan queue runs
 * last-in-first-out. And phrases that sound like commands — "remind me to",
 * "calendar appointment", 提醒, 别忘了 — are the strongest signals that a note
 * holds something to do or remember, so notes containing them go to the front
 * of the queue, ahead of newer plain ones.
 */
object TaskSignals {
    /** Phrases that sound like commands. All lowercase; matched case-insensitively. */
    val commandPhrases: List<String> = listOf(
        // Reminders and forgetting
        "remind me", "remind to", "reminder", "remember to", "don't forget", "dont forget", "don't let me forget",
        // Appointments and the calendar
        "appointment", "calendar", "schedule", "reschedule", "booking",
        // Events
        "new event", "add an event", "create an event",
        // Bookings and meetings
        "book a", "book an", "meeting",
        // To-dos
        "set up a", "add to my", "to-do", "todo",
        // Mandarin: 提醒/别忘了/记得 (remind, don't forget, remember), 预约/日历/日程 (appointment, calendar, schedule),
        // 会议/开会 (meeting), 安排 (arrange), 待办/任务 (to-do, task)
        "提醒", "别忘了", "不要忘记", "记得", "预约", "日历", "日程", "会议", "开会", "安排", "待办", "任务",
    )

    /** True when [text] contains any command phrase (case-insensitive; Mandarin is unaffected by casing). */
    fun hasCommandPhrase(text: String): Boolean {
        val lower = text.lowercase()
        return commandPhrases.any { lower.contains(it) }
    }

    /** The command phrases [text] contains, for logging. */
    fun signalsIn(text: String): List<String> {
        val lower = text.lowercase()
        return commandPhrases.filter { lower.contains(it) }
    }

    /**
     * The next note to read for tasks, or null when none needs it: untried
     * (not in [tried]) and passing [Note.needsExtraction]. Notes that sound
     * like commands first, then newest first.
     */
    fun nextToScan(notes: List<Note>, tried: Set<String>, maxAttempts: Int, includeUnpinned: Boolean): Note? =
        notes.filter { (it.id + ":" + it.revisions.lastOrNull()?.id) !in tried && it.needsExtraction(maxAttempts, includeUnpinned) }
            .sortedWith(
                compareByDescending<Note> { hasCommandPhrase(it.currentText) }
                    .thenByDescending { it.createdAt },
            )
            .firstOrNull()
}