package com.reciperepository.app.ui.onboarding

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.reciperepository.app.ai.flow.CodexSignIn
import com.reciperepository.app.ui.theme.RecipeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The onboarding screen renders every step's key content and routes its actions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class OnboardingScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun welcomeOffersStartAndSkip() {
        var started = false
        var skipped = false
        show(
            OnboardingUiState(loading = false, step = OnboardingStep.Welcome),
            OnboardingActions(
                onGetStarted = { started = true },
                onSkip = { skipped = true },
            ),
        )
        compose.onNodeWithText("Let’s get your kitchen AI ready").assertIsDisplayed()
        compose.onNodeWithTag("onboarding-get-started").performClick()
        compose.onNodeWithTag("onboarding-skip").performClick()
        compose.runOnIdle {
            assertTrue(started)
            assertTrue(skipped)
        }
    }

    @Test
    fun providerStepSelectsAProviderAndContinues() {
        var picked: OnboardingProvider? = null
        var continued = false
        show(
            OnboardingUiState(
                loading = false,
                step = OnboardingStep.Provider,
                provider = OnboardingProvider.Claude,
                codexConnected = true,
            ),
            OnboardingActions(
                onSelectProvider = { picked = it },
                onContinue = { continued = true },
            ),
        )
        compose.onNodeWithText("Codex (ChatGPT)").assertIsDisplayed()
        compose.onNodeWithText("Connected").assertIsDisplayed()
        compose.onNodeWithTag("onboarding-provider-codex").performClick()
        compose.onNodeWithTag("onboarding-continue").performClick()
        compose.runOnIdle {
            assertEquals(OnboardingProvider.Codex, picked)
            assertTrue(continued)
        }
    }

    @Test
    fun codexConnectShowsCodeAndOpenButton() {
        show(
            OnboardingUiState(
                loading = false,
                step = OnboardingStep.Connect,
                provider = OnboardingProvider.Codex,
                codex = CodexFlow.Waiting(
                    CodexSignIn("id", "ABCD-EFGH", "https://auth.openai.com/codex/device", 5000, 0),
                ),
            ),
            OnboardingActions(),
        )
        compose.onNodeWithText("ABCD-EFGH").assertIsDisplayed()
        compose.onNodeWithTag("onboarding-codex-open").assertIsDisplayed()
    }

    @Test
    fun apiConnectShowsCustomFieldsAndKeyField() {
        show(
            OnboardingUiState(
                loading = false,
                step = OnboardingStep.Connect,
                provider = OnboardingProvider.Api,
                api = ApiFlow(presetKey = "custom-openai", baseUrl = "https://example.com/v1"),
            ),
            OnboardingActions(),
        )
        compose.onNodeWithTag("onboarding-base-url").assertIsDisplayed()
        compose.onNodeWithTag("onboarding-api-key").assertIsDisplayed()
        compose.onNodeWithTag("onboarding-api-connect").assertIsDisplayed()
    }

    @Test
    fun doneStepShowsTheConnectedProviderAndFinishes() {
        var finished = false
        show(
            OnboardingUiState(
                loading = false,
                step = OnboardingStep.Done,
                provider = OnboardingProvider.Api,
                connected = ConnectedProvider(OnboardingProvider.Api, "OpenRouter"),
            ),
            OnboardingActions(onFinish = { finished = true }),
        )
        compose.onNodeWithText("You’re all set").assertIsDisplayed()
        compose.onNodeWithText("OpenRouter is connected and ready to help with your recipes.").assertIsDisplayed()
        compose.onNodeWithTag("onboarding-finish").performClick()
        compose.runOnIdle { assertTrue(finished) }
    }

    private fun show(state: OnboardingUiState, actions: OnboardingActions) {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                OnboardingScreen(state = state, actions = actions)
            }
        }
    }
}
