package com.voicepad.app.transcription

import com.voicepad.app.DebugLog
import com.voicepad.app.data.Note
import com.voicepad.app.data.RevisionSource
import com.voicepad.app.data.TextSimilarity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * One line of the final-pass debug log.
 *
 * - `pass`: what the final pass did with a finished note: the two texts, the
 *   outcome and why, and how long it took.
 * - `verdict`: the user later edited (or restored) a note the final pass
 *   looked at; their text is the closest thing to the truth, so whichever of
 *   the live and final texts is nearer to it was the more correct model.
 */
@Serializable
data class FinalPassEntry(
    val at: Long,
    val kind: String,
    val noteId: String,
    // pass
    /** polished (final text used), kept (live text used), not_ready, skipped. */
    val outcome: String? = null,
    val reason: String? = null,
    val seconds: Double? = null,
    val liveWords: Int? = null,
    val finalWords: Int? = null,
    val elapsedMs: Long? = null,
    /** Word overlap of the live and final texts, 0..1 ([TextSimilarity.ratio]). */
    val similarity: Double? = null,
    val liveEngine: String? = null,
    val live: String? = null,
    val final: String? = null,
    // verdict
    /** final, live or tie: which text the user's is closer to. */
    val closer: String? = null,
    /** edit or restore. */
    val by: String? = null,
    val liveScore: Double? = null,
    val finalScore: Double? = null,
    /** Whether the final text was the one in use when the user corrected it. */
    val finalWasUsed: Boolean? = null,
)

/** Totals over the log, for Settings and for tuning. Pure, so it can be unit-tested. */
data class FinalPassStats(
    val passes: Int = 0,
    val polished: Int = 0,
    val kept: Int = 0,
    val notReady: Int = 0,
    val skipped: Int = 0,
    /** Why the live text was kept, e.g. "too slow" → 3. */
    val keptReasons: Map<String, Int> = emptyMap(),
    /** Seconds of model time per second of audio, over notes the model finished; null with none. */
    val speed: Double? = null,
    /** Average live/final word overlap over notes the model finished. */
    val averageSimilarity: Double? = null,
    /** Notes the user corrected, judged by their latest correction. */
    val finalCloser: Int = 0,
    val liveCloser: Int = 0,
    val ties: Int = 0,
) {
    val verdicts: Int get() = finalCloser + liveCloser + ties

    fun describe(): String = buildString {
        if (passes == 0) {
            append("No notes yet.")
            return@buildString
        }
        append("$passes notes: final text used $polished, live text kept $kept")
        if (notReady > 0) append(", model not ready $notReady")
        if (skipped > 0) append(", skipped $skipped")
        append('.')
        if (keptReasons.isNotEmpty()) {
            append(" Kept because: ")
            append(keptReasons.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" })
            append('.')
        }
        speed?.let { append(" Speed: %.2f s per second of audio.".format(it)) }
        averageSimilarity?.let { append(" Live and final agree on %d%% of words.".format((it * 100).toInt())) }
        if (verdicts > 0) {
            append(" After your corrections: final closer $finalCloser, live closer $liveCloser, tie $ties.")
        }
    }

    companion object {
        fun of(entries: List<FinalPassEntry>): FinalPassStats {
            val passes = entries.filter { it.kind == FinalPassLog.PASS }
            val finished = passes.filter { it.elapsedMs != null && it.seconds != null && it.final != null && it.reason != "too slow" }
            val audio = finished.sumOf { it.seconds!! }
            val verdicts = entries.filter { it.kind == FinalPassLog.VERDICT }.associateBy { it.noteId }.values
            return FinalPassStats(
                passes = passes.size,
                polished = passes.count { it.outcome == FinalPassLog.POLISHED },
                kept = passes.count { it.outcome == FinalPassLog.KEPT },
                notReady = passes.count { it.outcome == FinalPassLog.NOT_READY },
                skipped = passes.count { it.outcome == FinalPassLog.SKIPPED },
                keptReasons = passes.filter { it.outcome == FinalPassLog.KEPT }
                    .groupingBy { it.reason ?: "?" }.eachCount(),
                speed = if (audio > 0) finished.sumOf { it.elapsedMs!! } / 1000.0 / audio else null,
                averageSimilarity = finished.mapNotNull { it.similarity }.takeIf { it.isNotEmpty() }?.average(),
                finalCloser = verdicts.count { it.closer == "final" },
                liveCloser = verdicts.count { it.closer == "live" },
                ties = verdicts.count { it.closer == "tie" },
            )
        }
    }
}

/**
 * An on-device debug log of every final pass and of how the user later
 * corrected those notes, so we can tell how often each model was right and
 * tune the final pass (its timeout, length limit and trust rules). Kept in
 * the app's private files as JSON lines; never sent anywhere. Settings shows
 * the totals and can copy the whole log.
 */
class FinalPassLog(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    private val lock = Any()
    private val _stats = MutableStateFlow(FinalPassStats.of(read()))
    val stats: StateFlow<FinalPassStats> = _stats.asStateFlow()

    fun read(): List<FinalPassEntry> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        file.readLines().mapNotNull { line ->
            runCatching { json.decodeFromString(FinalPassEntry.serializer(), line) }.getOrNull()
        }
    }

    /** The whole log, as JSON lines (for copying into a bug report or analysis). */
    fun text(): String = synchronized(lock) { if (file.exists()) file.readText() else "" }

    fun clear() = synchronized(lock) {
        file.delete()
        _stats.value = FinalPassStats()
    }

    fun pass(
        noteId: String,
        outcome: String,
        reason: String?,
        seconds: Double,
        liveWords: Int,
        live: String,
        liveEngine: String?,
        final: String? = null,
        elapsedMs: Long? = null,
    ) = append(
        FinalPassEntry(
            at = System.currentTimeMillis(),
            kind = PASS,
            noteId = noteId,
            outcome = outcome,
            reason = reason,
            seconds = Math.round(seconds * 10) / 10.0,
            liveWords = liveWords,
            finalWords = final?.let(FinalPassCheck::wordCount),
            elapsedMs = elapsedMs,
            similarity = final?.let { round(similarity(live, it)) },
            liveEngine = liveEngine,
            live = clip(live),
            final = final?.let(::clip),
        ),
    )

    /** Called whenever the user edits or restores a note; logs a verdict if the final pass saw it. */
    fun userCorrected(note: Note) {
        val revisions = note.revisions
        val corrected = revisions.lastOrNull() ?: return
        val by = when (corrected.source) {
            RevisionSource.EDIT -> "edit"
            RevisionSource.RESTORE -> "restore"
            else -> return
        }
        val final = revisions.lastOrNull {
            it.source == RevisionSource.RETRANSCRIPTION && it.engine == Qwen3AsrEngine.DISPLAY_NAME
        }
        // When the live text was kept, the final text is only in the log.
        val logged = if (final == null) read().lastOrNull { it.kind == PASS && it.noteId == note.id } else null
        val finalText = final?.text ?: logged?.final ?: return
        val liveText = revisions.firstOrNull { it.source == RevisionSource.TRANSCRIPTION }?.text
            ?: logged?.live ?: return
        val verdict = verdict(liveText, finalText, corrected.text) ?: return
        val finalWasUsed = final != null && revisions.subList(0, revisions.size - 1)
            .lastOrNull { it.source != RevisionSource.EDIT && it.source != RevisionSource.RESTORE }?.id == final.id
        append(
            FinalPassEntry(
                at = System.currentTimeMillis(),
                kind = VERDICT,
                noteId = note.id,
                closer = verdict.closer,
                by = by,
                liveScore = verdict.liveScore,
                finalScore = verdict.finalScore,
                finalWasUsed = finalWasUsed,
                live = clip(liveText),
                final = clip(finalText),
            ),
        )
    }

    private fun append(entry: FinalPassEntry) {
        synchronized(lock) {
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText(json.encodeToString(FinalPassEntry.serializer(), entry) + "\n")
                // Keep the newest half once it grows past the cap.
                if (file.length() > MAX_BYTES) {
                    val lines = file.readLines()
                    file.writeText(lines.drop(lines.size / 2).joinToString("\n", postfix = "\n"))
                }
            }.onFailure { e -> runCatching { DebugLog.w(TAG, "couldn't write the final-pass log", e) } }
        }
        _stats.value = FinalPassStats.of(read())
        // Mirrored to logcat for adb; best effort (absent in plain JVM tests).
        runCatching { DebugLog.d(TAG, json.encodeToString(FinalPassEntry.serializer(), entry)) }
    }

    data class Verdict(val closer: String, val liveScore: Double, val finalScore: Double)

    companion object {
        private const val TAG = "FinalPassLog"
        const val PASS = "pass"
        const val VERDICT = "verdict"
        const val POLISHED = "polished"
        const val KEPT = "kept"
        const val NOT_READY = "not_ready"
        const val SKIPPED = "skipped"
        private const val MAX_BYTES = 1_000_000L
        private const val MAX_TEXT = 600
        /** Scores closer than this call it a tie. */
        private const val TIE = 0.02

        /**
         * Which of [live] and [final] the user's [corrected] text is closer to,
         * or null when the two models agreed (nothing to learn).
         */
        fun verdict(live: String, final: String, corrected: String): Verdict? {
            if (similarity(live, final) == 1.0) return null
            val liveScore = round(similarity(live, corrected))
            val finalScore = round(similarity(final, corrected))
            val closer = when {
                finalScore - liveScore > TIE -> "final"
                liveScore - finalScore > TIE -> "live"
                else -> "tie"
            }
            return Verdict(closer, liveScore, finalScore)
        }

        /**
         * Word overlap of two texts (0..1), counting each Chinese character,
         * kana and Hangul syllable as a word (Chinese has no spaces, so it
         * would otherwise be one long "word" per sentence).
         */
        fun similarity(a: String, b: String): Double =
            TextSimilarity.ratio(FinalPassCheck.spaceCjk(a), FinalPassCheck.spaceCjk(b))

        private fun round(x: Double) = Math.round(x * 1000) / 1000.0
        private fun clip(text: String) = if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT) + "…"
    }
}
