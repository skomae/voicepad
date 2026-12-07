package com.voicepad.app.transcription

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.voicepad.app.llm.LlmChoice

/**
 * How much model this phone can carry. FULL runs every speech model; LITE
 * keeps to the light ones (SenseVoice, the small English Whispers, Parakeet v2)
 * and the smallest LLMs. Detected once from the hardware; the user can
 * override it in Settings.
 */
enum class CapabilityTier { FULL, LITE }

object CapabilityDetector {
    /** Below about 4 GB of RAM a phone can't hold a large speech model and an LLM together. */
    const val RAM_THRESHOLD_BYTES = 3_800_000_000L
    const val MIN_CORES = 6

    /**
     * Weak RAM, few cores or a 32-bit-only ABI means LITE.
     * Unknown RAM (<= 0) doesn't force LITE on its own.
     */
    fun detect(totalRamBytes: Long, cores: Int, abis: List<String>): CapabilityTier = when {
        totalRamBytes in 1 until RAM_THRESHOLD_BYTES -> CapabilityTier.LITE
        cores < MIN_CORES -> CapabilityTier.LITE
        abis.none { it == "arm64-v8a" || it == "x86_64" } -> CapabilityTier.LITE
        else -> CapabilityTier.FULL
    }

    fun detect(context: Context): CapabilityTier {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        return detect(info.totalMem, Runtime.getRuntime().availableProcessors(), Build.SUPPORTED_ABIS.toList())
    }

    /** The speech model to fall back to from [choice] after it crashed or was too heavy, or null if it's already light. */
    fun lighterEngine(choice: EngineChoice): EngineChoice? = when (choice) {
        // Parakeet v3 covers European languages; nothing light does, so offer English-only Parakeet v2.
        EngineChoice.PARAKEET_V3 -> EngineChoice.PARAKEET_V2
        EngineChoice.AUTO_ASIAN, EngineChoice.WHISPER_TURBO, EngineChoice.WHISPER_SMALL -> EngineChoice.SENSE_VOICE
        EngineChoice.WHISPER_SMALL_EN -> EngineChoice.WHISPER_BASE_EN
        else -> null
    }

    /** True for the models LITE keeps away from. */
    fun tooHeavyForLite(choice: EngineChoice): Boolean = choice in HEAVY

    private val HEAVY = setOf(EngineChoice.PARAKEET_V3, EngineChoice.AUTO_ASIAN, EngineChoice.WHISPER_SMALL, EngineChoice.WHISPER_TURBO)

    /** The next smaller LLM than [choice], or null if it's already the smallest. */
    fun smallerLlm(choice: LlmChoice): LlmChoice? =
        LlmChoice.entries.filter { it.inferenceRamGb < choice.inferenceRamGb }.maxByOrNull { it.inferenceRamGb }

    /** LLMs that fit a LITE phone. */
    fun llmFitsLite(choice: LlmChoice): Boolean = choice.inferenceRamGb <= 1.0
}
