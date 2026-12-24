package com.musheer360.swiftslate.model

import java.io.File

/**
 * Pinned on-device GGUF catalogue. Sizes and SHA-256 hashes are verified
 * against the upstream files (Hugging Face LFS oids); a download whose hash
 * or size does not match is treated as absent, never loaded. Deliberately
 * capped at sub-0.5B models: writing help only, smallest first.
 */
object OnDeviceModels {

    data class Spec(
        val id: String,
        val fileName: String,
        val displayName: String,
        val sizeBytes: Long,
        val sha256Hex: String,
        val downloadUrl: String
    )

    const val SMOLLM2_ID = "smollm2-360m-q4_k_m"
    const val QWEN_ID = "qwen2.5-0.5b-q4_k_m"
    const val QWEN_15B_ID = "qwen2.5-1.5b-q4_k_m"

    /**
     * Default model: Qwen2.5 1.5B (<1 GB) decisively outperformed both 360M
     * and 0.5B on the 20-case writing evaluation while keeping the same
     * ChatML template and Apache-2.0 weights. Smaller models stay selectable.
     */
    const val DEFAULT_ID = QWEN_15B_ID

    val SPECS: List<Spec> = listOf(
        Spec(
            id = SMOLLM2_ID,
            fileName = "SmolLM2-360M-Instruct-Q4_K_M.gguf",
            displayName = "SmolLM2 360M · Q4_K_M (258 MiB)",
            sizeBytes = 270_590_880L,
            sha256Hex = "2fa3f013dcdd7b99f9b237717fa0b12d75bbb89984cc1274be1471a465bac9c2",
            downloadUrl = "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/main/SmolLM2-360M-Instruct-Q4_K_M.gguf"
        ),
        Spec(
            id = QWEN_ID,
            fileName = "Qwen2.5-0.5B-Instruct-Q4_K_M.gguf",
            displayName = "Qwen2.5 0.5B · Q4_K_M (379 MiB)",
            sizeBytes = 397_808_192L,
            sha256Hex = "6eb923e7d26e9cea28811e1a8e852009b21242fb157b26149d3b188f3a8c8653",
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/Qwen2.5-0.5B-Instruct-Q4_K_M.gguf"
        ),
        Spec(
            id = QWEN_15B_ID,
            fileName = "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf",
            displayName = "Qwen2.5 1.5B · Q4_K_M (940 MiB)",
            sizeBytes = 986_048_768L,
            sha256Hex = "1adf0b11065d8ad2e8123ea110d1ec956dab4ab038eab665614adba04b6c3370",
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf"
        )
    )

    /** Whitelist-sanitize a stored id; anything else (incl. paths) is the default. */
    fun sanitize(id: String?): String {
        val trimmed = id?.trim()
        return SPECS.firstOrNull { it.id == trimmed }?.id ?: DEFAULT_ID
    }

    fun spec(id: String?): Spec = SPECS.first { it.id == sanitize(id) }

    fun fileIn(dir: File, id: String?): File = File(dir, spec(id).fileName)
}
