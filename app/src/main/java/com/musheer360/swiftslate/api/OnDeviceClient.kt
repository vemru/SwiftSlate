package com.musheer360.swiftslate.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Raised when the formatted prompt exceeds the on-device context budget. */
class OnDeviceInputTooLongException(message: String = "Input exceeds context window") : Exception(message)

/**
 * Raw on-device generation backend. The native engine (llama.cpp via JNI)
 * implements this via [OnDeviceEngineHolder]; unit tests use a fake.
 * Implementations own the model lifecycle (load/unload, thread and context
 * caps) — the client only applies the same framing and output cleanup as the
 * network clients, so a command behaves identically regardless of provider.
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
 * Fallback process-wide engine instance for callers that don't inject one
 * directly (tests use fakes; app entry points pass [SwiftSlateApp.onDeviceEngineHolder]).
 */
object NativeOnDeviceEngine : OnDeviceEngine {
    val holder: OnDeviceEngineHolder = OnDeviceEngineHolder()

    override suspend fun generate(
        modelFile: File,
        systemPrompt: String,
        userText: String,
        temperature: Double
    ): Result<GenerateResult> = holder.generate(modelFile, systemPrompt, userText, temperature)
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
