package com.reciperepository.app.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Shared domain types: the contract between packages. Ported from the server's
 * src/main.rs; JSON names match its serde names so prompts, schemas, stored
 * snapshots and proposals port unchanged. Change only with the orchestrator.
 */

/**
 * The one Json configuration for stored and model JSON: unknown keys ignored (models
 * add fields), defaults written, nulls omitted (a null `plateName` is left out, as
 * serde's `skip_serializing_if` does; a missing nullable field reads as null). An explicit
 * null for a non-null field fails, as it does in serde, so such a reply is retried.
 */
val AppJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/*
 * Index fields (`IngredientUse.ingredient`, `GeneratedStep.inputSteps`, `ProposedIngredient.from`,
 * `ProposedStep.from`) are Rust `usize`s, which can never be negative. Here they are Ints that
 * decode negative values from model output, so every consumer must range-check them
 * (`index !in list.indices`) before indexing.
 */

/** A web page a recipe or chat answer relied on (main.rs `Source`). */
@Serializable
data class Source(val title: String, val url: String)

/** An ingredient as the model generates it (main.rs `Ingredient`). */
@Serializable
data class Ingredient(
    val name: String,
    val quantity: String,
    val unit: String,
    val optional: Boolean = false,
)

/** How much of ingredient `ingredient` (0-based) a step adds (main.rs `IngredientUse`). */
@Serializable
data class IngredientUse(val ingredient: Int, val amount: String)

/** A step as the model generates it (main.rs `GeneratedStep`). */
@Serializable
data class GeneratedStep(
    val text: String,
    val chartLabel: String = "",
    val timerSeconds: Long = 0,
    val ingredientUses: List<IngredientUse> = emptyList(),
    val inputSteps: List<Int> = emptyList(),
    val ingredients: List<String> = emptyList(),
)

/** A whole recipe as the model generates it (main.rs `GeneratedRecipe`). */
@Serializable
data class GeneratedRecipe(
    val title: String,
    val plateName: String = "",
    val description: String,
    val prepMinutes: Long,
    val cookMinutes: Long,
    val servings: Long,
    val ingredients: List<Ingredient>,
    val steps: List<GeneratedStep>,
    /** Scaling choices around the default servings; older drafts have none. */
    val servingChoices: List<Long> = emptyList(),
)

/** The AI-derived flow data stored in `recipes.chart_json` (main.rs `ChartRecipe`). */
@Serializable
data class ChartRecipe(val version: Int = 1, val steps: List<ChartStep>) {
    companion object {
        fun fromGenerated(g: GeneratedRecipe) = ChartRecipe(
            version = 1,
            steps = g.steps.map {
                ChartStep(
                    chart_label = it.chartLabel,
                    timer_seconds = it.timerSeconds,
                    ingredient_uses = it.ingredientUses,
                    input_steps = it.inputSteps,
                )
            },
        )
    }
}

/** Field names are snake_case in stored chart JSON, as on the server. */
@Suppress("PropertyName")
@Serializable
data class ChartStep(
    val chart_label: String,
    val timer_seconds: Long,
    val ingredient_uses: List<IngredientUse>,
    val input_steps: List<Int>,
)

/** Editable recipe content captured in version history (main.rs `RecipeSnapshot`). */
@Serializable
data class RecipeSnapshot(
    val schemaVersion: Int = 1,
    val title: String,
    /** "" for none; null in versions stored without the field. */
    val plateName: String? = null,
    val description: String,
    val servings: Long?,
    val prepMinutes: Long?,
    val cookMinutes: Long?,
    val ingredients: List<SnapshotIngredient>,
    val steps: List<SnapshotStep>,
)

@Serializable
data class SnapshotIngredient(
    val name: String,
    val quantity: String,
    val unit: String,
    val optional: Boolean,
)

@Serializable
data class SnapshotStep(val text: String, val ingredients: List<String>)

/**
 * The recipe as the chat's edit tools left it (main.rs `RecipeProposal`): each
 * ingredient and step names the snapshot item it came from (`from`), or null when new.
 */
@Serializable
data class RecipeProposal(
    val title: String,
    val description: String = "",
    val servings: Long?,
    val prepMinutes: Long?,
    val cookMinutes: Long?,
    val ingredients: List<ProposedIngredient>,
    val steps: List<ProposedStep>,
) {
    /** The proposed recipe as a snapshot; the chat never names the plate. */
    fun snapshot() = RecipeSnapshot(
        schemaVersion = 1,
        title = title,
        plateName = "",
        description = description,
        servings = servings,
        prepMinutes = prepMinutes,
        cookMinutes = cookMinutes,
        ingredients = ingredients.map { SnapshotIngredient(it.name, it.quantity, it.unit, it.optional) },
        steps = steps.map { SnapshotStep(it.text, it.ingredients) },
    )

    /** Whether the proposal changes anything of [before] the cook would see. */
    fun changes(before: RecipeSnapshot): Boolean = snapshot() != before.copy(plateName = "")
}

@Serializable
data class ProposedIngredient(
    val from: Int? = null,
    val name: String,
    val quantity: String = "",
    val unit: String = "",
    val optional: Boolean = false,
)

@Serializable
data class ProposedStep(
    val from: Int? = null,
    val text: String,
    val ingredients: List<String> = emptyList(),
)

/** A stored chat proposal: the recipe the chat saw and what it proposes (main.rs `ChatProposal`). */
@Serializable
data class ChatProposal(val before: RecipeSnapshot, val after: RecipeProposal)

/** Block sections, as stored in `recipe_blocks.section`. */
enum class Section(val db: String) { Ingredient("ingredient"), Step("step") }
