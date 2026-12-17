package com.reciperepository.app.data

import android.content.Context
import androidx.room.Room
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.LibraryCard
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.GeneratedStep
import com.reciperepository.app.domain.Ingredient
import com.reciperepository.app.domain.IngredientUse
import java.io.File

fun testDatabase(context: Context): AppDatabase =
    Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .addCallback(AppDatabase.CALLBACK)
        .build()

fun testImages(context: Context): ImageStore = ImageStore(context)

fun clearImages(context: Context) {
    File(context.filesDir, "images").deleteRecursively()
}

fun generatedRecipe(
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

fun libraryCard(
    title: String,
    createdAt: String = "2026-10-15T09:05:00+00:00",
    id: String = title,
): LibraryCard = LibraryCard(
    id = id,
    title = title,
    description = "",
    servings = null,
    prepMinutes = null,
    cookMinutes = null,
    thumbnailPath = null,
    folder = "",
    cuisine = "",
    createdAt = createdAt,
    updatedAt = createdAt,
    ingredients = emptyList(),
)

/** Distinct JPEG-shaped bytes for file bookkeeping tests. */
fun fakeJpeg(marker: Int): ByteArray = byteArrayOf(
    0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
    marker.toByte(), marker.toByte(), 0xFF.toByte(), 0xD9.toByte(),
)
