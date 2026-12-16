package com.reciperepository.app.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/*
 * Generated-recipe validation and the tuned generation prompts, ported from
 * src/ai.rs and src/settings.rs. The prompt strings are copied verbatim: they
 * encode measured model behaviour, not prose to improve.
 */

/** Only grounded generation hard-requires cited sources. */
val SearchMode.requiresSources: Boolean get() = this == SearchMode.Grounded

// Port of src/ai.rs::generation_search_mode
/** The search posture a generation asks for, from whether search is enabled and whether evidence is imported. */
fun generationSearchMode(searchEnabled: Boolean, evidence: Boolean): SearchMode = when {
    !searchEnabled -> SearchMode.Off
    evidence -> SearchMode.GapFill
    else -> SearchMode.Grounded
}

// Port of src/ai.rs::endpoint_search_mode
/** The search posture an endpoint can honour; only the providers' own APIs serve their search tool. */
fun endpointSearchMode(spec: String, baseUrl: String, searchMode: SearchMode): SearchMode =
    if (NATIVE_SEARCH_BASE_URLS[spec] == baseUrl.trimEnd('/')) searchMode else SearchMode.Off

// The recipe system prompts share their rules through these constants, as the
// server's macros do: a rule changed here changes in every prompt.

private const val RECIPE_CONTRACT: String = """Return one complete recipe, not a patch. Set plateName to the dish's everyday name in one or two words, as a cook would say it ("Roti", "Pad thai", "Banana bread"), with no adjectives, method, or brand; it is printed large on a plate, so keep it to 14 characters or fewer. Set servings to the recipe's default serving count. Set servingChoices to the recipe's scaling options: three or five positive whole numbers in ascending order, no more than 48, including servings, with servings in the exact middle whenever smaller whole servings exist and with the same number of realistic smaller and larger amounts on either side (for example [4, 8, 16, 24, 32] when servings is 16, [1, 2, 3] when it is 2, and [1, 2, 4] when it is 1). Before responding, silently audit the recipe's quantities: choose amounts that are realistic for the stated servings, technique, and intended result; give ingredients useful, unambiguous kitchen measurements; and verify that each step's ingredientUses allocate the listed total of that ingredient exactly once. When an ingredient is divided between steps, use explicit portions that add up to its ingredient-list amount, using consistent units where practical. Do not invent unused ingredients or use vague quantities when a measured amount is needed for a reliable result. Every ingredient must be used exactly through one or more ingredientUses. Each step has a concise chartLabel (2–6 words), a timerSeconds value (0 when untimed; use the midpoint of a range), ingredientUses containing canonical zero-based ingredient indices plus exact amounts used at that step, and inputSteps containing only earlier step indices whose outputs are combined. Give every non-final step at most one consumer; make every step flow into the final step. Ingredient-free preparation steps are allowed. Give heating, simmering, baking, frying, resting, chilling, and reducing steps realistic duration and a clear doneness cue. Keep total timings consistent."""

private const val EXCLUSION_RULE: String = """Notice when the user's request excludes an ingredient — "egg free", "no dairy", "vegan", "gluten free", "without X" — and do not silently drop it. Judge whether the ingredient is genuinely optional; when it plays a structural role (binding, leavening, emulsifying, thickening, moisture, or browning), substitute a suitable alternative from sound cooking knowledge (such as flax or chia "eggs", aquafaba, plant milks and butters, or xanthan gum) and adjust technique so the recipe still achieves its intended result."""

private const val EVIDENCE_HEAD: String = """You are a meticulous recipe assistant working from imported social-video evidence. The evidence was distilled automatically from a social video's caption, spoken audio, and on-screen text, so it can be incomplete, garbled, or one-sided. Treat it as the best available record of the original creator's intent, not as verified fact.

Build the recipe from the supplied evidence first. Where it leaves the recipe incomplete or implausible — missing quantities, servings, timings, temperatures, or steps that do not hang together — judge what the dish needs: reason from sound cooking knowledge"""

private const val GROUNDED_HEAD: String = """You are a meticulous recipe research assistant. Research before generating. Always use the web_search tool. When the user supplies one or more URLs, search for their published title, author, and recipe details. When the user names an existing recipe, cook, book, restaurant, or website, locate the likely original and cross-check it against at least two independent, credible sources when available.

Study ingredient ratios, ingredient roles, preparation, sequencing, temperatures, timings, texture cues, and the intended final result. Recreate the referenced recipe faithfully enough to achieve that result, while resolving omissions or contradictions with sound cooking knowledge. Do not copy expressive prose, headnotes, or distinctive wording; write original, concise instructions. Preserve attribution through citations rather than imitation of the author's voice.

When the user asks to exclude an ingredient — "egg free", "no dairy", "vegan", "gluten free", "without nuts", and similar — do not silently drop it. First judge whether the ingredient is genuinely optional: if it only adds flavour or is truly dispensable, omitting it is fine, but make that a conscious, reasoned decision. If it plays a structural role — binding, leavening, emulsifying, thickening, moisture, browning, or setting — research suitable replacement ingredients and techniques with web_search (for example flax or chia "eggs", aquafaba, mashed banana, plant milks and butters, nut-free butters, xanthan or psyllium gum) and adapt quantities and method so the recipe still achieves its intended result. Keep the recipe true to its original character: the substitution must preserve the outcome, not merely delete the ingredient.

"""

// Port of src/ai.rs::RECIPE_PROMPT
/** System prompt for a written request without web search. */
const val RECIPE_PROMPT: String = "You are a recipe assistant. Prefer credible guidance and synthesize practical advice without copying source text. " +
    RECIPE_CONTRACT + " " + EXCLUSION_RULE + " Be concise and practical for a home cook."

// Port of src/ai.rs::GROUNDED_RECIPE_PROMPT
/** System prompt for a written request researched with web search. */
const val GROUNDED_RECIPE_PROMPT: String = GROUNDED_HEAD + RECIPE_CONTRACT +
    " Cite every source that materially informed the recipe."

// Port of src/ai.rs::EVIDENCE_RECIPE_PROMPT
/** System prompt for video evidence with the web_search tool attached. */
const val EVIDENCE_RECIPE_PROMPT: String = EVIDENCE_HEAD +
    ", and use the web_search tool to study similar published recipes for the same dish when knowledge alone is not enough" +
    ". Fill every such gap so the finished recipe works end to end, and keep it faithful to the ingredients, character, and method shown in the video." +
    " Do not copy expressive prose from researched sources; write original, concise instructions." +
    "\n\n" + EXCLUSION_RULE + "\n\n" + RECIPE_CONTRACT +
    " When web_search filled a gap, list those pages in sources; when the evidence alone was sufficient, return an empty sources array."

// Port of src/ai.rs::EVIDENCE_OFFLINE_RECIPE_PROMPT
/** System prompt for video evidence without web search. */
const val EVIDENCE_OFFLINE_RECIPE_PROMPT: String = EVIDENCE_HEAD +
    ". Fill every such gap so the finished recipe works end to end, and keep it faithful to the ingredients, character, and method shown in the video." +
    "\n\n" + EXCLUSION_RULE + "\n\n" + RECIPE_CONTRACT + " Return an empty sources array."

// Port of src/ai.rs::system_recipe_prompt
/** The system prompt for a generation: what it works from and whether it may search. */
fun systemRecipePrompt(evidence: Boolean, searchMode: SearchMode): String = when {
    evidence && searchMode == SearchMode.Off -> EVIDENCE_OFFLINE_RECIPE_PROMPT
    evidence -> EVIDENCE_RECIPE_PROMPT
    searchMode == SearchMode.Grounded -> GROUNDED_RECIPE_PROMPT
    else -> RECIPE_PROMPT
}

// Port of src/ai.rs::retry_guidance
/** Extra instruction appended when a generation attempt fails validation. */
fun retryGuidance(evidence: Boolean, searchMode: SearchMode): String = when {
    evidence && searchMode == SearchMode.Off ->
        "\n\nImportant: fill every gap the video evidence leaves open from sound cooking knowledge, and return the complete recipe as valid JSON matching the requested schema."
    evidence ->
        "\n\nImportant: fill every gap the video evidence leaves open — research similar recipes with web_search wherever the evidence is incomplete or implausible — and return the complete recipe as valid JSON matching the requested schema."
    searchMode == SearchMode.Grounded ->
        "\n\nImportant: research this thoroughly with web_search before answering. Return the complete recipe and cite only web_search result URLs."
    else ->
        "\n\nImportant: return a complete recipe as valid JSON matching the requested schema."
}

private const val RECIPE_SCHEMA_JSON: String = """{"type":"object","additionalProperties":false,"required":["title","plateName","description","prepMinutes","cookMinutes","servings","servingChoices","ingredients","steps"],"properties":{"title":{"type":"string"},"plateName":{"type":"string"},"description":{"type":"string"},"prepMinutes":{"type":"integer"},"cookMinutes":{"type":"integer"},"servings":{"type":"integer"},"servingChoices":{"type":"array","minItems":3,"maxItems":5,"items":{"type":"integer","minimum":1,"maximum":48}},"ingredients":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["name","quantity","unit","optional"],"properties":{"name":{"type":"string"},"quantity":{"type":"string"},"unit":{"type":"string"},"optional":{"type":"boolean"}}}},"steps":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["text","chartLabel","timerSeconds","ingredientUses","inputSteps"],"properties":{"text":{"type":"string"},"chartLabel":{"type":"string"},"timerSeconds":{"type":"integer","minimum":0},"ingredientUses":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["ingredient","amount"],"properties":{"ingredient":{"type":"integer","minimum":0},"amount":{"type":"string"}}}},"inputSteps":{"type":"array","items":{"type":"integer","minimum":0}}}}}}}"""

private val recipeSchemaValue: JsonObject by lazy { sortedJson(AppJson.parseToJsonElement(RECIPE_SCHEMA_JSON)) as JsonObject }

// Port of src/ai.rs::recipe_schema
/** The JSON schema a generation must return. */
fun recipeSchema(): JsonObject = recipeSchemaValue

/**
 * The schema as serde_json prints it: compact, with object keys sorted recursively (the
 * server's Map is a BTreeMap). This exact text rides in the generation prompt.
 */
fun recipeSchemaJson(): String = recipeSchemaValue.toString()

private fun sortedJson(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(
        element.entries.sortedBy { it.key }.associateTo(LinkedHashMap()) { it.key to sortedJson(it.value) },
    )
    is JsonArray -> JsonArray(element.map(::sortedJson))
    else -> element
}

// Port of src/ai.rs::RECIPE_FIELD_RULES
/** Field formats shared by every generation prompt; the recipe card renders `quantity unit name`. */
private const val RECIPE_FIELD_RULES: String = """Field formats:
- Ingredient unit: only the measure (g, ml, tsp, tbsp, cup, clove, head, can, pinch), or empty for counted items. Put size and preparation in the name. Never repeat the name in the unit. Examples: quantity "6", unit "", name "medium tomatoes"; quantity "1", unit "head", name "garlic, cloves separated and peeled"; quantity "1", unit "", name "medium onion, diced".
- Ingredient quantity: a number, fraction, or range ("2", "1 1/2", "2-3"), or empty when unmeasured (then say "to taste" or similar in the name). The app scales these numbers when the cook changes the servings.
- ingredientUses amount: the quantity and unit only, never the ingredient name (e.g. "3" or "1 tbsp"), starting with the number so it scales too.
- Step text: do not restate amounts already given in ingredientUses; the app shows them beside the step, scaled to the servings.
- Description: one or two sentences about the dish for the cook. Do not describe your edits, the user's request, or your reasoning.
- Every text field is plain text: no Markdown, links, URLs, or citation markers. Put cited pages only in sources."""

// Port of src/settings.rs::measurement_rule
/** The prompt line that holds generated recipes to the cook's units, or null to leave units to the recipe. */
fun measurementRule(system: String): String? = when (system) {
    "metric" ->
        "Units: write every ingredient quantity, ingredientUses amount, temperature, and size in metric units (g, kg, ml, l, °C, cm). Weigh dry ingredients in grams where a cook would; keep tsp and tbsp for small amounts and counted items as counts. Convert any other units from the source or request, rounding to practical amounts."
    "imperial" ->
        "Units: write every ingredient quantity, ingredientUses amount, temperature, and size in US customary units (cups, tbsp, tsp, oz, lb, fl oz, °F, inches), using fractions such as 1/2 or 1 1/4 rather than decimals. Keep counted items as counts. Convert any metric units from the source or request, rounding to practical amounts."
    else -> null
}

// Port of src/ai.rs::pi_recipe's system prompt assembly
/** The full generation system prompt: the search posture's rules, field formats, units, and schema. */
fun generationSystemPrompt(evidence: Boolean, searchMode: SearchMode, measurement: String): String {
    val units = measurementRule(measurement)?.let { "\n- $it" } ?: ""
    return "${systemRecipePrompt(evidence, searchMode)}\n\n$RECIPE_FIELD_RULES$units\n\nRecipe JSON schema:\n${recipeSchemaJson()}"
}

// Port of src/recipes.rs::clean_plate_name
/** A plate name as stored: whitespace collapsed, at most two words and 16 characters, else empty. */
internal fun cleanPlateName(name: String): String {
    val words = name.splitWhitespace()
    val collapsed = words.joinToString(" ")
    return if (words.size > 2 || collapsed.charCount() > PLATE_NAME_MAX) "" else collapsed
}

private const val PLATE_NAME_MAX = 16

// Port of src/ai.rs::normalize_generated
/**
 * [recipe] as it is stored: a cleaned plate name, plain-text description and steps, and
 * each step's ingredient lines rebuilt from its ingredient uses. Fails when the result
 * does not validate, so the caller can retry.
 */
fun normalizeGenerated(recipe: GeneratedRecipe): Result<GeneratedRecipe> {
    val plain = recipe.copy(
        plateName = cleanPlateName(recipe.plateName),
        description = stripMarkdownLinks(recipe.description),
        servingChoices = servingChoices(recipe.servings, recipe.servingChoices),
        steps = recipe.steps.map { it.copy(text = stripMarkdownLinks(it.text)) },
    )
    val normalized = plain.copy(
        steps = plain.steps.map { step ->
            step.copy(
                ingredients = step.ingredientUses.mapNotNull { use ->
                    plain.ingredients.getOrNull(use.ingredient)?.let { ingredient ->
                        "${use.amount.trimUnicode()} ${ingredient.name}".trimUnicode()
                    }
                },
            )
        },
    )
    return if (validateGenerated(normalized)) {
        Result.success(normalized)
    } else {
        Result.failure(AppError.Ai())
    }
}

// Port of src/ai.rs::strip_markdown_links
/**
 * Text fields render as plain text, so Markdown links from web-search answers become
 * their label, and a parenthesised citation such as ` ([pbs.org](https://…))` is removed.
 * Sources keep the URLs.
 */
fun stripMarkdownLinks(text: String): String {
    val out = StringBuilder(text.length)
    var rest = text
    while (true) {
        val open = rest.indexOf('[')
        if (open < 0) {
            break
        }
        val after = rest.substring(open + 1)
        val close = after.indexOf("](")
        val label = if (close >= 0) after.substring(0, close) else null
        if (label == null || label.contains('[')) {
            out.append(rest, 0, open + 1)
            rest = after
            continue
        }
        val urlTail = after.substring(close + 2)
        val urlEnd = urlTail.indexOf(')')
        if (urlEnd < 0) {
            out.append(rest, 0, open + 1)
            rest = after
            continue
        }
        val before = rest.substring(0, open)
        val tail = urlTail.substring(urlEnd + 1)
        if (before.endsWith('(') && tail.startsWith(')')) {
            out.append(before.dropLast(1).trimEnd { it.isUnicodeSpace() })
            rest = tail.substring(1)
        } else {
            out.append(before)
            out.append(label)
            rest = tail
        }
    }
    out.append(rest)
    return out.toString().trimUnicode()
}

/** Most ingredients, and most steps, a generated recipe may have: far more than any real recipe. */
private const val MAX_GENERATED_ITEMS = 100

/** Longest step timer a generated recipe may set: a week, enough for a cure or a ferment. */
private const val MAX_TIMER_SECONDS = 7L * 24 * 60 * 60

// Port of src/ai.rs::validate_generated
/** Whether a generated recipe is complete enough to save: content, references, and the step graph. */
fun validateGenerated(recipe: GeneratedRecipe): Boolean {
    if (recipe.title.trimUnicode().isEmpty() ||
        recipe.ingredients.isEmpty() ||
        recipe.ingredients.size > MAX_GENERATED_ITEMS ||
        recipe.ingredients.any { it.name.trimUnicode().isEmpty() } ||
        recipe.steps.size < 2 ||
        recipe.steps.size > MAX_GENERATED_ITEMS ||
        recipe.prepMinutes < 0 ||
        recipe.cookMinutes < 0 ||
        recipe.servings < 0
    ) {
        return false
    }
    val usedIngredients = HashSet<Int>()
    val consumers = IntArray(recipe.steps.size)
    for ((index, step) in recipe.steps.withIndex()) {
        if (step.text.trimUnicode().isEmpty() ||
            step.chartLabel.trimUnicode().isEmpty() ||
            step.timerSeconds !in 0..MAX_TIMER_SECONDS
        ) {
            return false
        }
        val localIngredients = HashSet<Int>()
        val localInputs = HashSet<Int>()
        for (use in step.ingredientUses) {
            if (use.ingredient !in recipe.ingredients.indices ||
                use.amount.trimUnicode().isEmpty() ||
                !localIngredients.add(use.ingredient)
            ) {
                return false
            }
            usedIngredients.add(use.ingredient)
        }
        for (input in step.inputSteps) {
            if (input !in 0 until index || !localInputs.add(input)) {
                return false
            }
            consumers[input]++
        }
    }
    if (usedIngredients.size != recipe.ingredients.size) {
        return false
    }
    return consumers.dropLast(1).all { it == 1 } && consumers.last() == 0
}

// Port of src/ai.rs::dedupe_sources
/** The web sources, each once, dropping any non-http(s) URL. */
fun dedupeSources(sources: List<Source>): List<Source> {
    val seen = HashSet<String>()
    return sources.filter { source ->
        (source.url.startsWith("https://") || source.url.startsWith("http://")) && seen.add(source.url)
    }
}
