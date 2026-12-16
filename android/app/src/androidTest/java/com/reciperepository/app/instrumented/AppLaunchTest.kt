package com.reciperepository.app.instrumented

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.reciperepository.app.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real RecipeApp launch: the Keystore-backed SecretStore, the on-disk Room
 * database and startUp() housekeeping all run in the application process.
 */
@RunWith(AndroidJUnit4::class)
class AppLaunchTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Before
    fun resetData() = runBlocking { clearDatabase() }

    @Test
    fun launchesEmptyThenOpensARecipeAndItsChat() {
        // A fresh install opens the first-run AI guide; dismiss it like a new cook would.
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithTag("onboarding-skip").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("No recipes yet.").fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithTag("onboarding-skip").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("onboarding-skip").performClick()
        }
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithText("No recipes yet.").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("No recipes yet.").assertIsDisplayed()

        val title = "Launch shakshuka"
        runBlocking { recipeApp.container.recipes.createRecipe(generatedRecipe(title = title)) }

        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(title).performClick()

        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithText("Ask").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText(title).onFirst().assertIsDisplayed()
        compose.onNodeWithText("Ask").performClick()

        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithText("Ask about this recipe").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Ask about this recipe").assertIsDisplayed()
    }

    private companion object {
        const val TIMEOUT = 15_000L
    }
}
