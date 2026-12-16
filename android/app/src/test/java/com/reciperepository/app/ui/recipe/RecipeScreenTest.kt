package com.reciperepository.app.ui.recipe

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.data.testImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.domain.ChartCell
import com.reciperepository.app.domain.ChartLeaf
import com.reciperepository.app.domain.ChartView
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.GeneratedStep
import com.reciperepository.app.domain.Ingredient
import com.reciperepository.app.domain.IngredientUse
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The recipe journey through the real ViewModel and an in-memory Room database. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class RecipeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var images: ImageStore
    private lateinit var recipes: RecipeRepository
    private lateinit var notes: NoteRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        images = testImages(context)
        recipes = RecipeRepository(db, images)
        notes = NoteRepository(db, images)
    }

    @After
    fun tearDown() {
        db.close()
        clearImages(context)
        Dispatchers.resetMain()
    }

    @Test
    fun card_shows_the_recipe_and_scales_amounts() {
        val (id, viewModel) = openRecipe()
        setContent(viewModel, id)
        compose.waitForReady(viewModel)

        compose.onNodeWithText("Eggs poached in a spiced tomato sauce.").assertIsDisplayed()
        compose.onNodeWithText("tomatoes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("200 g").performScrollTo().assertIsDisplayed()

        compose.onAllNodesWithText("3").filterToOne(hasClickAction())
            .performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("300 g").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(
            "Amounts scaled from 2 servings. Pan size and cooking times may need adjusting.",
        ).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sizzle the olive oil in a wide pan.")
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun flowing_chart_focuses_steps_and_moves_between_them() {
        val (id, viewModel) = openRecipe()
        setContent(viewModel, id)
        compose.waitForReady(viewModel)

        compose.onNodeWithText("Start cooking").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            (viewModel.state.value as? RecipeUiState.Ready)?.chart?.detail != null
        }

        compose.onNodeWithText("Heat the oil").assertExists()
        compose.onNodeWithText("Sizzle the olive oil in a wide pan.").performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Step 1").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("Next →").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            (viewModel.state.value as? RecipeUiState.Ready)?.chart?.detail?.step == 2
        }
        compose.onNodeWithText("Simmer the tomatoes until thick.").performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("10:00 timer").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("← Back").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            (viewModel.state.value as? RecipeUiState.Ready)?.chart?.detail?.step == 1
        }

        compose.onNodeWithText("Exit").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            (viewModel.state.value as? RecipeUiState.Ready)?.chart?.detail == null
        }
        compose.onNodeWithText("Choose any segment above, or start at step 1.")
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun tapping_the_plate_offers_upload_or_camera() {
        val (id, viewModel) = openRecipe()
        setContent(viewModel, id)
        compose.waitForReady(viewModel)

        compose.onNodeWithContentDescription("Add dish photo").performClick()
        compose.onNodeWithText("Upload image").assertIsDisplayed()
        compose.onNodeWithText("Take photo").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Upload image").assertDoesNotExist()
    }

    @Test
    fun photo_prompt_buttons_choose_gallery_or_camera() {
        val (id, viewModel) = openRecipe()
        var picked = 0
        var taken = 0
        val actions = RecipeActions(
            onPickPhoto = { picked += 1 },
            onTakePhoto = { taken += 1 },
        )
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                RecipeContent(recipeId = id, state = state, actions = actions)
            }
        }
        compose.waitForReady(viewModel)

        compose.onNodeWithContentDescription("Add dish photo").performClick()
        compose.onNodeWithText("Upload image").performClick()
        compose.waitForIdle()
        assertEquals(1, picked)

        compose.onNodeWithContentDescription("Add dish photo").performClick()
        compose.onNodeWithText("Take photo").performClick()
        compose.waitForIdle()
        assertEquals(1, taken)
        assertEquals(1, picked)
    }

    @Test
    fun delete_confirms_then_leaves_the_screen() {
        val (id, viewModel) = openRecipe()
        var deleted = false
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                RecipeRoute(
                    viewModel = viewModel,
                    recipeId = id,
                    onBack = {},
                    onDeleted = { deleted = true },
                )
            }
        }
        compose.waitForReady(viewModel)

        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this recipe?").assertIsDisplayed()
        compose.onNodeWithText("Delete permanently").performClick()

        compose.waitUntil(10_000) { deleted }
        assertTrue(
            runBlocking { runCatching { recipes.recipe(id) }.exceptionOrNull() is DataError.NotFound },
        )
    }

    @Test
    fun filing_rejects_unknown_slugs_without_changing_the_pin() {
        val (id, viewModel) = openRecipe()
        setContent(viewModel, id)
        compose.waitForReady(viewModel)

        viewModel.saveFiling("not-a-folder", "italian")
        compose.waitUntil(10_000) {
            (viewModel.state.value as? RecipeUiState.Ready)?.message == "Unknown folder."
        }
        viewModel.dismissMessage()

        viewModel.saveFiling("pasta", "not-a-cuisine")
        compose.waitUntil(10_000) {
            (viewModel.state.value as? RecipeUiState.Ready)?.message == "Unknown cuisine."
        }
        assertEquals("", runBlocking { recipes.recipe(id) }.folder)
        assertEquals("", runBlocking { recipes.recipe(id) }.cuisine)
    }

    // Native graphics give real font metrics. Robolectric's default fake font makes
    // TextLayoutResult.hasVisualOverflow report horizontal overflow for every short line.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chart_grows_at_large_font_scale_without_clipping() {
        val chart = ChartView(
            cells = listOf(
                ChartCell(1, "Heat the olive oil", 0, 1, active = false, dimmed = true),
                ChartCell(
                    2,
                    "Simmer the tomatoes until thick and glossy, then season",
                    1,
                    1,
                    active = true,
                    dimmed = false,
                ),
                ChartCell(3, "Crack in the eggs, cover, and poach gently", 2, 1, active = false, dimmed = true),
            ),
            leaves = listOf(
                ChartLeaf("2 tbsp extra-virgin olive oil, plus more for the pan", 0, active = true, dimmed = false),
                ChartLeaf("200 g ripe tomatoes, roughly chopped", 1, active = true, dimmed = false),
                ChartLeaf("6 eggs, at room temperature", 2, active = false, dimmed = true),
            ),
            unlinked = emptyList(),
            detail = null,
            stepCount = 3,
        )
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    FlowChartSection(
                        chart = chart,
                        onFocusStep = {},
                        onPrevious = {},
                        onNext = {},
                        onExit = {},
                    )
                }
            }
        }

        (chart.leaves.map { it.label } + chart.cells.map { it.label }).forEach { label ->
            compose.onNodeWithText(label, useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextNotTruncated(label)
        }
        compose.onNodeWithContentDescription("Step 2: Simmer the tomatoes until thick and glossy, then season")
            .performScrollTo()
            .assertIsSelected()
        compose.onNodeWithContentDescription("Cooking-flow chart").assertIsDisplayed()
    }

    private fun SemanticsNodeInteraction.assertTextNotTruncated(label: String) {
        val results = mutableListOf<TextLayoutResult>()
        val node = fetchSemanticsNode()
        val action = node.config[SemanticsActions.GetTextLayoutResult].action
        assertNotNull("No text layout result on $this", action)
        assertTrue("Could not read the text layout of $this", checkNotNull(action).invoke(results))
        val layout = results.firstOrNull()
        assertTrue(
            "Text \"$label\" is clipped: node ${node.size}, " +
                "layout ${layout?.size}, lines ${layout?.lineCount}, " +
                "overflowHeight ${layout?.didOverflowHeight}, " +
                "constraints ${layout?.layoutInput?.constraints}, " +
                "paragraph ${layout?.multiParagraph?.width}x${layout?.multiParagraph?.height}",
            layout != null && !layout.hasVisualOverflow,
        )
    }

    private fun openRecipe(): Pair<String, RecipeViewModel> = runBlocking {
        val id = recipes.createRecipe(
            GeneratedRecipe(
                title = "Shakshuka",
                plateName = "Shakshuka",
                description = "Eggs poached in a spiced tomato sauce.",
                prepMinutes = 10,
                cookMinutes = 25,
                servings = 2,
                ingredients = listOf(
                    Ingredient("eggs", "6", "", false),
                    Ingredient("tomatoes", "200", "g", false),
                    Ingredient("olive oil", "2", "tbsp", true),
                ),
                steps = listOf(
                    GeneratedStep(
                        text = "Sizzle the olive oil in a wide pan.",
                        chartLabel = "Heat the oil",
                        timerSeconds = 120,
                        ingredientUses = listOf(IngredientUse(2, "2 tbsp")),
                        ingredients = listOf("2 tbsp olive oil"),
                    ),
                    GeneratedStep(
                        text = "Simmer the tomatoes until thick.",
                        chartLabel = "Simmer sauce",
                        timerSeconds = 600,
                        ingredientUses = listOf(IngredientUse(1, "200 g")),
                        inputSteps = listOf(0),
                        ingredients = listOf("200 g tomatoes"),
                    ),
                    GeneratedStep(
                        text = "Crack in the eggs, cover, and poach.",
                        chartLabel = "Poach eggs",
                        timerSeconds = 300,
                        ingredientUses = listOf(IngredientUse(0, "6")),
                        inputSteps = listOf(1),
                        ingredients = listOf("6 eggs"),
                    ),
                ),
            ),
        )
        id to RecipeViewModel(recipes, notes, images, context.contentResolver, id)
    }

    private fun setContent(viewModel: RecipeViewModel, recipeId: String) {
        compose.setContent {
            RecipeTheme(dynamicColor = false) {
                RecipeRoute(viewModel = viewModel, recipeId = recipeId, onBack = {})
            }
        }
    }

    private fun ComposeContentTestRule.waitForReady(viewModel: RecipeViewModel) {
        waitUntil(10_000) { viewModel.state.value is RecipeUiState.Ready }
        waitForIdle()
        assertEquals(
            "Shakshuka",
            (viewModel.state.value as RecipeUiState.Ready).title,
        )
    }
}
