package com.voicepad.app.llm

import java.io.File

/** Post-processes text before it is typed out. Not thread-safe; callers serialise access. */
interface LlmEngine {
    /** True when this engine runs on the phone's NPU rather than its CPU. */
    val onNpu: Boolean get() = false

    /** Rewrites [text] following [instruction] (see [LlmPrompt.system]). */
    suspend fun transform(text: String, instruction: String): String =
        transformStream(text, instruction) { }

    /**
     * The same rewrite, with [onChunk] receiving the reply as it is written — a
     * character or a few at a time, never half a character. [withExample] sends the
     * worked example with the request; leave it off to ask again when the model
     * parrots the example instead of editing.
     */
    suspend fun transformStream(
        text: String,
        instruction: String,
        withExample: Boolean = true,
        onChunk: (String) -> Unit,
    ): String

    /**
     * A request that is not an edit: [system] is sent as it is (no editor framing),
     * with one worked example, and every token is held to the GBNF [grammar] so the
     * reply always has the shape the caller parses. Throws when the model fails.
     */
    suspend fun complete(
        system: String,
        exampleIn: String,
        exampleOut: String,
        user: String,
        maxTokens: Int,
        grammar: String,
        /** A second worked example, used when its right answer is "nothing here". */
        example2In: String = "",
        example2Out: String = "",
    ): String

    fun release()
}

/** Loads the llama.cpp engine for [modelFile]; see [LlamaEngine.create] for failures. */
fun createLlmEngine(
    modelFile: File,
    nativeLibDir: String,
    threads: Int = LlamaEngine.DEFAULT_THREADS,
    noThinking: Boolean = false,
    /** The unpacked HTP kernel; the caller holds the [com.voicepad.app.NpuSession] slot for it. */
    npuKernelDir: String? = null,
): LlmEngine = LlamaEngine.create(modelFile, nativeLibDir, threads, noThinking, npuKernelDir)
