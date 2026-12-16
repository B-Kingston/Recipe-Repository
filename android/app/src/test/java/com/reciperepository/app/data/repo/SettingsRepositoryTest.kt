package com.reciperepository.app.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.domain.ReasoningEffort
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = testDatabase(context)
        settings = SettingsRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun typed_settings_default_and_round_trip(): Unit = runBlocking {
        assertEquals(AI_PROVIDER_CODEX, settings.aiProvider())
        assertEquals(DEFAULT_CODEX_MODEL, settings.codexModel())
        assertEquals(DEFAULT_CLAUDE_MODEL, settings.claudeModel())
        assertEquals(ReasoningEffort.Low, settings.reasoningEffort())
        assertEquals(MeasurementSystem.Source, settings.measurementSystem())
        assertTrue(settings.recipeChatEnabled())
        assertNull(settings.mediaCleanerProvider())
        assertNull(settings.mediaCleanerModel())

        settings.setAiProvider(AI_PROVIDER_CLAUDE)
        settings.setCodexModel("gpt-6.1-sol")
        settings.setClaudeModel("claude-opus-5-5")
        settings.setReasoningEffort(ReasoningEffort.XHigh)
        settings.setMediaCleanerProvider("openai-compatible")
        settings.setMediaCleanerModel("small-model")
        settings.setMeasurementSystem(MeasurementSystem.Metric)
        settings.setRecipeChatEnabled(false)

        assertEquals(AI_PROVIDER_CLAUDE, settings.aiProvider())
        assertEquals("gpt-6.1-sol", settings.codexModel())
        assertEquals("claude-opus-5-5", settings.claudeModel())
        assertEquals(ReasoningEffort.XHigh, settings.reasoningEffort())
        assertEquals("openai-compatible", settings.mediaCleanerProvider())
        assertEquals("small-model", settings.mediaCleanerModel())
        assertEquals(MeasurementSystem.Metric, settings.measurementSystem())
        assertFalse(settings.recipeChatEnabled())

        settings.set("reasoning_effort", "bogus")
        settings.set("measurement_system", "cups")
        settings.setMediaCleanerProvider("   ")
        assertEquals(ReasoningEffort.Low, settings.reasoningEffort())
        assertEquals(MeasurementSystem.Source, settings.measurementSystem())
        assertNull(settings.mediaCleanerProvider())

        assertTrue(runCatching { settings.setAiProvider(" ") }.exceptionOrNull() is DataError.Invalid)
        assertEquals(AI_PROVIDER_CLAUDE, settings.aiProvider())

        settings.remove("model")
        assertEquals(DEFAULT_CODEX_MODEL, settings.codexModel())
    }

    @Test
    fun onboardingPreferencesDefaultOffAndRoundTrip(): Unit = runBlocking {
        assertFalse(settings.aiOnboardingDone())
        assertNull(settings.aiOnboardingChoice())

        settings.setAiOnboardingDone(true)
        settings.setAiOnboardingChoice("api:custom-openai")
        assertTrue(settings.aiOnboardingDone())
        assertEquals("api:custom-openai", settings.aiOnboardingChoice())

        assertTrue(
            runCatching { settings.setAiOnboardingChoice("   ") }.exceptionOrNull() is DataError.Invalid,
        )
        assertEquals("api:custom-openai", settings.aiOnboardingChoice())

        settings.clearAiOnboardingChoice()
        assertNull(settings.aiOnboardingChoice())
        assertTrue(settings.aiOnboardingDone())

        settings.setAiOnboardingDone(false)
        assertFalse(settings.aiOnboardingDone())
    }
}
