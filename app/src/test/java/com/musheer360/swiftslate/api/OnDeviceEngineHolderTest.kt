package com.musheer360.swiftslate.api

import android.content.ComponentCallbacks2
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class OnDeviceEngineHolderTest {

    private class FakeBackend(
        var isAvailable: Boolean = true,
        var loadOk: Boolean = true,
        var nextResult: NativeOnDevice.RawResult = NativeOnDevice.RawResult(NativeOnDevice.STATUS_OK, "Fixed text.")
    ) : OnDeviceBackend {
        val loadedPaths = mutableListOf<String>()
        var unloadCount = 0
        var cancelCount = 0
        var lastMaxTokens = -1
        var lastTemp = -1f

        override fun available(): Boolean = isAvailable
        override fun load(modelPath: String): Boolean {
            if (!loadOk) return false
            loadedPaths.add(modelPath)
            return true
        }
        override fun unload() { unloadCount++ }
        override fun cancel() { cancelCount++ }
        override fun generate(
            systemPrompt: String,
            userText: String,
            temperature: Float,
            maxTokens: Int
        ): NativeOnDevice.RawResult {
            lastTemp = temperature
            lastMaxTokens = maxTokens
            return nextResult
        }
    }

    @Test
    fun lazyLoadsOnceAndReusesSameModel() = runTest {
        val backend = FakeBackend()
        val holder = OnDeviceEngineHolder(backend, idleTimeoutMs = 90_000L, scope = backgroundScope)
        val model = File("/tmp/smollm2.gguf")

        assertFalse(holder.isLoaded())
        val first = holder.generate(model, "sys", "usr", 0.5)
        val second = holder.generate(model, "sys", "usr2", 0.3)

        assertTrue(first.isSuccess)
        assertTrue(second.isSuccess)
        assertEquals(listOf(model.absolutePath), backend.loadedPaths)
        assertEquals(512, backend.lastMaxTokens)
        assertEquals(0.3f, backend.lastTemp, 0.0001f)
    }

    @Test
    fun reloadsWhenModelFileChanges() = runTest {
        val backend = FakeBackend()
        val holder = OnDeviceEngineHolder(backend, idleTimeoutMs = 90_000L, scope = backgroundScope)
        val m1 = File("/tmp/smollm2.gguf")
        val m2 = File("/tmp/qwen.gguf")

        holder.generate(m1, "sys", "usr", 0.5)
        holder.generate(m2, "sys", "usr", 0.5)

        assertEquals(listOf(m1.absolutePath, m2.absolutePath), backend.loadedPaths)
    }

    @Test
    fun idleTimerUnloadsAfterTimeout() = runTest {
        val backend = FakeBackend()
        val holder = OnDeviceEngineHolder(backend, idleTimeoutMs = 90_000L, scope = backgroundScope)
        holder.generate(File("/tmp/smollm2.gguf"), "sys", "usr", 0.5)
        assertTrue(holder.isLoaded())

        advanceTimeBy(89_000L)
        runCurrent()
        assertEquals(0, backend.unloadCount)
        assertTrue(holder.isLoaded())

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(1, backend.unloadCount)
        assertFalse(holder.isLoaded())
    }

    @Suppress("DEPRECATION")
    @Test
    fun trimMemorySkipsUiHiddenAndUnloadsOnPressure() = runTest {
        val backend = FakeBackend()
        val holder = OnDeviceEngineHolder(backend, idleTimeoutMs = 90_000L, scope = backgroundScope)
        holder.generate(File("/tmp/smollm2.gguf"), "sys", "usr", 0.5)

        holder.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        runCurrent()
        assertEquals(0, backend.unloadCount)
        assertTrue(holder.isLoaded())

        holder.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        runCurrent()
        assertEquals(1, backend.unloadCount)
        assertFalse(holder.isLoaded())
    }

    @Test
    fun unloadIfLoadedOnlyAffectsMatchingModel() = runTest {
        val backend = FakeBackend()
        val holder = OnDeviceEngineHolder(backend, idleTimeoutMs = 90_000L, scope = backgroundScope)
        val m1 = File("/tmp/smollm2.gguf")
        val m2 = File("/tmp/qwen.gguf")

        holder.generate(m1, "sys", "usr", 0.5)
        holder.unloadIfLoaded(m2)
        assertEquals(0, backend.unloadCount)

        holder.unloadIfLoaded(m1)
        assertEquals(1, backend.unloadCount)
        assertFalse(holder.isLoaded())
    }

    @Test
    fun mapsTooLongAndTruncatedAndUnavailable() = runTest {
        val backend = FakeBackend(nextResult = NativeOnDevice.RawResult(NativeOnDevice.STATUS_TOO_LONG, "too long"))
        val holder = OnDeviceEngineHolder(backend, idleTimeoutMs = 90_000L, scope = backgroundScope)
        val model = File("/tmp/smollm2.gguf")

        val tooLong = holder.generate(model, "sys", "usr", 0.5)
        assertTrue(tooLong.exceptionOrNull() is OnDeviceInputTooLongException)

        backend.nextResult = NativeOnDevice.RawResult(NativeOnDevice.STATUS_TRUNCATED, "partial")
        val trunc = holder.generate(model, "sys", "usr", 0.5).getOrThrow()
        assertEquals("partial", trunc.text)
        assertTrue(trunc.truncated)

        val unavailableBackend = FakeBackend(isAvailable = false)
        val unavailableHolder = OnDeviceEngineHolder(unavailableBackend, scope = backgroundScope)
        val res = unavailableHolder.generate(model, "sys", "usr", 0.5)
        assertTrue(res.isFailure)
        assertTrue(unavailableBackend.loadedPaths.isEmpty())
    }

    @Test
    fun cancelledStatusThrowsCancellationException() = runTest {
        val backend = FakeBackend(nextResult = NativeOnDevice.RawResult(NativeOnDevice.STATUS_CANCELLED, "cancelled"))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = OnDeviceEngineHolder(
            backend = backend,
            idleTimeoutMs = 90_000L,
            scope = backgroundScope,
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher
        )
        val deferred = async {
            holder.generate(File("/tmp/smollm2.gguf"), "sys", "usr", 0.5)
        }
        runCurrent()
        assertTrue(deferred.isCancelled)
    }
}
