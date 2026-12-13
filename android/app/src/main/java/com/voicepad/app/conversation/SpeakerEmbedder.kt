package com.voicepad.app.conversation

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.voicepad.app.CrashGuard
import com.voicepad.app.ModelPriority
import com.voicepad.app.audio.AudioRecorder
import com.voicepad.app.transcription.HashedModel
import com.voicepad.app.transcription.ModelDownloads
import com.voicepad.app.transcription.ModelFolder
import com.voicepad.models.ModelSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Turns a stretch of speech into a voice fingerprint (speaker embedding) with
 * 3D-Speaker's CAM++ model, trained on Chinese and English speech (~28 MB,
 * downloaded once). Not thread-safe; callers serialise access.
 */
class SpeakerEmbedder private constructor(private val extractor: SpeakerEmbeddingExtractor) {

    /** The fingerprint of [samples] (16 kHz mono), or null if too short to tell. */
    fun embed(samples: FloatArray): FloatArray? {
        if (samples.size < MIN_SAMPLES) return null
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(samples, AudioRecorder.SAMPLE_RATE)
            stream.inputFinished()
            if (!extractor.isReady(stream)) return null
            return ModelPriority.run { extractor.compute(stream) }
        } finally {
            stream.release()
        }
    }

    fun release() = extractor.release()

    companion object {
        private const val PATH = "models/speaker/campplus_zh_en.onnx"
        val SOURCE = ModelSource(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/" +
                "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
            28_281_165, "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b",
        )
        val MODEL = HashedModel(PATH, mapOf(PATH to SOURCE.sha256!!))
        const val SIZE_LABEL = "28 MB"

        /** Shorter speech gives fingerprints too noisy to trust. */
        val MIN_SAMPLES = AudioRecorder.SAMPLE_RATE

        private fun file(context: Context) = File(context.filesDir, PATH)

        fun isInstalled(context: Context) = file(context).exists()

        /**
         * Downloads the model if needed, then loads it. [progress] reports 0..1. [onDamaged] runs
         * later, on a background thread, if the file turns out damaged (see [ModelDownloads.load]).
         */
        suspend fun load(context: Context, onDamaged: () -> Unit, progress: (Double) -> Unit): SpeakerEmbedder {
            val target = file(context)
            val downloads = ModelDownloads.get(context)
            // Notes and conversation mode may both ask for it.
            if (!target.exists()) downloads.alone(PATH) {
                withContext(Dispatchers.IO) {
                    val folder = ModelFolder.get(context)
                    if (target.exists() || folder.restore(PATH, target)) return@withContext
                    val whole = downloads.fetch(SOURCE, target, "Voice model", progress)
                    downloads.whenWhole(listOf(whole)) { folder.saveLater(PATH, target) }
                }
            }
            return withContext(Dispatchers.Default) {
                downloads.load(MODEL, onDamaged) {
                    ModelPriority.run { CrashGuard.during(CrashGuard.Risky.VOICE_ID) { SpeakerEmbedder(
                        SpeakerEmbeddingExtractor(
                            config = SpeakerEmbeddingExtractorConfig(model = target.absolutePath, numThreads = 2),
                        )
                    ) } }
                }
            }
        }
    }
}
