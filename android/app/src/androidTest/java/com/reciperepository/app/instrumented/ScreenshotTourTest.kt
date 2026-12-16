package com.reciperepository.app.instrumented

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.reciperepository.app.MainActivity
import com.reciperepository.app.data.repo.RecipeDetails
import com.reciperepository.app.domain.Source
import com.reciperepository.app.media.engine.frames.DishPhotoCandidates
import com.reciperepository.app.ui.components.NavPillDefaults
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A screenshot tour that drives the real app: one rich recipe is seeded
 * through the container, then every main screen is reached through the UI and
 * captured. Navigation is semantic only, so the same tour runs on the phone
 * and on a tablet (where the library is list-detail and chat may be a pane).
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTourTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val title = "Saffron shakshuka"
    private lateinit var screenshots: File

    @Before
    fun seed() = runBlocking {
        clearDatabase()
        val recipe = generatedRecipe(
            title = title,
            description = "Eggs poached in a spiced tomato sauce, finished with saffron.",
        )
        val recipeId = recipeApp.container.recipes.createRecipe(
            recipe,
            sources = listOf(
                Source("Serious Eats", "https://www.seriouseats.com/shakshuka"),
                Source("NYT Cooking", "https://cooking.nytimes.com/recipes/shakshuka"),
            ),
        )
        recipeApp.container.recipes.updateRecipe(
            recipeId,
            RecipeDetails(
                title = title,
                description = recipe.description + " Best with warm bread.",
                servings = 4,
                prepMinutes = 10,
                cookMinutes = 25,
                plateName = recipe.plateName,
            ),
        )
        recipeApp.container.notes.insertNote(
            recipeId,
            version = null,
            body = "The eggs needed two extra minutes.",
        )
        val video = copyAsset(
            "media/engine/recipe-clip.mp4",
            File(appContext.cacheDir, "media/engine/recipe-clip.mp4"),
        )
        val photo = DishPhotoCandidates().extract(video, listOf(1, 3), 4, mutableListOf()).first()
        recipeApp.container.recipes.uploadThumbnail(recipeId, photo.jpeg)

        val widthDp = compose.activity.resources.configuration.screenWidthDp
        screenshots = File(
            checkNotNull(compose.activity.getExternalFilesDir("screenshots")),
            "${widthDp}dp",
        ).apply { mkdirs() }
    }

    @Test
    fun toursTheLibraryRecipeChartChatEditorNotesVersionsAndSettings() {
        // On a fresh install the first-run AI guide comes before the library.
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithTag("onboarding-skip").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithTag("onboarding-skip").fetchSemanticsNodes().isNotEmpty()) {
            shot("00-onboarding")
            compose.onNodeWithTag("onboarding-skip").performClick()
        }
        awaitText(title)
        shot("01-library")

        compose.onNodeWithText(title).performClick()
        awaitText("Start cooking")
        shot("02-recipe-card")

        compose.onNodeWithText("Start cooking").performClick()
        awaitText("Step 1")
        compose.onNodeWithText("Next →").performScrollTo()
        shot("03-flow-chart")

        compose.onNodeWithText("Ask").performScrollTo().performClick()
        awaitText("Ask about this recipe")
        shot("04-chat")
        closeChat()

        openRecipeMenu("Edit")
        awaitText("Edit recipe")
        shot("05-edit")
        compose.onNodeWithContentDescription("Back").performClick()
        returnToRecipe()

        openRecipeMenu("Notes")
        awaitText("The eggs needed two extra minutes.")
        shot("06-notes")
        compose.onNodeWithContentDescription("Back").performClick()
        returnToRecipe()

        openRecipeMenu("Versions")
        awaitText("Current")
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(hasText("Versions") and hasClickAction()).fetchSemanticsNodes().isEmpty()
        }
        shot("07-versions")
        compose.onNodeWithContentDescription("Back").performClick()
        returnToRecipe()

        // On a phone the recipe is still open; on a tablet the library and its
        // detail pane are back. Only the compact width must return to the list,
        // where the nav pill shows again.
        if (compose.onAllNodesWithTag(NavPillDefaults.TAG).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithContentDescription("Back").performClick()
        }
        val settingsTab = hasText("Settings") and hasClickAction() and hasAnyAncestor(hasTestTag(NavPillDefaults.TAG))
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(settingsTab).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(settingsTab).performClick()
        awaitText("AI provider")
        shot("08-settings")
    }

    /** Back from a pushed screen lands on the recipe (phone) or the library (tablet). */
    private fun returnToRecipe() {
        if (compose.onAllNodesWithText("Start cooking").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText(title).performClick()
        }
        awaitText("Start cooking")
    }

    private fun openRecipeMenu(item: String) {
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithText(item).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(item) and hasClickAction()).performClick()
    }

    private fun closeChat() {
        if (compose.onAllNodesWithContentDescription("Close").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithContentDescription("Close").performClick()
        } else {
            // The sheet is its own dialog window, so a raw back key reaches it.
            InstrumentationRegistry.getInstrumentation()
                .sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithText("Ask about this recipe").fetchSemanticsNodes().isEmpty()
        }
    }

    /**
     * A modal sheet lives in its own window, so capture the display then; every
     * in-activity screen is captured through its Compose root.
     */
    private fun shot(name: String) {
        compose.waitForIdle()
        val bitmap = if (compose.onAllNodes(isRoot()).fetchSemanticsNodes().size == 1) {
            compose.onRoot().captureToImage().asAndroidBitmap()
        } else {
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        }
        File(screenshots, "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val TIMEOUT = 20_000L
    }
}
