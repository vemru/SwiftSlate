package com.musheer360.swiftslate.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Raw on-device generation backend. The native engine (llama.cpp via JNI,
 * Step 3) implements this; unit tests use a fake. Implementations own the
 * model lifecycle (load/unload, thread and context caps) — the client only
 * applies the same framing and output cleanup as the network clients, so a
 * command behaves identically regardless of provider.
 */
interface OnDeviceEngine {
    suspend fun generate(
        modelFile: File,
        systemPrompt: String,
        userText: String,
        temperature: Double
    ): Result<GenerateResult>
}

/**
 * Production engine placeholder until the JNI bridge lands (Step 3):
 * reports unavailable rather than guessing, and the runner surfaces that
 * as a localized failure with the user's text restored.
 */
object NativeOnDeviceEngine : OnDeviceEngine {
    override suspend fun generate(
        modelFile: File,
        systemPrompt: String,
        userText: String,
        temperature: Double
    ): Result<GenerateResult> {
        // Step 3 replaces the placeholder failure below with the llama.cpp
        // bridge; the availability probe already exercises the JNI lib.
        NativeOnDevice.available()
        return Result.failure(Exception("On-device engine unavailable"))
    }
}

class OnDeviceClient(
    private val engine: OnDeviceEngine = NativeOnDeviceEngine
) {
    suspend fun generate(
        prompt: String,
        text: String,
        modelFile: File,
        temperature: Double
    ): Result<GenerateResult> = withContext(Dispatchers.Default) {
        val result = engine.generate(
            modelFile = modelFile,
            systemPrompt = ApiClientUtils.SYSTEM_PROMPT_PREFIX + prompt,
            userText = ApiClientUtils.wrapUserText(text),
            temperature = temperature
        )
        val generated = result.getOrNull() ?: return@withContext result
        val cleaned = ApiClientUtils.stripMarkdownFences(
            ApiClientUtils.stripReasoningBlock(generated.text)
        )
        // Same contract as the network clients: blank output is a failure,
        // never a successful empty replacement.
        if (cleaned.isBlank()) {
            return@withContext Result.failure(Exception("Model returned empty response"))
        }
        Result.success(GenerateResult(cleaned, truncated = generated.truncated))
    }
}
