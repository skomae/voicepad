package com.voicepad.app.data

import java.util.regex.Pattern

/**
 * How much to trust one extracted item, without any training.
 *
 * Measured on the 35-note bench (527 items from 8 models, 244 matching the hand labels and
 * 283 invented): lexical signals alone separate real from invented at AUC 0.63 — a cue near
 * the item, a resolvable time, how much of the item is quoted verbatim, and how long it is.
 * That is weak on its own, so the score is dominated by [Evidence.support]: the share of
 * self-consistency samples that produced the same item. The rest only nudges the number.
 *
 * The point is not a probability. It is a rank: the app shows three buckets and the user
 * swipes away what is wrong, which is cheaper than building a labelled classifier.
 *
 * Which model this is calibrated on matters. Measured per item over 3 samples at t=0.85:
 * the shipping LFM2.5 1.2B separates real from invented by agreement at AUC 0.762
 * (3/3 -> 67% right, 2/3 -> 30%, 1/3 -> 13%), while Gemma 4 E4B is confidently consistent
 * (AUC 0.571 — it produces the same invented items every time), so support is only a
 * bucket signal for the small model. Gemma's value is the opposite end: as a note-level
 * gate it passes 18/35 notes and lets only 1 of 14 empty notes through, against 9 of 14
 * for the 1.2B alone.
 */
object TaskConfidence {

    /**
     * Buckets the pinned screen renders. [UNRANKED] is deliberate: with a single sample there
     * is no honest certainty to show, so those items go to the same "review me" pile instead
     * of pretending to be sorted.
     */
    enum class Bucket { HIGH, MEDIUM, LOW, UNRANKED }

    /**
     * Signals the caller knows but the text does not.
     *
     * @param support share of samples (0..1) that produced this same item; null when the
     *   engine only ran once, in which case the lexical score stands alone.
     * @param backgroundVoices the note was recorded with other voices in the room, which is
     *   where the invented items come from ("Talk to Chris and Rob" on a livestream).
     * @param noteHasCue the note contains a command phrase ("remind me", "appointment",
     *   "calendar", 预约 …). Measured on the bench: items from such notes are 74% right
     *   against 32% for the rest, which makes it the strongest cheap signal available.
     */
    data class Evidence(
        val support: Float? = null,
        val backgroundVoices: Boolean = false,
        val noteHasCue: Boolean = false,
    )

    data class Scored(val task: NoteTask, val confidence: Float, val bucket: Bucket)

    // Coefficients, signed so that a bigger value means "more believable".
    private const val W_GROUND = 0.9f     // share of the item quoted in the note, above 0.6
    private const val W_RUN = 1.1f        // longest verbatim run
    private const val W_CUE = 1.3f        // an action cue next to where the words appear
    private const val W_TIME = 0.9f       // the note or item names a time
    private const val W_LENGTH = 1.0f     // one- and two-word items are usually guesses
    private const val W_SUPPORT = 3.2f    // self-consistency; dominates when present
    private const val W_CROSSTALK = 0.9f  // other voices in the room
    private const val W_NOTE_CUE = 0.8f   // the note asked for something in so many words
    /** Logistic calibration measured on the bench: sharp enough that grounded+time lands >0.8. */
    private const val SLOPE = 1.35f
    private const val OFFSET = -2.565f

    /** Words that address the speaker: a reminder, not a description of someone else. */
    private val CUE: Pattern = Pattern.compile(
        "\\b(remind me|reminder|don'?t forget|i need to|i have to|i should|i gotta|i must|" +
            "let me|we need to|we should|todo|to-do)\\b|记住|提醒我|记得|别忘了|别忘|要买|需要|明天|" +
            "后天|下周|预约|开会",
        Pattern.CASE_INSENSITIVE,
    )

    private val TIME: Pattern = Pattern.compile(
        "\\b(mon|tues|wednes|thurs|fri|satur|sun)day\\b|\\b(today|tomorrow|tonight|next week|" +
            "this (morning|afternoon|evening)|noon|midnight|at \\d{1,2}(:\\d{2})?\\s?(am|pm)?)\\b|" +
            "\\b\\d{1,2}(:\\d{2})?\\s?(am|pm)\\b|明天|后天|下周|今天|今晚|早上|下午|晚上|点",
        Pattern.CASE_INSENSITIVE,
    )

    /** Stopwords the grounding filter already ignores; counted out of the length score. */
    private val WEAK = setOf(
        "the", "and", "for", "with", "about", "your", "you", "to", "do", "get", "go", "have",
        "from", "into", "this", "that", "some", "any", "a", "an", "i", "my", "me", "it", "is",
        "are", "was", "be", "will", "would", "of", "on", "in",
    )

    fun score(items: List<NoteTask>, transcript: String, evidence: Evidence = Evidence()): List<Scored> =
        items.map { task ->
            val c = confidence(task, transcript, evidence)
            Scored(task, c, bucket(c, evidence.support))
        }.sortedWith(compareByDescending<Scored> { it.confidence })

    /** Every feature behind a score, for tuning and for showing "why" in the UI. */
    fun explain(task: NoteTask, transcript: String, evidence: Evidence = Evidence()): String {
        val (ground, run, cue, time, length) = features(task, transcript)
        return "ground=%.2f run=%.2f cue=%.1f time=%.1f len=%.2f cue_note=%b cross=%b support=%s -> %.3f".format(
            ground, run, cue, time, length, evidence.noteHasCue, evidence.backgroundVoices,
            evidence.support?.toString() ?: "none",
            confidence(task, transcript, evidence),
        )
    }

    private fun features(task: NoteTask, transcript: String): List<Float> {
        val noteTokens = tokens(transcript)
        val words = words(task.text)
        if (words.isEmpty()) return listOf(0f, 0f, 0f, 0f, 0f)

        val ground = words.count { it in noteTokens }.toFloat() / words.size
        val run = longestRun(task.text, transcript)
        val window = windowAround(transcript, words.firstOrNull())
        val cue = if (CUE.matcher(window).find()) 1f else 0f
        val time = if (task.at != null || task.whenPhrase != null ||
            TIME.matcher(task.text).find() || TIME.matcher(window).find()
        ) 1f else 0f
        val length = minOf(contentWords(task.text).size, 8) / 8f
        return listOf(ground, run, cue, time, length)
    }

    fun confidence(task: NoteTask, transcript: String, evidence: Evidence = Evidence()): Float {
        val (ground, run, cue, time, length) = features(task, transcript)

        var raw = W_GROUND * ((ground - 0.6f) / 0.4f).coerceIn(-1f, 1f) +
            W_RUN * run +
            W_CUE * cue +
            W_TIME * time +
            W_LENGTH * length
        if (evidence.noteHasCue) raw += W_NOTE_CUE
        if (evidence.backgroundVoices) raw -= W_CROSSTALK
        return logistic(SLOPE * raw + OFFSET)
    }

    /**
     * With self-consistency the bucket *is* the agreement — 3/3 samples, 2/3, less. Without it
     * the item is unranked: the lexical score separates real from invented at AUC 0.63, which is
     * nowhere near enough to claim certainty, and showing it as if it were is the thing this
     * feature exists to avoid.
     */
    fun bucket(confidence: Float, support: Float? = null): Bucket = when {
        support != null -> when {
            support >= 0.99f -> Bucket.HIGH
            support >= 0.6f -> Bucket.MEDIUM
            else -> Bucket.LOW
        }
        confidence >= 0.8f -> Bucket.HIGH
        confidence >= 0.5f -> Bucket.MEDIUM
        else -> Bucket.UNRANKED
    }

    // --- small pure helpers -------------------------------------------------

    private fun logistic(x: Float): Float = (1.0 / (1.0 + Math.exp(-x.toDouble()))).toFloat()

    /** Every meaningful token in the transcript, for the grounding share. */
    private fun tokens(text: String): Set<String> =
        WORD.findAll(text.lowercase()).map { clean(it.value) }.filter { it.length > 1 }.toSet()

    /** Punctuation must come off before comparing words: the note has "toothpaste." not "toothpaste". */
    private fun clean(word: String): String = word.trim('.', ',', '!', '?', ';', ':', '"', '\'', '(', ')')

    /** Key folding for dismissals: letters and digits only, same rule as [NoteTasks]. */
    fun foldForKey(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

    private fun words(text: String): List<String> =
        WORD.findAll(text.lowercase()).map { clean(it.value) }.filter { it.length > 1 && it !in WEAK }.toList()

    private fun contentWords(text: String): List<String> =
        WORD.findAll(text.lowercase()).map { clean(it.value) }.filter { it.isNotEmpty() && it !in WEAK }.toList()

    private val WORD = Regex("[^\\s]+")

    /** Longest span of the item that appears word-for-word in the transcript, 0..1. */
    private fun longestRun(item: String, transcript: String): Float {
        val iw = WORD.findAll(item.lowercase()).map { clean(it.value) }.toList()
        val note = transcript.lowercase()
        var best = 0
        for (i in iw.indices) {
            var j = i + 1
            while (j <= iw.size && j - i <= 8 && note.contains(iw.subList(i, j).joinToString(" "))) {
                best = maxOf(best, j - i)
                j++
            }
        }
        return if (iw.isEmpty()) 0f else best.toFloat() / iw.size
    }

    /** ~380 characters of transcript centred on the first content word of the item. */
    private fun windowAround(transcript: String, anchor: String?): String {
        if (anchor == null) return transcript.take(220).lowercase()
        val at = transcript.lowercase().indexOf(anchor)
        if (at < 0) return transcript.take(220).lowercase()
        return transcript.substring(maxOf(0, at - 160), minOf(transcript.length, at + 220)).lowercase()
    }
}
