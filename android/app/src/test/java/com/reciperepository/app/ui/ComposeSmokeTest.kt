package com.reciperepository.app.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.reciperepository.app.ui.theme.RecipeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Proves Compose UI tests run under Robolectric with the app theme; screen tests build on this. */
@RunWith(RobolectricTestRunner::class)
class ComposeSmokeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun themedContentRenders() {
        compose.setContent { RecipeTheme { Text("Recipes") } }
        compose.onNodeWithText("Recipes").assertIsDisplayed()
    }
}
