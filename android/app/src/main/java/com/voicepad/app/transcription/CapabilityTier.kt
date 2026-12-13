package com.voicepad.app.transcription

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.voicepad.app.llm.LlmChoice
import com.voicepad.capability.SpeechEngines
import com.voicepad.capability.Speed
import com.voicepad.capability.Tier

/**
 * How much model this phone can carry. FULL runs every speech model; LITE
 * keeps to the light ones (SenseVoice, the small English Whispers, Parakeet v2)
 * and the smallest LLMs. Detected once from the hardware; the user can
 * override it in Settings.
 */
enum class CapabilityTier { FULL, LITE }

/**
 * What this phone can run, and which model to step down to when it can't keep up.
 *
 * The arithmetic is the shared library's — [Tier] for the static gate, [SpeechEngines.lighter]
 * for the ladder, [Speed] for the speed rule — because Universal and splort keep the same
 * tables and the three copies had already drifted apart. What stays here is VoicePad's side of
 * each decision: its own RAM and core floors (3.8 GB / 6 cores, because it runs a large speech
 * model beside an LLM), the RTF window's state, and the words the user reads.
 */
object CapabilityDetector {
    /** Below about 4 GB of RAM a phone can't hold a large speech model and an LLM together. */
    const val RAM_THRESHOLD_BYTES = 3_800_000_000L
    const val MIN_CORES = 6

    /** VoicePad's line between FULL and LITE, passed to the shared gate. */
    private val LIMITS = Tier.Limits(ramBytes = RAM_THRESHOLD_BYTES, minCores = MIN_CORES)

    /**
     * Weak RAM, few cores or a 32-bit-only ABI means LITE.
     * Unknown RAM (<= 0) doesn't force LITE on its own.
     */
    fun detect(totalRamBytes: Long, cores: Int, abis: List<String>): CapabilityTier =
        when (Tier.detect(totalRamBytes, cores, abis, LIMITS)) {
            Tier.Level.FULL -> CapabilityTier.FULL
            Tier.Level.LITE -> CapabilityTier.LITE
        }

    fun detect(context: Context): CapabilityTier {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        return detect(info.totalMem, Runtime.getRuntime().availableProcessors(), Build.SUPPORTED_ABIS.toList())
    }

    /**
     * The speech model to fall back to from [choice], or null when there is none worth having.
     *
     * Null is the honest answer, and it has two meanings: [choice] is already the lightest rung,
     * or nothing lighter still understands [languages] — stepping Parakeet v3 down to the
     * English-only v2 for a French speaker is exactly that. The library refuses that step
     * rather than transcribe the wrong language; the caller then says the phone is too slow
     * (the backlog notice already does) instead of switching models behind the user's back.
     */
    fun lighterEngine(choice: EngineChoice, languages: Set<String>): EngineChoice? =
        SpeechEngines.lighter(choice.capability, languages)?.let(EngineChoice::of)

    /**
     * Whether any rung exists below [choice] at all, whatever the user speaks.
     *
     * Crash safety is a different question from language coverage: a model that closed the app
     * last time must be held back even when the only step down would drop a language, or the
     * app opens straight back into the crash. So this asks the ladder with no languages, which
     * puts no constraint on the answer.
     */
    fun hasLighterRung(choice: EngineChoice): Boolean =
        SpeechEngines.lighter(choice.capability, emptySet()) != null

    /**
     * The languages a step down has to keep: what the user pinned, plus what the model just
     * heard. With neither known, the 25 European languages are assumed — that is what Parakeet
     * v3 reads, and a step down nobody asked for must not be the thing that drops one of them.
     */
    fun spokenLanguages(pinned: String?, heard: Collection<String>): Set<String> =
        (heard.toSet() + listOfNotNull(pinned?.takeIf { it.isNotBlank() }))
            .ifEmpty { SpeechEngines.EUROPEAN_25 }

    /** A step down that keeps every language: the one message the user reads when it happens. */
    fun switchNotice(from: EngineChoice, to: EngineChoice): String =
        "${from.shortName} can't keep up on this phone — switched to ${to.shortName}."

    /** True for the models LITE keeps away from. */
    fun tooHeavyForLite(choice: EngineChoice): Boolean = choice in HEAVY

    private val HEAVY = setOf(EngineChoice.PARAKEET_V3, EngineChoice.AUTO_ASIAN, EngineChoice.WHISPER_SMALL, EngineChoice.WHISPER_TURBO)

    /** The next smaller LLM than [choice], or null if it's already the smallest. */
    fun smallerLlm(choice: LlmChoice): LlmChoice? =
        LlmChoice.entries.filter { it.inferenceRamGb < choice.inferenceRamGb }.maxByOrNull { it.inferenceRamGb }

    /** LLMs that fit a LITE phone. */
    fun llmFitsLite(choice: LlmChoice): Boolean = choice.inferenceRamGb <= 1.0
}

/**
 * The last few real-time factors of one model, and whether they say the phone is too slow.
 *
 * The rule is the library's [Speed.tooSlow] (three finished turns averaging over 1.5× real
 * time, both numbers passed in). What has to live in the app is the state beside it: the
 * samples belong to one model, so changing the engine clears them — one model's slowness says
 * nothing about another's — and the verdict is given once per model rather than on every turn
 * after it, so a phone that is already on the lightest rung is not told so every sentence. The
 * caller [reset]s it when the user picks a model by hand, so a downgrade is never re-applied
 * before the user's own choice has been measured.
 */
class RtfWindow(private val window: Speed.Window = Speed.Window(turns = 3, threshold = 1.5)) {
    private val samples = ArrayDeque<Double>()
    private var engine: EngineChoice? = null

    /** The model this window has already answered for; no more turns are waited for it. */
    private var actedFor: EngineChoice? = null

    /** Adds one finished call's [rtf] for [engine]; true when the last few were too slow. */
    @Synchronized
    fun record(engine: EngineChoice, rtf: Double): Boolean {
        if (engine != this.engine) {
            samples.clear()
            this.engine = engine
            actedFor = null
        }
        if (engine == actedFor) return false
        samples.addLast(rtf)
        while (samples.size > window.turns) samples.removeFirst()
        if (!Speed.tooSlow(samples.toList(), window)) return false
        actedFor = engine
        return true
    }

    /** Forgets the samples and the verdict (the engine changed, or the user made a choice). */
    @Synchronized
    fun reset() {
        samples.clear()
        engine = null
        actedFor = null
    }
}
