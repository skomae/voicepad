package com.voicepad.app.llm

import com.voicepad.app.transcription.HashedModel
import com.voicepad.models.ModelSource

/**
 * Small on-device instruction-following models for the text transformer.
 * All run as Q4_K_M GGUF via llama.cpp. [downloadSizeMb] is the real size of
 * the Q4_K_M file; [inferenceRamGb] is an approximate peak-RAM budget (weights
 * + KV cache + activations) used only for device guidance.
 */
enum class LlmChoice(
    val displayName: String,
    val shortName: String,
    val fileName: String,
    /** With the commit in it, so it always serves the file that [sha256] belongs to. */
    val downloadUrl: String,
    val bytes: Long,
    val sha256: String,
    val downloadSizeMb: Int,
    val inferenceRamGb: Double,
    /** One-line plain-English note for the picker: what it's for, when to pick it. */
    val explainer: String,
    /** True for models that would otherwise spend the whole reply thinking. */
    val noThinking: Boolean = false,
    /**
     * True when this model does better with a second worked example *as a chat turn* whose
     * answer is NONE ("the stream is starting, live chat says hi"). Measured on the 35-note
     * bench: Gemma 4 E4B 27→32 items, Qwen 3.5 2B 28→32, the 1.2B 29→25. The 1.2B gets the
     * same lesson inline in the system text instead (31/37).
     */
    val usesNegativeExampleTurn: Boolean = false,
    /**
     * True only for models measured op-for-op on the Hexagon NPU with byte-identical output
     * (see `references/hexagon-llm-bench-results.md`). A capability of the model, not of the
     * phone: the phone is [com.voicepad.app.llm.LlmNpu]'s question.
     */
    val runsOnNpu: Boolean = false,
) {
    /**
     * Liquid AI's edge-first hybrid: 16 layers, 32k context, under 1 GB of RAM,
     * no thinking mode to wait for. Strong instruction following for its size,
     * which is what a rewrite needs.
     */
    LFM2_5_1_2B(
        "LFM2.5 1.2B Instruct",
        "LFM2.5 1.2B",
        "LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
        "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/8ed288026e23958ad9dfa92d53ed773a8eee7125/LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
        730_895_168,
        "b1b3de114215d9507409a662a501a631095a479a419584e8a2ded6304b19b4f5",
        731,
        1.0,
        "A fast hybrid that follows rewrite instructions well, with no thinking wait.",
        // Measured on the Find N6: 0 op fallbacks in 10,625 checks, byte-identical output,
        // decode 1.71x the CPU (32.1 → 54.7 tok/s).
        runsOnNpu = true,
    ),
    QWEN_0_5B(
        "Qwen2.5 0.5B Instruct",
        "Qwen 0.5B",
        "qwen2.5-0.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/9217f5db79a29953eb74d5343926648285ec7e67/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        491_400_032,
        "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
        469,
        0.6,
        "Smallest and fastest — for quick clean-ups on any phone.",
    ),
    /**
     * Op-clean on the HTP, but its answers drift from the CPU's around token 28: the NPU
     * would quietly change what the note says, so this one stays on the CPU.
     */
    GEMMA_3_1B(
        "Gemma 3 1B it",
        "Gemma 1B",
        "gemma-3-1b-it-Q4_K_M.gguf",
        "https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF/resolve/f9c28bcd85737ffc5aef028638d3341d49869c27/gemma-3-1b-it-Q4_K_M.gguf",
        806_058_240,
        "8ccc5cd1f1b3602548715ae25a66ed73fd5dc68a210412eea643eb20eb75a135",
        769,
        0.9,
        "A middle size with better rewriting quality than the 0.5B.",
    ),
    QWEN_1_5B(
        "Qwen2.5 1.5B Instruct",
        "Qwen 1.5B",
        "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        1_117_320_736,
        "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
        1066,
        1.2,
        "The most accurate; the biggest download.",
    ),
    /** Qwen3.5's small tier: multilingual, Apache 2.0, thinks by default so the engine closes it. */
    QWEN3_5_0_8B(
        "Qwen3.5 0.8B Instruct",
        "Qwen3.5 0.8B",
        "Qwen3.5-0.8B-Q4_K_M.gguf",
        "https://huggingface.co/PalatineVision/Qwen3.5-GGUF/resolve/36ce322092de6a7fcc3fa46c411904f960c0d7b3/Qwen3.5-0.8B-Q4_K_M.gguf",
        532_517_120,
        "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
        533,
        0.8,
        "The newest small model: multilingual, and quick once thinking is off.",
        noThinking = true,
    ),
    /**
     * Google's QAT 4-bit Gemma 4. The one model on the bench that both finds things and
     * refuses notes with nothing in them (2 of 14 empty notes produced an item, against 9 of
     * 14 for the 1.2B). Costs 5 GB of storage and about 5.6 GB of RAM.
     */
    GEMMA_4_E4B(
        "Gemma 4 E4B (QAT)",
        "Gemma 4 E4B",
        "gemma-4-E4B_q4_0-it.gguf",
        "https://huggingface.co/google/gemma-4-E4B-it-qat-q4_0-gguf/resolve/4b4a2c1d584be7264f87aac328a1bc739ce81b6c/gemma-4-E4B_q4_0-it.gguf",
        5_154_941_280,
        "676c35070db6dbe52f93e9c864ee0fba4eddea94b9c875d9cb10daff453fbaee",
        5150,
        5.6,
        "Fewest wrong items of any model tested, at the cost of the biggest download and RAM.",
        usesNegativeExampleTurn = true,
    ),
    QWEN3_5_2B(
        "Qwen3.5 2B Instruct",
        "Qwen3.5 2B",
        "Qwen3.5-2B-Q4_K_M.gguf",
        "https://huggingface.co/PalatineVision/Qwen3.5-GGUF/resolve/36ce322092de6a7fcc3fa46c411904f960c0d7b3/Qwen3.5-2B-Q4_K_M.gguf",
        1_280_835_840,
        "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
        1280,
        1.6,
        "Qwen3.5's larger tier: best task extraction per gigabyte — 32 of 37 bench items, and it ignores empty notes.",
        noThinking = true,
        usesNegativeExampleTurn = true,
        // Measured HTP-safe on its own (0 op fallbacks in 25,593 checks, byte-identical,
        // decode 1.73x) but NOT enabled here: in the app its ~3 GiB device-side load stalls
        // inside llama_context building when it follows the final pass's HTP session in the
        // same process (reproduced twice on the Find N6; from a fresh process it loads in
        // 4.2 s and decodes fine). Stays on the CPU until the engine reclaims the HTP session
        // on release — then flip [runsOnNpu] and nothing else.
        runsOnNpu = false,
    );

    val source: ModelSource get() = ModelSource(downloadUrl, bytes, sha256)

    val model: HashedModel get() = HashedModel("llm/$fileName", mapOf("llm/$fileName" to sha256))

    val approximateSize: String get() = "~$downloadSizeMb MB download"
}
