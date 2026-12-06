package com.reciperepository.app.ui.components

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import com.reciperepository.app.domain.Scale
import com.reciperepository.app.ui.theme.RecipeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression: on a 320 dp phone the group folded choices into overflow and threw. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w320dp-h640dp")
class ServingsSelectorTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun manyChoicesFitANarrowPhone() {
        compose.setContent { RecipeTheme { ServingsSelector(Scale.of(24, 2).links(), onSelect = {}) } }
        compose.onNodeWithText("SERVES").assertIsDisplayed()
    }
}
