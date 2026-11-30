package com.voicepad.app.llm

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
    val downloadUrl: String,
    val downloadSizeMb: Int,
    val inferenceRamGb: Double,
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
        "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-Q4_K_M.gguf",
        731,
        1.0,
    ),
    /** Smallest of the current generation: quicker to read, a little more literal. */
    QWEN_3_5_0_8B(
        "Qwen3.5 0.8B",
        "Qwen3.5 0.8B",
        "Qwen3.5-0.8B-Q4_0.gguf",
        "https://huggingface.co/ggml-org/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_0.gguf",
        563,
        0.8,
    ),
    QWEN_0_5B(
        "Qwen2.5 0.5B Instruct",
        "Qwen 0.5B",
        "qwen2.5-0.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        469,
        0.6,
    ),
    GEMMA_3_1B(
        "Gemma 3 1B it",
        "Gemma 1B",
        "gemma-3-1b-it-Q4_K_M.gguf",
        "https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf",
        769,
        0.9,
    ),
    QWEN_1_5B(
        "Qwen2.5 1.5B Instruct",
        "Qwen 1.5B",
        "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        1066,
        1.2,
    );

    val approximateSize: String get() = "~$downloadSizeMb MB download"
}
