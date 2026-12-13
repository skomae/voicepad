package com.voicepad.app.transcription

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.voicepad.app.ModelPriority
import com.voicepad.app.ThreadBudget
import com.voicepad.app.audio.AudioRecorder
import com.voicepad.models.ModelSource
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Qwen3-ASR 0.6B (Alibaba's Qwen team: English, Mandarin and 50 more
 * languages, including sentences that mix them), through sherpa-onnx. Too
 * slow for the live preview; used for the "final pass" over a finished
 * note's audio (see [FinalPass]). The same model the Mac app's final pass
 * runs, exported to ONNX instead of Core ML.
 *
 * Not thread-safe; [FinalPass] serialises access.
 */
class Qwen3AsrEngine(modelDir: File) : FinalPassEngine {
    override val maxSeconds get() = FinalPassCheck.MAX_SECONDS

    private val recognizer: OfflineRecognizer

    init {
        fun file(name: String): String {
            val f = File(modelDir, name)
            check(f.exists()) { "$name missing in ${modelDir.name}" }
            return f.absolutePath
        }
        // The tokenizer's vocab.json / merges.txt / tokenizer_config.json sit
        // in the model folder itself (ModelManager flattens the archive).
        file("vocab.json")
        file("merges.txt")
        // Its thread pool starts here and keeps this priority.
        recognizer = ModelPriority.run { OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(
                // Qwen3-ASR takes 128 mel bins (the others here take 80).
                featConfig = FeatureConfig(sampleRate = AudioRecorder.SAMPLE_RATE, featureDim = 128),
                modelConfig = OfflineModelConfig(
                    qwen3Asr = OfflineQwen3AsrModelConfig(
                        convFrontend = file("conv_frontend.onnx"),
                        encoder = file("encoder.int8.onnx"),
                        decoder = file("decoder.int8.onnx"),
                        tokenizer = modelDir.absolutePath,
                        // The decoder holds 512 positions for prompt + audio +
                        // text. 20 s of audio is ~260 of them, leaving room
                        // for ~190 tokens of text (~140 English words).
                        maxTotalLen = 512,
                        maxNewTokens = 192,
                        // Effectively greedy: the same audio gives the same text.
                        temperature = 1e-6f,
                        topP = 0.8f,
                        seed = 42,
                        hotwords = "",
                    ),
                    numThreads = ThreadBudget.perModel(),
                ),
            ),
        ) }
    }

    /** sherpa-onnx has no way to stop a call, and the CPU is busy with the live text. */
    override val stoppable get() = false

    override fun transcribe(samples: FloatArray, stop: AtomicBoolean?): Transcript = ModelPriority.run { decode(samples) }

    private fun decode(samples: FloatArray): Transcript {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, AudioRecorder.SAMPLE_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            // sherpa-onnx doesn't report Qwen3-ASR's language; the caller keeps the live one.
            return Transcript(result.text.trim(), LanguageTags.fromModel(result.lang), DISPLAY_NAME)
        } finally {
            stream.release()
        }
    }

    override fun release() = recognizer.release()

    companion object {
        const val DISPLAY_NAME = "Qwen3-ASR 0.6B"
        const val ARCHIVE = "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25"
        const val DOWNLOAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$ARCHIVE.tar.bz2"
        val SOURCE = ModelSource(DOWNLOAD_URL, 878_702_423, "393f8a14e2f5fb96746aaab342997a40641001fbd5bf9592a080a8329178ee96")
        /** The archive is ~880 MB; the files kept are about the same. */
        const val SIZE_MB = 880
        const val APPROXIMATE_SIZE = "~880 MB download"

        /** Files it can't load without (tokenizer_config.json is optional). */
        val REQUIRED = listOf("conv_frontend.onnx", "encoder.int8.onnx", "decoder.int8.onnx", "vocab.json", "merges.txt")

        /** Files the model needs; the archive's test clips and README are skipped. */
        fun keep(name: String): Boolean =
            name == "conv_frontend.onnx" || name.endsWith(".int8.onnx") ||
                name == "vocab.json" || name == "merges.txt" || name == "tokenizer_config.json"
    }
}
