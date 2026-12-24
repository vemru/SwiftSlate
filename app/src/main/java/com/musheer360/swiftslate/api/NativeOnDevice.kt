package com.musheer360.swiftslate.api

/**
 * JNI entry into libswiftslate_ondevice (arm64-v8a), backed by statically linked
 * llama.cpp. Loading is best-effort: on a host JVM or unsupported ABI the library
 * is absent and [available] returns false without crashing.
 */
object NativeOnDevice {

    const val STATUS_OK = 0
    const val STATUS_TRUNCATED = 1
    const val STATUS_TOO_LONG = 2
    const val STATUS_CANCELLED = 3
    const val STATUS_NOT_LOADED = 4
    const val STATUS_ERROR = 5

    data class RawResult(val status: Int, val text: String)

    private val loaded: Boolean = try {
        System.loadLibrary("swiftslate_ondevice")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic
    external fun isAvailable(): Boolean

    @JvmStatic
    external fun nativeLoad(modelPath: String): Boolean

    @JvmStatic
    external fun nativeUnload()

    @JvmStatic
    external fun nativeCancel()

    /**
     * Returns a byte array whose first byte is a `STATUS_*` code and whose
     * remaining bytes are standard UTF-8 text (avoiding JNI Modified UTF-8
     * issues on emoji and multi-byte sequences).
     */
    @JvmStatic
    external fun nativeGenerate(
        systemPrompt: String,
        userText: String,
        temperature: Float,
        maxTokens: Int
    ): ByteArray?

    fun available(): Boolean = loaded && try {
        isAvailable()
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun load(modelPath: String): Boolean = loaded && try {
        nativeLoad(modelPath)
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun unload() {
        if (!loaded) return
        try {
            nativeUnload()
        } catch (_: UnsatisfiedLinkError) {
            // Library unavailable on this ABI.
        }
    }

    fun cancel() {
        if (!loaded) return
        try {
            nativeCancel()
        } catch (_: UnsatisfiedLinkError) {
            // Library unavailable on this ABI.
        }
    }

    fun generate(
        systemPrompt: String,
        userText: String,
        temperature: Float,
        maxTokens: Int
    ): RawResult {
        if (!loaded) return RawResult(STATUS_ERROR, "Native library unavailable")
        val bytes = try {
            nativeGenerate(systemPrompt, userText, temperature, maxTokens)
        } catch (_: UnsatisfiedLinkError) {
            return RawResult(STATUS_ERROR, "Native library unavailable")
        } ?: return RawResult(STATUS_ERROR, "Native engine returned null")
        if (bytes.isEmpty()) return RawResult(STATUS_ERROR, "Native engine returned empty payload")
        val status = bytes[0].toInt() and 0xFF
        val text = if (bytes.size > 1) {
            bytes.decodeToString(startIndex = 1, endIndex = bytes.size, throwOnInvalidSequence = false)
        } else {
            ""
        }
        return RawResult(status, text)
    }
}
