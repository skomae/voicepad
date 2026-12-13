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
    /**
     * A note needs at least this many content units to hold anything. One word is a breath,
     * not a task: "Yeah.", "Mm-hmm.", "This is a test." Measured on the user's 2 227 notes this
     * floor skips 549 (24.7%) of them and loses no task from the hand-labelled bench.
     */
    const val MIN_CONTENT_UNITS = 2

    /** Sounds and words that carry no task: counted out before the floor is applied. */
    private val EMPTY_WORDS = setOf(
        "um", "uh", "er", "ah", "hmm", "mm", "mmhmm", "ok", "okay", "yeah", "yep", "no", "oh",
        "so", "well", "like", "you", "i", "me", "my", "we", "a", "an", "the", "to", "of", "in", "on", "at", "it",
        "is", "are", "was", "be", "do", "does", "did", "and", "but", "this", "that", "there",
    )

    /**
     * Words and Chinese characters that actually say something. A Latin word is one unit, a
     * Han character is one unit, so "买牛奶" counts 3 and "This is a test." counts 1.
     */
    fun contentUnits(text: String): Int {
        val han = text.count { it in '\u4e00'..'\u9fff' }
        val latin = Regex("[A-Za-z0-9']+").findAll(text)
            .count { it.value.lowercase() !in EMPTY_WORDS }
        return han + latin
    }

    /**
     * False for notes too thin to hold a task; the model is never woken for them.
     *
     * A command phrase overrides the floor: "Appointment." is one content unit and is exactly
     * the kind of note this feature exists for, while "Yeah." stays out. Measured on the bench,
     * items from notes containing one of these phrases are 74% right against 32% for the rest.
     */
    fun hasEnoughText(text: String): Boolean =
        contentUnits(text) >= MIN_CONTENT_UNITS || hasCommandPhrase(text) || hasLooseCue(text)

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

    /**
     * Phrases that have earned their place on the corpus: "Remind me to…" and "Appointment
     * with…" produced real items on the user's own notes; "meeting", "calendar" and "event"
     * mostly turned up inside work transcripts and app notes about this very feature.
     */
    val strongPhrases: List<String> = listOf(
        "remind me", "remind to", "reminder", "remember to", "don't forget", "dont forget",
        "appointment", "提醒", "别忘了", "不要忘记", "记得", "预约",
    )

    /** Context words. Useful for ordering, not on their own a sign of a task. */
    val weakPhrases: List<String> = commandPhrases.filterNot { it in strongPhrases }

    /**
     * Verbs and clock words that mark a note as worth reading, without claiming what is in it:
     * "call", "buy", "send", "Friday", "明天". Chosen for recall, not trust — notes matching only
     * these still average 20% precision, but they carry roughly a fifth of the real items, so
     * they belong in front of the queue and nowhere near the confidence score.
     */
    val loosePhrases: List<String> = listOf(
        "call", "email", "send", "pay", "order", "buy", "fix", "renew", "submit", "prepare",
        "review", "check", "pick up", "drop off", "follow up", "today", "tomorrow", "tonight",
        "next week", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "今天", "明天", "后天", "下周", "早上", "下午", "晚上",
    )

    /**
     * True when [phrase] appears in [lower] as a whole word. Substring matching is wrong here:
     * "Disappointment" contains "appointment", and the model then listed Anger and Frustration
     * as to-dos. Mandarin has no word boundaries, so those phrases stay substring matches.
     */
    private fun containsPhrase(lower: String, phrase: String): Boolean =
        if (phrase.all { it.code < 128 }) {
            Regex("\\b" + Regex.escape(phrase) + "\\b").containsMatchIn(lower)
        } else {
            lower.contains(phrase)
        }

    /** True when [text] contains any command phrase (case-insensitive; Mandarin is unaffected by casing). */
    fun hasCommandPhrase(text: String): Boolean {
        val lower = text.lowercase()
        return commandPhrases.any { containsPhrase(lower, it) }
    }

    /** The phrases measured to predict a real item; what the scan queue should read first. */
    fun hasStrongCue(text: String): Boolean {
        val lower = text.lowercase()
        return strongPhrases.any { containsPhrase(lower, it) }
    }

    /** Worth reading before undifferentiated notes; says nothing about what will be found. */
    fun hasLooseCue(text: String): Boolean {
        val lower = text.lowercase()
        return loosePhrases.any { containsPhrase(lower, it) }
    }

    /** The command phrases [text] contains, for logging. */
    fun signalsIn(text: String): List<String> {
        val lower = text.lowercase()
        return commandPhrases.filter { containsPhrase(lower, it) }
    }

    /**
     * Every note still to read for tasks, in the order the model takes them:
     * untried (not in [tried]) and passing [Note.needsExtraction]. Notes that
     * sound like commands first, then newest first. A manual "scan all" walks
     * the same queue with [includeUnpinned].
     */
    fun queue(notes: List<Note>, tried: Set<String>, maxAttempts: Int, includeUnpinned: Boolean): List<Note> =
        notes.filter {
            (it.id + ":" + it.revisions.lastOrNull()?.id) !in tried &&
                it.needsExtraction(maxAttempts, includeUnpinned) &&
                hasEnoughText(it.currentText)
        }
            // strong cue, then context words, then the loose verbs/clock words, then newest
            .sortedWith(
                compareByDescending<Note> { hasStrongCue(it.currentText) }
                    .thenByDescending { hasCommandPhrase(it.currentText) }
                    .thenByDescending { hasLooseCue(it.currentText) }
                    .thenByDescending { it.createdAt },
            )

    /** The next note to read for tasks, or null when none needs it (the head of [queue]). */
    fun nextToScan(notes: List<Note>, tried: Set<String>, maxAttempts: Int, includeUnpinned: Boolean): Note? =
        queue(notes, tried, maxAttempts, includeUnpinned).firstOrNull()

    /** Why [text] sits where it does in the queue, in words for the activity view. */
    fun reason(text: String): String {
        val lower = text.lowercase()
        strongPhrases.firstOrNull { containsPhrase(lower, it) }?.let { return "says “$it”" }
        commandPhrases.firstOrNull { containsPhrase(lower, it) }?.let { return "mentions “$it”" }
        loosePhrases.firstOrNull { containsPhrase(lower, it) }?.let { return "has “$it” in it" }
        return "newest first"
    }
}
