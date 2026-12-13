package com.voicepad.app.transcription

import android.content.Context
import com.voicepad.app.CrashGuard
import com.voicepad.app.ModelPriority
import com.voicepad.engine.Qwen3Asr
import com.voicepad.models.ModelSource
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

/**
 * Qwen3-ASR 0.6B on the phone's NPU (voicepad-core's [Qwen3Asr]): the same model as
 * [Qwen3AsrEngine], several times faster. Only on phones [NpuGate] allows.
 */
class Qwen3NpuEngine private constructor(private val model: Qwen3Asr) : FinalPassEngine {
    override val maxSeconds get() = MAX_SECONDS

    override val stoppable get() = true

    override fun transcribe(samples: FloatArray, stop: AtomicBoolean?): Transcript {
        val reply = ModelPriority.run { CrashGuard.during(CrashGuard.Risky.NPU_ASR) { model.transcribe(samples, stop) } }
            ?: throw CancellationException("Stopped: more was said.")
        return Transcript(reply.text, reply.language, "${Qwen3AsrEngine.DISPLAY_NAME} (NPU)")
    }

    override fun release() = CrashGuard.during(CrashGuard.Risky.NPU_ASR) { model.release() }

    companion object {
        const val ARCHIVE = "qwen3-asr-0.6B-q8-gguf"
        const val SIZE_MB = 1019
        const val APPROXIMATE_SIZE = "~1 GB download"

        /** Leaves a margin for faster talkers and a warm phone, as the timeout is 10 s. */
        const val MAX_SECONDS = Qwen3Asr.MAX_SECONDS

        /** The commit the engine's hashes belong to: `main` may get newer files, which would look damaged. */
        private const val COMMIT = "b98bf4381df3b400b929dcaff0dc83b6dafe221b"

        val FILES = Qwen3Asr.FILES.map {
            ModelManager.RemoteFile(it.name, ModelSource(it.url.replace("/resolve/main/", "/resolve/$COMMIT/"), it.bytes, it.sha256))
        }

        val MODEL = "models/$ARCHIVE".let { dir -> HashedModel(dir, Qwen3Asr.FILES.associate { "$dir/${it.name}" to it.sha256 }) }

        fun create(context: Context, modelDir: File): Qwen3NpuEngine {
            check(NpuGate.isSupported(context)) { "This phone's NPU can't run the final pass." }
            return Qwen3NpuEngine(ModelPriority.run { CrashGuard.during(CrashGuard.Risky.NPU_ASR) { Qwen3Asr.load(context, modelDir) } })
        }
    }
}
