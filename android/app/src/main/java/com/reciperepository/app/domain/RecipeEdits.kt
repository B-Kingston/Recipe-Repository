package com.reciperepository.app.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * The recipe chat's edit tools. They change a working copy of the recipe, never
 * the saved recipe: the copy goes back as a proposal the cook accepts or denies.
 * Every item remembers where it came from (`from`, its index in the recipe the
 * chat started from, or null when added), so the repository can keep the stored
 * rows the proposal leaves in place. Port of pi/recipe-edits.ts.
 */

/** One model-callable tool: its name, its description, and its JSON-schema parameters. */
data class ToolDefinition(val name: String, val description: String, val parameters: JsonObject)

/** Characters of a step's text the edit results repeat back. */
private const val STEP_PREVIEW_CHARS = 90

private fun position(description: String): JsonObject = buildJsonObject {
    put("type", "integer")
    put("minimum", 1)
    put("description", description)
}

private val ingredientLines: JsonObject = buildJsonObject {
    put("type", "array")
    put("items", buildJsonObject { put("type", "string") })
    put("description", "The ingredient lines this step lists, each as quantity, unit, and name, e.g. \"200 g butter\".")
}

private fun parameters(required: List<String> = emptyList(), properties: JsonObject): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", properties)
    put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
}

// Port of pi/recipe-edits.ts::EDIT_TOOLS
/** The edit tools, offered when the chat has a recipe. show_recipe only reads. */
val EDIT_TOOLS: List<ToolDefinition> = listOf(
    ToolDefinition(
        name = "show_recipe",
        description = "Show the recipe as your edits so far have left it: details, numbered ingredients, and numbered steps. Read-only; use it to check numbers or your edits. Never call a change tool just to look.",
        parameters = parameters(properties = buildJsonObject {}),
    ),
    ToolDefinition(
        name = "change_details",
        description = "Only when the cook asked for a change: change the recipe's title, description, servings, or prep and cook times. Leave out what stays the same.",
        parameters = parameters(
            properties = buildJsonObject {
                put("title", buildJsonObject { put("type", "string"); put("minLength", 1) })
                put("description", buildJsonObject { put("type", "string") })
                put("servings", buildJsonObject { put("type", "integer"); put("minimum", 1) })
                put("prepMinutes", buildJsonObject { put("type", "integer"); put("minimum", 0) })
                put("cookMinutes", buildJsonObject { put("type", "integer"); put("minimum", 0) })
            },
        ),
    ),
    ToolDefinition(
        name = "add_ingredient",
        description = "Only when the cook asked for a change: add an ingredient to the ingredient list.",
        parameters = parameters(
            properties = buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                    put("minLength", 1)
                    put("description", "The ingredient, e.g. \"unsalted butter, softened\".")
                })
                put("quantity", buildJsonObject {
                    put("type", "string")
                    put("description", "e.g. \"200\" or \"1/2\"; empty for \"to taste\".")
                })
                put("unit", buildJsonObject {
                    put("type", "string")
                    put("description", "e.g. \"g\", \"tbsp\"; empty when the quantity is a count.")
                })
                put("optional", buildJsonObject { put("type", "boolean") })
                put("position", position("Where it goes in the list, counting from 1; the end when left out."))
            },
            required = listOf("name"),
        ),
    ),
    ToolDefinition(
        name = "change_ingredient",
        description = "Only when the cook asked for a change: change one ingredient's name, quantity, unit, or whether it is optional. Leave out what stays the same. Update the steps that list it too.",
        parameters = parameters(
            properties = buildJsonObject {
                put("ingredient", position("The ingredient's number in the current list."))
                put("name", buildJsonObject { put("type", "string"); put("minLength", 1) })
                put("quantity", buildJsonObject { put("type", "string") })
                put("unit", buildJsonObject { put("type", "string") })
                put("optional", buildJsonObject { put("type", "boolean") })
            },
            required = listOf("ingredient"),
        ),
    ),
    ToolDefinition(
        name = "remove_ingredient",
        description = "Only when the cook asked for a change: remove one ingredient from the list. Update the steps that list it too.",
        parameters = parameters(
            properties = buildJsonObject { put("ingredient", position("The ingredient's number in the current list.")) },
            required = listOf("ingredient"),
        ),
    ),
    ToolDefinition(
        name = "move_ingredient",
        description = "Only when the cook asked for a change: move one ingredient to another place in the list.",
        parameters = parameters(
            properties = buildJsonObject {
                put("ingredient", position("The ingredient's number in the current list."))
                put("to", position("Its new number."))
            },
            required = listOf("ingredient", "to"),
        ),
    ),
    ToolDefinition(
        name = "add_step",
        description = "Only when the cook asked for a change: add a step to the method.",
        parameters = parameters(
            properties = buildJsonObject {
                put("text", buildJsonObject { put("type", "string"); put("minLength", 1) })
                put("ingredients", ingredientLines)
                put("position", position("Its step number; the end when left out."))
            },
            required = listOf("text"),
        ),
    ),
    ToolDefinition(
        name = "change_step",
        description = "Only when the cook asked for a change: rewrite one step, or replace the ingredient lines it lists. Leave out what stays the same.",
        parameters = parameters(
            properties = buildJsonObject {
                put("step", position("The step's number in the current method."))
                put("text", buildJsonObject { put("type", "string"); put("minLength", 1) })
                put("ingredients", ingredientLines)
            },
            required = listOf("step"),
        ),
    ),
    ToolDefinition(
        name = "remove_step",
        description = "Only when the cook asked for a change: remove one step from the method.",
        parameters = parameters(
            properties = buildJsonObject { put("step", position("The step's number in the current method.")) },
            required = listOf("step"),
        ),
    ),
    ToolDefinition(
        name = "move_step",
        description = "Only when the cook asked for a change: move one step to another place in the method.",
        parameters = parameters(
            properties = buildJsonObject {
                put("step", position("The step's number in the current method."))
                put("to", position("Its new number."))
            },
            required = listOf("step", "to"),
        ),
    ),
)

// Port of pi/recipe-edits.ts::isEditTool
/** Whether a tool call is one of the edit tools. */
fun isEditTool(name: String): Boolean = EDIT_TOOLS.any { it.name == name }

private class DraftIngredient(
    var from: Int?,
    var name: String,
    var quantity: String,
    var unit: String,
    var optional: Boolean,
)

private class DraftStep(var from: Int?, var text: String, var ingredients: List<String>)

private class Draft(
    var title: String,
    var description: String,
    var servings: Long?,
    var prepMinutes: Long?,
    var cookMinutes: Long?,
    val ingredients: MutableList<DraftIngredient>,
    val steps: MutableList<DraftStep>,
)

// Port of pi/recipe-edits.ts::recipeDraft
/** The working copy of a saved recipe, or null when it has no title. */
fun recipeDraft(snapshot: RecipeSnapshot): RecipeProposal? {
    val title = snapshot.title.trimUnicode()
    if (title.isEmpty()) {
        return null
    }
    return RecipeProposal(
        title = title,
        description = snapshot.description,
        servings = snapshot.servings?.takeIf { it >= 0 },
        prepMinutes = snapshot.prepMinutes?.takeIf { it >= 0 },
        cookMinutes = snapshot.cookMinutes?.takeIf { it >= 0 },
        ingredients = snapshot.ingredients.mapIndexed { index, item ->
            ProposedIngredient(
                from = index,
                name = item.name,
                quantity = item.quantity,
                unit = item.unit,
                optional = item.optional,
            )
        },
        steps = snapshot.steps.mapIndexed { index, step ->
            ProposedStep(
                from = index,
                text = step.text,
                // Trimmed as the edit tools trim them, so sending a step's lines back unchanged is no change.
                ingredients = step.ingredients.map { it.trimUnicode() }.filter { it.isNotEmpty() },
            )
        },
    )
}

// Port of pi/recipe-edits.ts::draftChanged
/** Whether the edits changed anything the cook would see. */
fun draftChanged(original: RecipeProposal, draft: RecipeProposal): Boolean {
    fun visible(proposal: RecipeProposal): RecipeProposal = proposal.copy(
        ingredients = proposal.ingredients.map { it.copy(from = null) },
        steps = proposal.steps.map { it.copy(from = null) },
    )
    return visible(original) != visible(draft)
}

// Port of pi/recipe-edits.ts::ingredientLine
/** An ingredient as one line: quantity, unit, and name, with "(optional)" when it is. */
private fun ingredientLine(name: String, quantity: String, unit: String, optional: Boolean): String {
    val line = listOf(quantity, unit, name)
        .map { it.trimUnicode() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
    return if (optional) "$line (optional)" else line
}

private fun stepPreview(text: String, ingredients: List<String>): String {
    val body = if (text.length > STEP_PREVIEW_CHARS) text.take(STEP_PREVIEW_CHARS).trimEnd { it.isUnicodeSpace() } + "…" else text
    return if (ingredients.isEmpty()) body else "$body [uses: ${ingredients.joinToString("; ")}]"
}

private fun detailsLine(draft: Draft): String {
    fun minutes(value: Long?): String = value?.let { "$it min" } ?: "not set"
    return listOf(
        "Title: ${draft.title}",
        "Description: ${draft.description.trimUnicode().ifEmpty { "none" }}",
        "Servings: ${draft.servings ?: "not set"} · Prep: ${minutes(draft.prepMinutes)} · Cook: ${minutes(draft.cookMinutes)}",
    ).joinToString("\n")
}

private fun ingredientList(draft: Draft): String {
    if (draft.ingredients.isEmpty()) {
        return "Ingredients now: none."
    }
    return "Ingredients now:\n" + draft.ingredients.mapIndexed { index, ingredient ->
        "${index + 1}. ${ingredientLine(ingredient.name, ingredient.quantity, ingredient.unit, ingredient.optional)}"
    }.joinToString("\n")
}

private fun stepList(draft: Draft): String {
    if (draft.steps.isEmpty()) {
        return "Method now: no steps."
    }
    return "Method now:\n" + draft.steps.mapIndexed { index, step ->
        "${index + 1}. ${stepPreview(step.text, step.ingredients)}"
    }.joinToString("\n")
}

private fun RecipeProposal.toDraft(): Draft = Draft(
    title = title,
    description = description,
    servings = servings,
    prepMinutes = prepMinutes,
    cookMinutes = cookMinutes,
    ingredients = ingredients.mapTo(mutableListOf()) {
        DraftIngredient(it.from, it.name, it.quantity, it.unit, it.optional)
    },
    steps = steps.mapTo(mutableListOf()) { DraftStep(it.from, it.text, it.ingredients) },
)

private fun Draft.toProposal(): RecipeProposal = RecipeProposal(
    title = title,
    description = description,
    servings = servings,
    prepMinutes = prepMinutes,
    cookMinutes = cookMinutes,
    ingredients = ingredients.map { ProposedIngredient(it.from, it.name, it.quantity, it.unit, it.optional) },
    steps = steps.map { ProposedStep(it.from, it.text, it.ingredients) },
)

/** One edit tool's outcome: the working copy after it, its text for the model, and whether it was refused. */
data class EditResult(val proposal: RecipeProposal, val output: String, val isError: Boolean)

// Port of pi/recipe-edits.ts::runEditTool
/**
 * Runs one edit tool against the working copy. A bad number or empty text is an error
 * result naming what to fix; the copy is left as it was.
 */
fun runEditTool(draft: RecipeProposal, name: String, arguments: JsonObject): EditResult {
    val work = draft.toDraft()
    fun result(output: String, isError: Boolean = false): EditResult =
        EditResult(if (isError) draft else work.toProposal(), output, isError)

    fun noIngredient(): EditResult =
        result("There is no ingredient ${display(arguments["ingredient"])}. ${ingredientList(work)}", true)

    fun noStep(): EditResult =
        result("There is no step ${display(arguments["step"])}. ${stepList(work)}", true)

    when (name) {
        "show_recipe" -> return result("${detailsLine(work)}\n\n${ingredientList(work)}\n\n${stepList(work)}")
        "change_details" -> {
            val title = optionalText(arguments["title"])
            if (title == "") {
                return result("The title cannot be empty.", true)
            }
            val changes = mutableListOf<String>()
            if (title != null) {
                work.title = title
                changes.add("title")
            }
            val description = optionalText(arguments["description"])
            if (description != null) {
                work.description = description
                changes.add("description")
            }
            val servings = count(arguments["servings"])
            if (servings != null && servings != 0) {
                work.servings = servings.toLong()
                changes.add("servings")
            }
            val prep = count(arguments["prepMinutes"])
            if (prep != null) {
                work.prepMinutes = prep.toLong()
                changes.add("prepMinutes")
            }
            val cook = count(arguments["cookMinutes"])
            if (cook != null) {
                work.cookMinutes = cook.toLong()
                changes.add("cookMinutes")
            }
            return if (changes.isEmpty()) {
                result("Nothing changed: give the details to change. To look at the recipe, call show_recipe.\n${detailsLine(work)}", true)
            } else {
                result("Changed ${changes.joinToString(", ")}.")
            }
        }
        "add_ingredient" -> {
            val ingredientName = text(arguments["name"]).trimUnicode()
            if (ingredientName.isEmpty()) {
                return result("The ingredient needs a name.", true)
            }
            val at = insertAt(arguments["position"], work.ingredients.size)
            work.ingredients.add(
                at,
                DraftIngredient(
                    from = null,
                    name = ingredientName,
                    quantity = text(arguments["quantity"]).trimUnicode(),
                    unit = text(arguments["unit"]).trimUnicode(),
                    optional = boolean(arguments["optional"]) == true,
                ),
            )
            return result("Added as ingredient ${at + 1}. ${ingredientList(work)}")
        }
        "change_ingredient" -> {
            val at = index(arguments["ingredient"], work.ingredients.size) ?: return noIngredient()
            val name = optionalText(arguments["name"])
            if (name == "") {
                return result("The ingredient name cannot be empty.", true)
            }
            val quantity = optionalText(arguments["quantity"])
            val unit = optionalText(arguments["unit"])
            val optional = boolean(arguments["optional"])
            if (name == null && quantity == null && unit == null && optional == null) {
                return result("Nothing to change: give the name, quantity, unit, or whether it is optional.", true)
            }
            val ingredient = work.ingredients[at]
            if (name != null) ingredient.name = name
            if (quantity != null) ingredient.quantity = quantity
            if (unit != null) ingredient.unit = unit
            if (optional != null) ingredient.optional = optional
            return result("Ingredient ${at + 1} is now: ${ingredientLine(ingredient.name, ingredient.quantity, ingredient.unit, ingredient.optional)}.")
        }
        "remove_ingredient" -> {
            val at = index(arguments["ingredient"], work.ingredients.size) ?: return noIngredient()
            val removed = work.ingredients.removeAt(at)
            return result("Removed ${ingredientLine(removed.name, removed.quantity, removed.unit, removed.optional)}. ${ingredientList(work)}")
        }
        "move_ingredient" -> {
            val at = index(arguments["ingredient"], work.ingredients.size) ?: return noIngredient()
            val to = index(arguments["to"], work.ingredients.size)
                ?: return result(
                    "There is no place ${display(arguments["to"])}: the list has ${work.ingredients.size}.",
                    true,
                )
            moveItem(work.ingredients, at, to)
            return result("Moved. ${ingredientList(work)}")
        }
        "add_step" -> {
            val body = text(arguments["text"]).trimUnicode()
            if (body.isEmpty()) {
                return result("The step needs text.", true)
            }
            val at = insertAt(arguments["position"], work.steps.size)
            work.steps.add(at, DraftStep(null, body, lines(arguments["ingredients"]) ?: emptyList()))
            return result("Added as step ${at + 1}. ${stepList(work)}")
        }
        "change_step" -> {
            val at = index(arguments["step"], work.steps.size) ?: return noStep()
            val body = optionalText(arguments["text"])
            if (body == "") {
                return result("The step text cannot be empty.", true)
            }
            val uses = lines(arguments["ingredients"])
            if (body == null && uses == null) {
                return result("Nothing to change: give the text or the ingredient lines.", true)
            }
            if (body != null) {
                work.steps[at].text = body
            }
            if (uses != null) {
                work.steps[at].ingredients = uses
            }
            return result("Step ${at + 1} is now: ${stepPreview(work.steps[at].text, work.steps[at].ingredients)}")
        }
        "remove_step" -> {
            val at = index(arguments["step"], work.steps.size) ?: return noStep()
            work.steps.removeAt(at)
            return result("Removed step ${at + 1}. ${stepList(work)}")
        }
        "move_step" -> {
            val at = index(arguments["step"], work.steps.size) ?: return noStep()
            val to = index(arguments["to"], work.steps.size)
                ?: return result(
                    "There is no step ${display(arguments["to"])}: the method has ${work.steps.size}.",
                    true,
                )
            moveItem(work.steps, at, to)
            return result("Moved. ${stepList(work)}")
        }
        else -> return result("Unknown tool $name.", true)
    }
}

private fun <T> moveItem(items: MutableList<T>, from: Int, to: Int) {
    val item = items.removeAt(from)
    items.add(to, item)
}

private fun text(value: JsonElement?): String =
    (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""

private fun optionalText(value: JsonElement?): String? =
    (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trimUnicode()

/** A whole number the model sent, as a number or as a numeric string ("2"), which some servers send. */
private fun whole(value: JsonElement?): Int? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull) {
        return null
    }
    if (primitive.isString) {
        return if (NUMERIC_STRING.matches(primitive.content)) primitive.content.trimUnicode().toIntOrNull() else null
    }
    val number = primitive.content.toDoubleOrNull() ?: return null
    if (!number.isFinite() || number != kotlin.math.floor(number) || number !in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
        return null
    }
    return number.toInt()
}

private val NUMERIC_STRING = Regex("^\\s*\\d+\\s*$")

private fun count(value: JsonElement?): Int? = whole(value)?.takeIf { it >= 0 }

/** A 0-based index from a 1-based number the model gave, or null. */
private fun index(value: JsonElement?, length: Int): Int? = whole(value)?.takeIf { it in 1..length }?.minus(1)

/** A 0-based insert position from an optional 1-based number: the end when absent, clamped otherwise. */
private fun insertAt(value: JsonElement?, length: Int): Int =
    whole(value)?.let { (it - 1).coerceIn(0, length) } ?: length

private fun lines(value: JsonElement?): List<String>? {
    if (value !is JsonArray) {
        return null
    }
    return value.map { text(it).trimUnicode() }.filter { it.isNotEmpty() }
}

/** A JSON boolean the model sent; a string "true" is not one. */
private fun boolean(value: JsonElement?): Boolean? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull || primitive.isString) {
        return null
    }
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> null
    }
}

/** A value as the tool result names it, as JavaScript's `String(value)` would. */
private fun display(value: JsonElement?): String = when (value) {
    null -> "undefined"
    JsonNull -> "null"
    is JsonPrimitive -> value.content
    else -> value.toString()
}
