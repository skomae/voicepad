package com.voicepad.app.data

import com.voicepad.app.llm.TaskPrompt
import kotlinx.serialization.Serializable
import java.util.TimeZone
import java.util.UUID

@Serializable
enum class TaskKind(val label: String) {
    TODO("To-do"),
    REMINDER("Reminder"),
    EVENT("Event"),
}

/** One thing to do or remember, found in a pinned note by the on-device model. */
@Serializable
data class NoteTask(
    val id: String = UUID.randomUUID().toString(),
    val kind: TaskKind,
    val text: String,
    /** The time words as the speaker said them ("tomorrow at 3"), when there were any. */
    val whenPhrase: String? = null,
    /** [whenPhrase] resolved from when the note was recorded; null when it couldn't be read. */
    val at: Long? = null,
    /** False when [at] is a day with no time of day (its midnight). */
    val hasTime: Boolean = false,
    val done: Boolean = false,
    /** Hidden by you: a wrong find, or one you don't want. */
    val dismissed: Boolean = false,
    /** When a reminder notification is set for, if you set one. */
    val reminderAt: Long? = null,
)

@Serializable
enum class ExtractionStatus { PENDING, DONE, FAILED }

/** What the model found in one revision of a note; a newer revision makes it stale. */
@Serializable
data class NoteExtraction(
    val revisionId: String,
    val status: ExtractionStatus,
    val items: List<NoteTask> = emptyList(),
    val attempts: Int = 0,
    val error: String? = null,
    /** The model that found them, for the label. */
    val model: String? = null,
)

/**
 * The rules between the model's reply and what a pinned card shows, kept free of
 * Android so they can be tested: which lines are believed, how times are read,
 * and what carries over when a note's text changes and is read again.
 */
object NoteTasks {
    /** More than this from one note is the model rambling, not the note. */
    const val MAX_ITEMS = 12

    /**
     * The items in [reply] that [transcript] backs up, with their times resolved
     * against [recordedAt]. Lines whose words aren't in the note (an invented
     * item, or the worked example come back) are dropped; time words that aren't
     * in the note are dropped from the item, which is kept.
     */
    fun fromReply(
        reply: String,
        transcript: String,
        recordedAt: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): List<NoteTask> {
        // Small models repeat themselves, sometimes a shorter way: "买牛奶" after "还要买牛奶".
        val seen = mutableListOf<String>()
        return TaskPrompt.parse(reply)
            .filter { grounded(it.text, transcript) }
            .filter { line ->
                val key = fold(line.text)
                val repeat = seen.any { it.contains(key) || key.contains(it) }
                if (!repeat) seen += key
                !repeat
            }
            .take(MAX_ITEMS)
            .map { line ->
                val phrase = line.whenPhrase?.takeIf { phraseGrounded(it, transcript) }
                val resolved = phrase?.let { WhenPhrase.resolve(it, recordedAt, zone) }
                val said = runCatching { TaskKind.valueOf(line.kind) }.getOrDefault(TaskKind.TODO)
                NoteTask(
                    // A reminder or event with no time the speaker said is a to-do: small
                    // models call any sentence a reminder. You can still set one by hand.
                    kind = if (phrase == null) TaskKind.TODO else said,
                    text = line.text.replaceFirstChar { it.titlecaseChar() },
                    whenPhrase = phrase,
                    at = resolved?.at,
                    hasTime = resolved?.hasTime ?: false,
                )
            }
    }

    /**
     * [fresh] items, keeping what you did to the [old] ones they match (same words):
     * ticked off, dismissed, a reminder set. So reading an edited note again doesn't
     * bring back what you already dealt with.
     */
    fun merge(old: List<NoteTask>, fresh: List<NoteTask>): List<NoteTask> {
        val byText = old.associateBy { fold(it.text) }
        return fresh.map { item ->
            val before = byText[fold(item.text)] ?: return@map item
            item.copy(id = before.id, done = before.done, dismissed = before.dismissed, reminderAt = before.reminderAt)
        }
    }

    /** Items still to show: not dismissed, open first, then by time (undated last). */
    fun visible(items: List<NoteTask>): List<NoteTask> =
        items.filter { !it.dismissed }
            .sortedWith(compareBy<NoteTask> { it.done }.thenBy { it.at ?: Long.MAX_VALUE })

    /**
     * True when most of [item]'s words are in [transcript]. The model may add a
     * verb ("Call", "Remember") or tidy a word's ending, so words match on their
     * first letters and a few framing words are free. Scripts written without
     * spaces (Mandarin, Japanese) are compared by character.
     */
    fun grounded(item: String, transcript: String): Boolean {
        if (item.any(::unspaced)) {
            val chars = item.filter { it.isLetterOrDigit() }.lowercase()
            if (chars.isEmpty()) return false
            val source = transcript.lowercase()
            return chars.count { it in source } >= chars.length * MIN_SHARE
        }
        val content = words(item).filter { it !in FREE && it.length >= 3 }
        // "See" alone is a word the model lifted, not a task.
        if (content.sumOf { it.length } < MIN_LETTERS) return false
        val source = words(transcript)
        return content.count { w -> source.any { similar(w, it) } } >= content.size * MIN_SHARE
    }

    /** The time words must have been said (all but a filler word or two). */
    fun phraseGrounded(phrase: String, transcript: String): Boolean {
        val words = words(phrase).filter { it !in FREE_TIME }
        if (words.isEmpty()) return false
        val source = words(transcript).toSet()
        return words.count { it in source } >= words.size * MIN_SHARE
    }

    /** Characters of scripts written without spaces between words. */
    private fun unspaced(c: Char): Boolean = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR -> true
        else -> false
    }

    private fun similar(a: String, b: String): Boolean =
        a == b || (a.length >= 4 && b.length >= 4 && a.take(4) == b.take(4))

    private fun words(text: String): List<String> =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).map { it.trim('\'') }.filter { it.isNotEmpty() }

    private fun fold(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

    private const val MIN_SHARE = 0.6

    /** Fewer letters of meaning than this ("See", "Do it") is not an item. */
    private const val MIN_LETTERS = 5

    /** Words the model may add around the speaker's own without inventing anything. */
    private val FREE = setOf(
        "the", "and", "for", "with", "about", "your", "you", "remember", "remind", "reminder", "need", "needs",
        "make", "sure", "to", "do", "get", "go", "have", "from", "into", "this", "that", "some", "any",
    )

    /** Words a copied time phrase may gain ("at", "on") without changing its meaning. */
    private val FREE_TIME = setOf("at", "on", "the", "by", "in", "of")
}
