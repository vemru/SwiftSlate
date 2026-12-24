package com.musheer360.swiftslate.api

import android.content.ComponentCallbacks2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Low-level synchronous backend wrapped by [OnDeviceEngineHolder].
 * Tests provide a pure-JVM fake; production uses [NativeOnDeviceBackend].
 */
interface OnDeviceBackend {
    fun available(): Boolean
    fun load(modelPath: String): Boolean
    fun unload()
    fun cancel()
    fun generate(
        systemPrompt: String,
        userText: String,
        temperature: Float,
        maxTokens: Int
    ): NativeOnDevice.RawResult
}

object NativeOnDeviceBackend : OnDeviceBackend {
    override fun available(): Boolean = NativeOnDevice.available()
    override fun load(modelPath: String): Boolean = NativeOnDevice.load(modelPath)
    override fun unload() = NativeOnDevice.unload()
    override fun cancel() = NativeOnDevice.cancel()
    override fun generate(
        systemPrompt: String,
        userText: String,
        temperature: Float,
        maxTokens: Int
    ): NativeOnDevice.RawResult = NativeOnDevice.generate(systemPrompt, userText, temperature, maxTokens)
}

/**
 * Process-wide lifecycle manager for the on-device LLM:
 * - lazy load on first explicit trigger
 * - Mutex serialization across AccessibilityService and ProcessText sheet
 * - automatic unload after [idleTimeoutMs] (default 90s) with zero polling
 * - immediate unload on memory trim or when deleting the active model
 * - cooperative cancellation forwarding to native llama_set_abort_callback
 */
class OnDeviceEngineHolder(
    private val backend: OnDeviceBackend = NativeOnDeviceBackend,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default
) : OnDeviceEngine {

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 90_000L
        const val DEFAULT_MAX_OUTPUT_TOKENS = 512
    }

    private val mutex = Mutex()
    private val timerLock = Any()
    private var idleJob: Job? = null

    @Volatile
    private var loadedPath: String? = null

    override suspend fun generate(
        modelFile: File,
        systemPrompt: String,
        userText: String,
        temperature: Double
    ): Result<GenerateResult> {
        cancelIdleTimer()
        try {
            return mutex.withLock {
                if (!backend.available()) {
                    return@withLock Result.failure(Exception("On-device engine unavailable"))
                }
                val path = modelFile.absolutePath
                if (loadedPath != path) {
                    val ok = withContext(ioDispatcher) { backend.load(path) }
                    if (!ok) {
                        loadedPath = null
                        return@withLock Result.failure(Exception("Failed to load on-device model"))
                    }
                    loadedPath = path
                }
                val raw = try {
                    withContext(computeDispatcher) {
                        backend.generate(
                            systemPrompt = systemPrompt,
                            userText = userText,
                            temperature = temperature.toFloat(),
                            maxTokens = maxOutputTokens
                        )
                    }
                } catch (e: CancellationException) {
                    backend.cancel()
                    throw e
                }
                when (raw.status) {
                    NativeOnDevice.STATUS_OK ->
                        Result.success(GenerateResult(raw.text, truncated = false))
                    NativeOnDevice.STATUS_TRUNCATED ->
                        Result.success(GenerateResult(raw.text, truncated = true))
                    NativeOnDevice.STATUS_TOO_LONG ->
                        Result.failure(OnDeviceInputTooLongException(raw.text))
                    NativeOnDevice.STATUS_CANCELLED ->
                        throw CancellationException("On-device generation cancelled")
                    NativeOnDevice.STATUS_NOT_LOADED -> {
                        loadedPath = null
                        Result.failure(Exception("On-device model not loaded"))
                    }
                    else -> Result.failure(Exception(raw.text.ifBlank { "On-device generation failed" }))
                }
            }
        } finally {
            if (loadedPath != null) {
                scheduleIdleUnload()
            }
        }
    }

    /**
     * Unloads the model immediately if loaded. Safe to call from main thread
     * (e.g. [SwiftSlateApp.onTrimMemory]) because work runs asynchronously.
     */
    fun unload() {
        cancelIdleTimer()
        backend.cancel()
        scope.launch {
            mutex.withLock {
                if (loadedPath != null) {
                    backend.unload()
                    loadedPath = null
                }
            }
        }
    }

    /** Unloads immediately if the specified model file is currently resident. */
    suspend fun unloadIfLoaded(modelFile: File) {
        val target = modelFile.absolutePath
        if (loadedPath != target) return
        cancelIdleTimer()
        backend.cancel()
        mutex.withLock {
            if (loadedPath == target) {
                backend.unload()
                loadedPath = null
            }
        }
    }

    /**
     * Releases the model under real memory pressure while avoiding premature
     * unload when the user leaves Settings to type in another app
     * (TRIM_MEMORY_UI_HIDDEN fires immediately when backgrounding the UI).
     */
    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        if (loadedPath == null) return
        val shouldUnload = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (shouldUnload) {
            unload()
        }
    }

    internal fun isLoaded(): Boolean = loadedPath != null

    private fun scheduleIdleUnload() {
        synchronized(timerLock) {
            idleJob?.cancel()
            idleJob = scope.launch {
                delay(idleTimeoutMs)
                mutex.withLock {
                    if (loadedPath != null) {
                        backend.unload()
                        loadedPath = null
                    }
                }
            }
        }
    }

    private fun cancelIdleTimer() {
        synchronized(timerLock) {
            idleJob?.cancel()
            idleJob = null
        }
    }
}
