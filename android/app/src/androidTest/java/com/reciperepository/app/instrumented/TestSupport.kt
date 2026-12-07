package com.reciperepository.app.instrumented

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.reciperepository.app.RecipeApp
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.GeneratedStep
import com.reciperepository.app.domain.Ingredient
import com.reciperepository.app.domain.IngredientUse
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

internal val recipeApp: RecipeApp
    get() = ApplicationProvider.getApplicationContext()

internal val appContext: Context
    get() = recipeApp

/** Deletes every row: recipes, settings, endpoints, jobs, and drafts. */
internal suspend fun clearDatabase() {
    // Startup reconciliation touches the same rows; wait it out, then stop any
    // job an earlier test left in WorkManager before clearing.
    recipeApp.container.awaitStartUp()
    withContext(Dispatchers.IO) {
        WorkManager.getInstance(appContext).cancelAllWork().result.get()
        recipeApp.container.db.clearAllTables()
    }
}

/** The fixture recipe shared by the tests; its chart labels are what the flow chart shows. */
internal fun generatedRecipe(
    title: String = "Shakshuka",
    plateName: String = "Shakshuka",
    description: String = "Eggs poached in a spiced tomato sauce.",
): GeneratedRecipe = GeneratedRecipe(
    title = title,
    plateName = plateName,
    description = description,
    prepMinutes = 10,
    cookMinutes = 25,
    servings = 4,
    ingredients = listOf(
        Ingredient("eggs", "6", "", false),
        Ingredient("tomatoes", "800", "g", false),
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
            ingredientUses = listOf(IngredientUse(1, "800 g")),
            inputSteps = listOf(0),
            ingredients = listOf("800 g tomatoes"),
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
)

/** A Chat Completions reply whose content holds the recipe JSON a generation expects. */
internal fun recipeCompletion(recipe: GeneratedRecipe): String = buildJsonObject {
    put("choices", buildJsonArray {
        add(buildJsonObject {
            put("finish_reason", "stop")
            put("message", buildJsonObject {
                put(
                    "content",
                    buildJsonObject {
                        put("recipe", AppJson.encodeToJsonElement(recipe))
                        put("sources", buildJsonArray {})
                    }.toString(),
                )
            })
        })
    })
}.toString()

internal fun MockWebServer.enqueueRecipe(recipe: GeneratedRecipe) {
    enqueue(
        MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "application/json")
            .setBody(recipeCompletion(recipe)),
    )
}

/** Copies a bundled media fixture to a private file the media engines can open. */
internal fun copyAsset(asset: String, target: File): File {
    target.parentFile?.mkdirs()
    // androidTest assets live in the test APK, not the app under test.
    InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
    }
    return target
}
