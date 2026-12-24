package com.musheer360.swiftslate.provider

import com.musheer360.swiftslate.model.GeminiModels
import com.musheer360.swiftslate.model.GroqModels
import com.musheer360.swiftslate.model.PrefKeys
import com.musheer360.swiftslate.model.OnDeviceModels
import com.musheer360.swiftslate.model.ProviderType
import org.junit.Assert.*
import org.junit.Test

/** Pure unit tests for provider routing/config. No Android deps. */
class ProviderConfigTest {

    @Test
    fun forType_routes_each_provider() {
        assertSame(GeminiConfig, Providers.forType(ProviderType.GEMINI))
        assertSame(GroqConfig, Providers.forType(ProviderType.GROQ))
        assertSame(CustomConfig, Providers.forType(ProviderType.CUSTOM))
    }

    @Test
    fun forType_defaults_to_gemini_for_null_or_unknown() {
        assertSame(GeminiConfig, Providers.forType(null))
        assertSame(GeminiConfig, Providers.forType("nonsense"))
    }

    @Test
    fun transports_are_correct() {
        assertEquals(Transport.GEMINI_NATIVE, GeminiConfig.transport)
        assertEquals(Transport.OPENAI_COMPAT, GroqConfig.transport)
        assertEquals(Transport.OPENAI_COMPAT, CustomConfig.transport)
    }

    @Test
    fun model_pref_keys_and_defaults() {
        assertEquals(PrefKeys.GEMINI_MODEL, GeminiConfig.modelPrefKey)
        assertEquals(PrefKeys.GROQ_MODEL, GroqConfig.modelPrefKey)
        assertEquals(PrefKeys.CUSTOM_MODEL, CustomConfig.modelPrefKey)
        assertEquals(GeminiModels.DEFAULT, GeminiConfig.defaultModel)
        assertEquals(GroqModels.DEFAULT, GroqConfig.defaultModel)
        assertEquals("", CustomConfig.defaultModel)
    }

    @Test
    fun endpoint_resolution() {
        assertEquals(GroqConfig.ENDPOINT, GroqConfig.resolveEndpoint("ignored"))
        assertEquals("", GeminiConfig.resolveEndpoint("ignored"))
        assertEquals("https://my.endpoint/v1", CustomConfig.resolveEndpoint("https://my.endpoint/v1"))
    }

    @Test
    fun jsonObjectMode_only_groq_and_only_when_enabled() {
        assertTrue(GroqConfig.useJsonObjectMode(true))
        assertFalse(GroqConfig.useJsonObjectMode(false))
        assertFalse(GeminiConfig.useJsonObjectMode(true))
        assertFalse(CustomConfig.useJsonObjectMode(true))
    }

    @Test
    fun isConfigured_only_custom_requires_both() {
        assertTrue(GeminiConfig.isConfigured("", ""))
        assertTrue(GroqConfig.isConfigured("m", ""))
        assertTrue(CustomConfig.isConfigured("m", "https://x"))
        assertFalse(CustomConfig.isConfigured("", "https://x"))
        assertFalse(CustomConfig.isConfigured("m", ""))
        assertFalse(CustomConfig.isConfigured("m", "   "))
    }

    @Test
    fun custom_model_is_trimmed_and_null_safe() {
        assertEquals("gpt-4o", CustomConfig.sanitizeModel("  gpt-4o  "))
        assertEquals("", CustomConfig.sanitizeModel(null))
    }

    @Test
    fun ondevice_routing_transport_and_defaults() {
        assertSame(OnDeviceConfig, Providers.forType(ProviderType.ONDEVICE))
        assertEquals(Transport.ONDEVICE, OnDeviceConfig.transport)
        assertEquals(PrefKeys.ONDEVICE_MODEL, OnDeviceConfig.modelPrefKey)
        assertEquals(OnDeviceModels.DEFAULT_ID, OnDeviceConfig.defaultModel)
        assertEquals("", OnDeviceConfig.resolveEndpoint("ignored"))
        assertFalse(OnDeviceConfig.useJsonObjectMode(true))
    }

    @Test
    fun ondevice_model_sanitize_is_whitelist_only() {
        assertEquals(OnDeviceModels.SMOLLM2_ID, OnDeviceConfig.sanitizeModel(OnDeviceModels.SMOLLM2_ID))
        assertEquals(OnDeviceModels.QWEN_ID, OnDeviceConfig.sanitizeModel("  ${OnDeviceModels.QWEN_ID}  "))
        assertEquals(OnDeviceModels.DEFAULT_ID, OnDeviceConfig.sanitizeModel("some/remote-model.gguf"))
        assertEquals(OnDeviceModels.DEFAULT_ID, OnDeviceConfig.sanitizeModel(null))
        assertEquals(OnDeviceModels.DEFAULT_ID, OnDeviceConfig.sanitizeModel(""))
    }

    @Test
    fun ondevice_catalog_pins_exact_sizes_and_hashes() {
        val smol = OnDeviceModels.spec(OnDeviceModels.SMOLLM2_ID)
        assertEquals(270_590_880L, smol.sizeBytes)
        assertEquals("2fa3f013dcdd7b99f9b237717fa0b12d75bbb89984cc1274be1471a465bac9c2", smol.sha256Hex)
        val qwen = OnDeviceModels.spec(OnDeviceModels.QWEN_ID)
        assertEquals(397_808_192L, qwen.sizeBytes)
        assertEquals("6eb923e7d26e9cea28811e1a8e852009b21242fb157b26149d3b188f3a8c8653", qwen.sha256Hex)
        val qwen15b = OnDeviceModels.spec(OnDeviceModels.QWEN_15B_ID)
        assertEquals(986_048_768L, qwen15b.sizeBytes)
        assertEquals("1adf0b11065d8ad2e8123ea110d1ec956dab4ab038eab665614adba04b6c3370", qwen15b.sha256Hex)
        for (spec in OnDeviceModels.SPECS) {
            assertEquals(64, spec.sha256Hex.length)
            assertTrue(spec.downloadUrl.startsWith("https://huggingface.co/"))
            assertTrue(spec.sizeBytes in 200_000_000..1_000_000_000)
        }
        // Unknown ids collapse to the default (smallest) model, never a remote path.
        assertEquals(OnDeviceModels.DEFAULT_ID, OnDeviceModels.spec("../../etc/passwd").id)
    }

    @Test
    fun ondevice_isConfigured_requires_exact_size_file() {
        val dir = java.nio.file.Files.createTempDirectory("ondevice-test").toFile()
        try {
            val spec = OnDeviceModels.spec(OnDeviceModels.SMOLLM2_ID)
            val file = java.io.File(dir, spec.fileName)
            assertFalse(OnDeviceConfig.isConfigured(spec.id, file.absolutePath))
            // Sparse file at exactly the pinned size: presence + size gate passes.
            java.io.RandomAccessFile(file, "rw").use { it.setLength(spec.sizeBytes) }
            assertTrue(OnDeviceConfig.isConfigured(spec.id, file.absolutePath))
            // One byte short is a truncated download, not a model.
            java.io.RandomAccessFile(file, "rw").use { it.setLength(spec.sizeBytes - 1) }
            assertFalse(OnDeviceConfig.isConfigured(spec.id, file.absolutePath))
            // Unknown model id never configures, whatever the endpoint says.
            java.io.RandomAccessFile(file, "rw").use { it.setLength(spec.sizeBytes) }
            assertFalse(OnDeviceConfig.isConfigured("unknown-model", file.absolutePath))
            assertFalse(OnDeviceConfig.isConfigured(spec.id, ""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun gemini_config_sanitizes_and_exposes_thinking_level() {
        assertEquals(GeminiModels.DEFAULT, GeminiConfig.sanitizeModel("gemini-2.5-flash-lite")) // retired
        assertEquals("gemini-3.7-pro", GeminiConfig.sanitizeModel("  gemini-3.7-pro  ")) // dynamic pass-through
        assertEquals("low", GeminiConfig.thinkingLevel(GeminiModels.DEFAULT))
    }

    @Test
    fun groq_config_delegates_reasoning_params() {
        assertEquals(
            mapOf("reasoning_effort" to "medium", "include_reasoning" to false),
            GroqConfig.reasoningParams("openai/gpt-oss-120b")
        )
        assertTrue(GroqConfig.reasoningParams("llama-3.1-8b-instant").isEmpty())
        // Non-Gemini providers expose no thinking level.
        assertNull(GroqConfig.thinkingLevel("openai/gpt-oss-120b"))
        assertNull(CustomConfig.thinkingLevel("anything"))
        // Non-Groq providers add no reasoning params.
        assertTrue(GeminiConfig.reasoningParams("x").isEmpty())
        assertTrue(CustomConfig.reasoningParams("x").isEmpty())
    }

    // --- EndpointValidator ---

    @Test
    fun endpointValidator_acceptsHttpsPublicAndPrivate() {
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("https://api.example.com/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("https://192.168.1.5:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("https://8.8.8.8/v1"))
    }

    @Test
    fun endpointValidator_acceptsHttpForPrivateLanHosts() {
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://localhost:11434/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://127.0.0.1:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://10.0.2.2:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://10.1.2.3:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://192.168.1.5:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://172.16.0.1:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://172.31.255.254:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://169.254.0.1:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://100.64.0.1:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://100.127.255.254:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://my-nas.local:8080/v1"))
        assertEquals(EndpointValidator.Error.NONE, EndpointValidator.validate("http://[::1]:8080/v1"))
    }

    @Test
    fun endpointValidator_rejectsHttpForPublicHosts() {
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://api.example.com/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://8.8.8.8/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://192.168.5.5.5:8080/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://172.15.0.1:8080/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://172.32.0.1:8080/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://100.63.255.254:8080/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://100.128.0.1:8080/v1"))
    }

    @Test
    fun endpointValidator_rejectsMalformedOrMissingScheme() {
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate(""))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("api.example.com/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("ftp://example.com/v1"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http://"))
        assertEquals(EndpointValidator.Error.INVALID, EndpointValidator.validate("http:// 192.168.1.5:8080"))
    }

    @Test
    fun endpointValidator_isPrivateEndpoint() {
        assertTrue(EndpointValidator.isPrivateEndpoint("http://localhost:8080/v1"))
        assertTrue(EndpointValidator.isPrivateEndpoint("http://127.0.0.1:11434/v1"))
        assertTrue(EndpointValidator.isPrivateEndpoint("https://my-nas.local/v1"))
        assertFalse(EndpointValidator.isPrivateEndpoint("https://api.openai.com/v1"))
        assertFalse(EndpointValidator.isPrivateEndpoint("http://8.8.8.8/v1"))
        assertFalse(EndpointValidator.isPrivateEndpoint(""))
    }
}
