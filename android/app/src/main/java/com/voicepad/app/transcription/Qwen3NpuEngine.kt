package com.voicepad.app.transcription

import android.content.Context
import android.system.Os
import com.voicepad.app.CrashGuard
import com.voicepad.app.llm.LlamaEngine
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

/**
 * Qwen3-ASR 0.6B on the phone's NPU, through llama.cpp: the same model as
 * [Qwen3AsrEngine], several times faster. Only on phones [NpuGate] allows.
 */
class Qwen3NpuEngine private constructor(private val handle: Long) : FinalPassEngine {
    override val maxSeconds get() = MAX_SECONDS

    override val stoppable get() = true

    override fun transcribe(samples: FloatArray, stop: AtomicBoolean?): Transcript {
        val reply = CrashGuard.during(CrashGuard.Risky.NPU_ASR) { NpuAsrJni.transcribe(handle, samples, stop) }
        if (reply == null && stop?.get() == true) throw CancellationException("Stopped: more was said.")
        reply ?: error("The NPU couldn't transcribe this note.")
        return parse(reply.toString(Charsets.UTF_8))
    }

    override fun release() = CrashGuard.during(CrashGuard.Risky.NPU_ASR) { NpuAsrJni.release(handle) }

    companion object {
        const val ARCHIVE = "qwen3-asr-0.6B-q8-gguf"
        const val SIZE_MB = 1019
        const val APPROXIMATE_SIZE = "~1 GB download"

        /**
         * 50 s of steady speech took 6.7 s on the Find N6 and 60 s took 8.6 s; the
         * margin is for faster talkers and a warm phone, as the timeout is 10 s.
         */
        const val MAX_SECONDS = 50.0

        private const val TEXT_MODEL = "Qwen3-ASR-0.6B-Q8_0.gguf"
        private const val AUDIO_MODEL = "mmproj-Qwen3-ASR-0.6B-Q8_0.gguf"
        private const val SOURCE = "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/resolve/main"
        private const val KERNEL = "libggml-htp-v${NpuGate.ARCH}.so"
        private const val THREADS = 4

        val FILES = listOf(
            ModelManager.RemoteFile(
                TEXT_MODEL, "$SOURCE/$TEXT_MODEL", 804_749_536,
                "05c9e10cecb37f6fc0cac0e786195dba82f12c15021f0b8a09473dbf3b6f090d",
            ),
            ModelManager.RemoteFile(
                AUDIO_MODEL, "$SOURCE/$AUDIO_MODEL", 214_392_544,
                "3b5e371a03e7d14bc1b5a66f38ff3c5eec3a99b3f96deb72b3814da9adafb16d",
            ),
        )

        fun create(context: Context, modelDir: File): Qwen3NpuEngine {
            check(NpuGate.isSupported(context)) { "This phone's NPU can't run the final pass." }
            val nativeDir = context.applicationInfo.nativeLibraryDir
            LlamaEngine.loadNative(nativeDir)
            val kernelDir = unpackKernel(context)
            val handle = CrashGuard.during(CrashGuard.Risky.NPU_ASR) {
                NpuAsrJni.create(
                    nativeDir, kernelDir.absolutePath,
                    File(modelDir, TEXT_MODEL).absolutePath, File(modelDir, AUDIO_MODEL).absolutePath, THREADS,
                )
            }
            check(handle != 0L) { "The NPU couldn't load the model." }
            return Qwen3NpuEngine(handle)
        }

        /**
         * The code the NPU itself runs. Not an Android library, so it's an asset; the
         * NPU's driver needs it as a readable, executable file. Written every time, so
         * an app update can't leave an old one behind.
         */
        private fun unpackKernel(context: Context): File {
            val dir = File(context.filesDir, "hexagon").apply { mkdirs() }
            val file = File(dir, KERNEL)
            val part = File(dir, "$KERNEL.part")
            context.assets.open("hexagon/$KERNEL").use { input -> part.outputStream().use { input.copyTo(it) } }
            Os.chmod(part.absolutePath, 0b111_101_101) // 0755
            check(part.renameTo(file)) { "Couldn't unpack the NPU's code." }
            return dir
        }

        /** Splits the model's reply, "language English<asr_text>Hello.", into its language and text. */
        internal fun parse(reply: String): Transcript {
            val text = reply.substringAfter("<asr_text>", reply.removePrefix("language None")).trim()
            val language = reply.substringBefore("<asr_text>", "").removePrefix("language").trim()
            return Transcript(text, languageCode(language), "${Qwen3AsrEngine.DISPLAY_NAME} (NPU)")
        }

        /** "English" to "en"; null for "None" and for mixtures ("Chinese,English"). */
        private fun languageCode(name: String): String? = when (name) {
            "Cantonese" -> "yue"
            else -> Locale.getISOLanguages().firstOrNull { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) == name }
        }
    }
}

internal object NpuAsrJni {
    @JvmStatic external fun dspArch(nativeLibDir: String): Int
    @JvmStatic external fun create(nativeLibDir: String, kernelDir: String, textModel: String, audioModel: String, threads: Int): Long
    @JvmStatic external fun transcribe(handle: Long, samples: FloatArray, stop: AtomicBoolean?): ByteArray?
    @JvmStatic external fun release(handle: Long)
}
