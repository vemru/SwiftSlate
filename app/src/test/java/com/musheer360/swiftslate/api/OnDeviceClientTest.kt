package com.musheer360.swiftslate.api

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Client framing tests with a fake engine: no native code, no GGUF on the JVM. */
class OnDeviceClientTest {

    private class FakeEngine(var result: Result<GenerateResult>) : OnDeviceEngine {
        var capturedModelFile: File? = null
        var capturedSystem: String? = null
        var capturedUser: String? = null
        var capturedTemperature: Double? = null

        override suspend fun generate(
            modelFile: File,
            systemPrompt: String,
            userText: String,
            temperature: Double
        ): Result<GenerateResult> {
            capturedModelFile = modelFile
            capturedSystem = systemPrompt
            capturedUser = userText
            capturedTemperature = temperature
            return result
        }
    }

    @Test
    fun generate_uses_minimal_prompt_no_input_fence_clamps_temp_and_strips_fences() = runBlocking {
        val engine = FakeEngine(Result.success(GenerateResult("```\nfixed text\n```")))
        val client = OnDeviceClient(engine)
        val modelFile = File("/tmp/model.gguf")

        val result = client.generate("Fix grammar, spelling, and punctuation errors.", "helo wurld", modelFile, 0.5)

        assertEquals(modelFile, engine.capturedModelFile)
        assertFalse(engine.capturedSystem!!.contains(ApiClientUtils.SYSTEM_PROMPT_PREFIX))
        assertTrue(engine.capturedSystem!!.contains("Proofread and fix grammar"))
        assertEquals("helo wurld", engine.capturedUser)
        assertEquals(OnDevicePrompts.MAX_TEMPERATURE, engine.capturedTemperature!!, 0.0)
        assertEquals("fixed text", result.getOrThrow().text)
    }

    @Test
    fun generate_preserves_lower_temperature_and_handles_custom_prompt() = runBlocking {
        val engine = FakeEngine(Result.success(GenerateResult("done")))
        val client = OnDeviceClient(engine)

        client.generate("Rewrite in pirate voice.", "ahoy", File("/tmp/m.gguf"), 0.0)

        assertEquals("Rewrite in pirate voice. Output only the final text.", engine.capturedSystem)
        assertEquals("ahoy", engine.capturedUser)
        assertEquals(0.0, engine.capturedTemperature!!, 0.0)
    }

    @Test
    fun generate_strips_reasoning_block() = runBlocking {
        val engine = FakeEngine(Result.success(GenerateResult("<think>drafting…</think>\nfinal answer")))
        val result = OnDeviceClient(engine).generate("Improve.", "text", File("/tmp/m.gguf"), 0.5)
        assertEquals("final answer", result.getOrThrow().text)
    }

    @Test
    fun generate_blank_output_is_failure() = runBlocking {
        val engine = FakeEngine(Result.success(GenerateResult("   ")))
        val result = OnDeviceClient(engine).generate("Fix.", "text", File("/tmp/m.gguf"), 0.5)
        assertTrue(result.isFailure)
    }

    @Test
    fun generate_engine_failure_propagates() = runBlocking {
        val engine = FakeEngine(Result.failure(Exception("engine unavailable")))
        val result = OnDeviceClient(engine).generate("Fix.", "text", File("/tmp/m.gguf"), 0.5)
        assertEquals("engine unavailable", result.exceptionOrNull()?.message)
    }
}
