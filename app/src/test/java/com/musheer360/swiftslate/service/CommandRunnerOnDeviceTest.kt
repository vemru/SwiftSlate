package com.musheer360.swiftslate.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.musheer360.swiftslate.api.GeminiClient
import com.musheer360.swiftslate.api.GenerateResult
import com.musheer360.swiftslate.api.OnDeviceClient
import com.musheer360.swiftslate.api.OnDeviceEngine
import com.musheer360.swiftslate.api.OpenAICompatibleClient
import com.musheer360.swiftslate.manager.KeyCipher
import com.musheer360.swiftslate.manager.KeyManager
import com.musheer360.swiftslate.model.OnDeviceModels
import com.musheer360.swiftslate.model.PrefKeys
import com.musheer360.swiftslate.model.ProviderType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Identity cipher: the runner tests never store real keys. */
private class FakeCipher : KeyCipher {
    override val available: Boolean = true
    override fun encrypt(plainText: String): String = plainText
    override fun decrypt(encrypted: String): String = encrypted
}

private class FakeEngine(var result: Result<GenerateResult>) : OnDeviceEngine {
    val calls = AtomicInteger(0)
    override suspend fun generate(
        modelFile: File,
        systemPrompt: String,
        userText: String,
        temperature: Double
    ): Result<GenerateResult> {
        calls.incrementAndGet()
        return result
    }
}

/**
 * Branch-dispatch tests for the on-device path. The Unavailable/Failure
 * message branches resolve R.string via Context, which needs merged
 * resources (includeAndroidResources is off project-wide — enabling it
 * breaks 130 existing Robolectric tests), so those outcomes are pinned by
 * ProviderConfigTest's isConfigured cases instead; here we cover the
 * paths that return data objects without touching resources.
 */
@RunWith(RobolectricTestRunner::class)
class CommandRunnerOnDeviceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val keyManager = KeyManager(context, FakeCipher())

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        File(context.filesDir, "models").deleteRecursively()
        prefs.edit()
            .putString(PrefKeys.PROVIDER_TYPE, ProviderType.ONDEVICE)
            .putString(PrefKeys.ONDEVICE_MODEL, OnDeviceModels.SMOLLM2_ID)
            .commit()
        val spec = OnDeviceModels.spec(OnDeviceModels.SMOLLM2_ID)
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        RandomAccessFile(File(dir, spec.fileName), "rw").use { it.setLength(spec.sizeBytes) }
    }

    private fun run(engine: FakeEngine, firstAttempt: AtomicBoolean = AtomicBoolean(false)) =
        runBlocking {
            runTextCommand(
                context, keyManager, GeminiClient(), OpenAICompatibleClient(),
                prompt = "Fix grammar.", text = "helo wurld",
                onDeviceClient = OnDeviceClient(engine)
            ) { firstAttempt.set(true) }
        }

    @Test
    fun ondevice_ready_model_returns_success_and_fires_first_attempt() {
        val engine = FakeEngine(Result.success(GenerateResult("fixed")))
        val firstAttempt = AtomicBoolean(false)

        val outcome = run(engine, firstAttempt)

        assertEquals(CommandOutcome.Success("fixed"), outcome)
        assertEquals(1, engine.calls.get())
        assertTrue(firstAttempt.get())
    }

    @Test
    fun ondevice_refusal_text_maps_to_refusal() {
        val engine = FakeEngine(Result.success(GenerateResult("I can't help with that.")))

        val outcome = run(engine)

        assertEquals(CommandOutcome.Refusal, outcome)
    }
}
