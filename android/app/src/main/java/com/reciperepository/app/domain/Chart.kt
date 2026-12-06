package com.reciperepository.app.domain

/*
 * The cooking-flow chart: a step grid where each step's row spans the ingredient
 * additions it contributes, and a selected step highlights its ancestors. Port of
 * src/chart.rs. Video moments are not part of the Android app.
 */

/** One ingredient or step block as the chart reads it. */
data class BlockLine(
    val id: String,
    val text: String,
    val quantity: String,
    val unit: String,
    val optional: Boolean,
)

/** One step as shown on the recipe page: its text and the ingredient lines it lists. */
data class ChartStepInput(val text: String, val ingredients: List<String> = emptyList())

/** One step of the flow before it is laid out. */
data class FlowStep(
    val label: String,
    val timerSeconds: Long,
    val additions: List<String>,
    val inputs: List<Int>,
)

data class ChartCell(
    /** 1-based step number. */
    val step: Int,
    val label: String,
    val row: Int,
    val span: Int,
    val active: Boolean,
    val dimmed: Boolean,
)

data class ChartLeaf(val label: String, val row: Int, val active: Boolean, val dimmed: Boolean)

data class ChartDetail(
    /** 1-based step number. */
    val step: Int,
    val text: String,
    val additions: List<String>,
    val timerSeconds: Long,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
)

data class ChartView(
    val cells: List<ChartCell>,
    val leaves: List<ChartLeaf>,
    val unlinked: List<String>,
    val detail: ChartDetail?,
    val stepCount: Int,
)

// Port of src/chart.rs::selected_chart_step
/** The 0-based step a `?step=` request selects, clamped to the flow. */
fun selectedChartStep(requested: Int?, stepCount: Int): Int? {
    if (stepCount == 0) {
        return null
    }
    return requested?.let { (it - 1).coerceIn(0, stepCount - 1) }
}

// Port of src/chart.rs::ingredient_line
private fun ingredientLine(ingredient: BlockLine): String =
    listOf(ingredient.quantity, ingredient.unit, ingredient.text)
        .joinToString(" ") { it.trimUnicode() }
        .trimUnicode()

// Port of src/chart.rs::infer_step_ingredients
/**
 * Ingredients a step names by explicit quantity, unit and keyword, used when a step has
 * no saved ingredient links.
 */
fun inferStepIngredients(step: String, ingredients: List<BlockLine>): List<String> {
    val lower = step.lowercase()
    val words = lower.split(NON_ALPHANUMERIC).filterTo(HashSet()) { it.isNotEmpty() }
    return ingredients.filter { ingredient ->
        if (ingredient.quantity.isEmpty() || ingredient.unit.isEmpty()) {
            return@filter false
        }
        val unit = ingredient.unit.lowercase()
        val keyword = ingredient.text.lowercase().split(NON_ALPHANUMERIC).lastOrNull { it.byteCount() > 2 } ?: ""
        lower.contains(ingredient.quantity.lowercase()) && unit in words && keyword in words
    }.map(::ingredientLine)
}

private val NON_ALPHANUMERIC = Regex("[^\\p{L}\\p{N}]+")

// Port of src/chart.rs::build_chart
/**
 * The chart for [steps], using the AI-derived [chartJson] when it still matches the
 * current steps and passes [validateGenerated], else a linear fallback.
 */
fun buildChart(
    title: String,
    chartJson: String,
    ingredients: List<BlockLine>,
    steps: List<ChartStepInput>,
    requested: Int?,
    scale: Scale,
): ChartView {
    val rich = if (chartJson.trimUnicode().isEmpty()) {
        null
    } else {
        runCatching { AppJson.decodeFromString<ChartRecipe>(chartJson) }.getOrNull()
            ?.takeIf { it.version == 1 && it.steps.size == steps.size }
            ?.takeIf { validateGenerated(chartCandidate(title, ingredients, steps, it)) }
    }
    val usingRich = rich != null
    val flow = if (rich != null) {
        rich.steps.map { step ->
            FlowStep(
                label = step.chart_label,
                timerSeconds = step.timer_seconds,
                additions = step.ingredient_uses.mapNotNull { use ->
                    ingredients.getOrNull(use.ingredient)
                        ?.let { "${scale.line(use.amount)} ${it.text}".trimUnicode() }
                },
                inputs = step.input_steps,
            )
        }
    } else {
        steps.mapIndexed { index, step ->
            FlowStep(
                label = step.text.splitWhitespace().take(5).joinToString(" "),
                timerSeconds = 0,
                additions = step.ingredients,
                inputs = if (index == 0) emptyList() else listOf(index - 1),
            )
        }
    }
    val unlinked = if (usingRich) {
        emptyList()
    } else {
        val used = steps.flatMap { it.ingredients }.map { it.lowercase() }
        ingredients
            .filter { ingredient -> used.none { it.contains(ingredient.text.lowercase()) } }
            .map { scale.line(ingredientLine(it)) }
    }
    val selected = selectedChartStep(requested, flow.size)
    val leaves = mutableListOf<Pair<String, Int>>()
    val ranges = Array(flow.size) { 0 to 0 }
    fun layout(index: Int) {
        val start = leaves.size
        for (input in flow[index].inputs) {
            layout(input)
        }
        for (item in flow[index].additions) {
            leaves.add(item to index)
        }
        if (flow[index].inputs.isEmpty() && flow[index].additions.isEmpty()) {
            leaves.add("Preparation" to index)
        }
        ranges[index] = start to maxOf(leaves.size, start + 1)
    }
    if (flow.isNotEmpty()) {
        layout(flow.lastIndex)
    }
    val activeSteps = HashSet<Int>()
    fun ancestors(index: Int) {
        if (activeSteps.add(index)) {
            for (input in flow[index].inputs) {
                ancestors(input)
            }
        }
    }
    selected?.let(::ancestors)
    val isSelected = selected != null
    val chartLeaves = leaves.mapIndexed { row, (label, source) ->
        ChartLeaf(
            label = label,
            row = row,
            active = source in activeSteps,
            dimmed = isSelected && source !in activeSteps,
        )
    }
    val cells = flow.mapIndexed { step, item ->
        val (row, end) = ranges[step]
        ChartCell(
            step = step + 1,
            label = item.label,
            row = row,
            span = (end - row).coerceAtLeast(1),
            active = selected == step,
            dimmed = isSelected && step !in activeSteps,
        )
    }
    val detail = selected?.let { step ->
        ChartDetail(
            step = step + 1,
            text = steps[step].text,
            additions = flow[step].additions,
            timerSeconds = flow[step].timerSeconds,
            hasPrevious = step > 0,
            hasNext = step + 1 < flow.size,
        )
    }
    return ChartView(cells, chartLeaves, unlinked, detail, flow.size)
}

private fun chartCandidate(
    title: String,
    ingredients: List<BlockLine>,
    steps: List<ChartStepInput>,
    chart: ChartRecipe,
): GeneratedRecipe = GeneratedRecipe(
    title = title,
    plateName = "",
    description = "",
    prepMinutes = 0,
    cookMinutes = 0,
    servings = 0,
    ingredients = ingredients.map {
        Ingredient(name = it.text, quantity = it.quantity, unit = it.unit, optional = it.optional)
    },
    steps = chart.steps.mapIndexed { index, step ->
        GeneratedStep(
            text = steps[index].text,
            chartLabel = step.chart_label,
            timerSeconds = step.timer_seconds,
            ingredientUses = step.ingredient_uses,
            inputSteps = step.input_steps,
        )
    },
)
