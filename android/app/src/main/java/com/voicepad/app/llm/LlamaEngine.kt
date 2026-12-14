package com.voicepad.app.llm

import com.voicepad.app.BuildConfig
import com.voicepad.app.CrashGuard
import com.voicepad.app.DebugLog
import com.voicepad.app.ModelPriority
import com.voicepad.app.NpuSession
import com.voicepad.app.ThreadBudget
import com.voicepad.engine.LlamaModel
import com.voicepad.engine.TokenStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * llama.cpp-backed [LlmEngine] (GGUF) over voicepad-core's [LlamaModel]. Each transform starts from an empty context,
 * so notes never leak into one another.
 *
 * With an NPU kernel directory it runs on the phone's Hexagon NPU ([onNpu] says which); kept as a
 * flag so the crash mark names the risky thing that was running, and so [release] hands the
 * process-wide NPU slot back.
 */
class LlamaEngine private constructor(
    private val model: LlamaModel,
    /** The model thinks out loud unless told not to, and thinking eats the whole reply. */
    private val noThinking: Boolean = false,
    /** Loaded with an NPU kernel directory: the model holds [com.voicepad.app.NpuSession]. */
    private val npu: Boolean = false,
) : LlmEngine {

    /** True when the model really is on the NPU; the engine never falls back on its own. */
    override val onNpu: Boolean get() = npu && model.onNpu

    /** The NPU closes the app instead of returning errors, so it gets its own mark. */
    private val risky: CrashGuard.Risky
        get() = if (onNpu) CrashGuard.Risky.NPU_LLM else CrashGuard.Risky.LOCAL_LLM

    override suspend fun transformStream(
        text: String,
        instruction: String,
        withExample: Boolean,
        onChunk: (String) -> Unit,
    ): String = withContext(Dispatchers.Default) {
        val startedAt = System.currentTimeMillis()
        // A token can end in the middle of a multi-byte character, so bytes are
        // decoded as they become complete rather than per token.
        val decoder = Charsets.UTF_8.newDecoder()
        val held = ByteBuffer.allocate(4)
        val chars = CharBuffer.allocate(512)
        val reply = StringBuilder()
        val job = coroutineContext[Job]
        var tokens = 0
        val stream = object : TokenStream {
            override fun onBytes(piece: ByteArray) {
                tokens++
                held.flip()
                val bytes = ByteBuffer.allocate(held.remaining() + piece.size)
                bytes.put(held).put(piece).flip()
                chars.clear()
                decoder.decode(bytes, chars, false)
                chars.flip()
                held.clear()
                held.put(bytes) // what's left is half a character, kept for the next token
                if (!chars.hasRemaining()) return
                val fresh = chars.toString()
                reply.append(fresh)
                onChunk(fresh)
            }

            override fun isCancelled(): Boolean = job?.isActive == false
        }
        val finished = ModelPriority.run { CrashGuard.during(risky) {
            model.stream(
                LlmPrompt.system(instruction, text),
                if (withExample) LlmPrompt.EXAMPLE_IN else "",
                if (withExample) LlmPrompt.EXAMPLE_OUT else "",
                LlmPrompt.user(text),
                LlmPrompt.maxTokens(text),
                stream,
                noThinking,
            )
        } }
        if (!finished) {
            // A run stopped because the words moved on is not a failure, and its
            // half-written reply is not an answer: the caller must not use it.
            if (job?.isActive == false) throw CancellationException("The words moved on.")
            throw IllegalStateException("The model couldn't process this text.")
        }
        // Dev builds only: lets a prompt change be judged from logcat while tuning.
        if (BuildConfig.DEBUG) DebugLog.d(TAG, "in (${text.length}): $text")
        if (BuildConfig.DEBUG) DebugLog.d(TAG, "out (${reply.length}): $reply")
        val ms = System.currentTimeMillis() - startedAt
        DebugLog.i(
            TAG,
            "transform: ${text.length} chars in, $tokens tokens out, ${reply.length} chars, " +
                "${ms} ms" + if (ms > 0) " (${tokens * 1000 / ms} tok/s)" else "",
        )
        // Small models (Gemma above all) like to put the worked example's sentence in
        // front of the real edit; drop it unless the speaker said it.
        LlmPrompt.stripExampleLeak(reply.toString().trim(), text)
    }

    override suspend fun complete(
        system: String,
        exampleIn: String,
        exampleOut: String,
        user: String,
        maxTokens: Int,
        grammar: String,
        example2In: String,
        example2Out: String,
    ): String = withContext(Dispatchers.Default) {
        val startedAt = System.currentTimeMillis()
        val bytes = ModelPriority.run { CrashGuard.during(risky) {
            model.complete(
                system, exampleIn, exampleOut, example2In, example2Out, user,
                maxTokens, grammar, noThinking,
            )
        } } ?: throw IllegalStateException("The model couldn't process this text.")
        // A reply cut off by maxTokens can end in half a character: drop it, don't fail.
        val reply = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.IGNORE)
            .decode(ByteBuffer.wrap(bytes)).toString()
        if (BuildConfig.DEBUG) DebugLog.d(TAG, "complete in (${user.length}): $user")
        if (BuildConfig.DEBUG) DebugLog.d(TAG, "complete out (${reply.length}): $reply")
        DebugLog.i(TAG, "complete: ${user.length} chars in, ${reply.length} chars out, ${System.currentTimeMillis() - startedAt} ms")
        reply
    }

    override fun release() {
        // The NPU slot goes back even if freeing the model throws, or nothing else can use the NPU.
        try {
            model.release()
        } finally {
            if (npu) NpuSession.release()
        }
    }

    /** The model file exists but llama.cpp couldn't load it (corrupt or unsupported). */
    class ModelLoadException(message: String) : Exception(message)

    companion object {
        private const val TAG = "VoicePadLLM"

        /**
         * Threads for the model. The speech model keeps its own cores busy while
         * this runs, and the screen needs cores too (see [ThreadBudget]).
         */
        val DEFAULT_THREADS: Int get() = ThreadBudget.perModel()

        /**
         * Loads [modelFile], using the CPU backend libraries in
         * [nativeLibDir]. Throws [ModelLoadException] if llama.cpp rejects
         * the file, or [IllegalStateException] if the engine itself can't run.
         *
         * [npuKernelDir] is the HTP kernel unpacked by [com.voicepad.engine.Npu.unpackKernel]:
         * given, the load goes to the NPU, and the returned engine holds the process-wide
         * [NpuSession] slot — the CALLER takes it before calling and only the engine gives it
         * back. This never falls back on its own: a failed NPU load throws, with the slot still
         * held, and the caller frees it and loads the CPU engine instead.
         */
        fun create(
            modelFile: File,
            nativeLibDir: String,
            threads: Int = DEFAULT_THREADS,
            noThinking: Boolean = false,
            npuKernelDir: String? = null,
        ): LlamaEngine {
            LlamaModel.loadNative(nativeLibDir)
            if (!modelFile.exists()) throw ModelLoadException("Model file is missing.")
            val risky = if (npuKernelDir != null) CrashGuard.Risky.NPU_LLM else CrashGuard.Risky.LOCAL_LLM
            val model = ModelPriority.run { CrashGuard.during(risky) { LlamaModel.load(modelFile, nativeLibDir, threads, npuKernelDir) } }
                ?: throw ModelLoadException("Couldn't load ${modelFile.name}: ${LlamaModel.lastError().ifBlank { "unknown error" }}")
            return LlamaEngine(model, noThinking, npu = npuKernelDir != null)
        }
    }
}
