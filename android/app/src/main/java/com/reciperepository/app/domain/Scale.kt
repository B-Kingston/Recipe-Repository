package com.reciperepository.app.domain

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round
import kotlin.math.truncate

/*
 * Servings scaling: reads the amount at the start of an ingredient quantity or
 * a step's ingredient line, multiplies it, and writes it back rounded the way
 * a cook measures: metric weights and volumes to round figures, everything
 * else to kitchen fractions. Port of src/scale.rs.
 */

/** Up to this many serving choices are kept on each side of the default. */
private const val SERVING_CHOICES_PER_SIDE: Int = 2

/** The largest servings count the page accepts. */
const val MAX_SERVINGS: Long = 48

/** How a recipe's amounts are shown at a chosen servings count. */
data class Scale(
    val original: Long? = null,
    val serves: Long? = null,
    val factor: Double = 1.0,
    private val options: List<Long> = emptyList(),
) {
    fun isScaled(): Boolean = original != serves

    /** The servings links: the recipe's centered choices, plus the requested count when it is outside them. */
    fun choices(): List<Long> {
        val choices = options.toMutableList()
        for (extra in listOfNotNull(original, serves)) {
            if (extra !in choices) {
                choices.add(extra)
            }
        }
        return choices.sorted()
    }

    /** The servings links as a picker draws them. */
    fun links(): List<ServesLink> = choices().map { serves ->
        ServesLink(serves, active = this.serves == serves, asWritten = original == serves)
    }

    /** An ingredient quantity, scaled. `unit` is the ingredient's own unit field (it decides the rounding). */
    fun quantity(quantity: String, unit: String): String = scaleText(quantity, unit, factor)

    /** A free-text line that starts with its amount, such as "200 g flour". */
    fun line(line: String): String = scaleText(line, "", factor)

    companion object {
        /** Unscaled, for pages without a servings choice. */
        fun none(): Scale = Scale()

        // Port of src/scale.rs::Scale::for_recipe
        /** The scale for a recipe written for [original] servings when the page asks for [requested]. */
        fun of(original: Long?, requested: Long?, proposed: List<Long> = emptyList()): Scale {
            val written = original?.takeIf { it > 0 } ?: return none()
            val serves = requested?.takeIf { it in 1L..MAX_SERVINGS } ?: written
            return Scale(written, serves, serves.toDouble() / written.toDouble(), servingChoices(written, proposed))
        }
    }
}

// Port of src/scale.rs::parse_choices and encode_choices
/** A recipe's serving choices from its stored JSON column. */
fun parseServingChoices(json: String): List<Long> {
    if (json.trimUnicode().isEmpty()) return emptyList()
    return runCatching { AppJson.decodeFromString<List<Long>>(json) }.getOrDefault(emptyList())
}

/** A recipe's serving choices as the stored JSON column writes them. */
fun encodeServingChoices(choices: List<Long>): String = AppJson.encodeToString(choices)

// Port of src/scale.rs::serving_choices
/**
 * The picker's choices for a recipe written for [original] servings: the model's proposed
 * amounts on either side of the default, kept balanced so [original] is the exact middle
 * option. Missing or unusable proposals fall back to realistic scaled amounts around it.
 */
fun servingChoices(original: Long?, proposed: List<Long> = emptyList()): List<Long> {
    val written = original?.takeIf { it > 0 } ?: return emptyList()
    var below = nearestBelow(proposed, written)
    var above = nearestAbove(proposed, written)
    if (written > 1 && (below.isEmpty() || above.isEmpty())) {
        below = fallbackBelow(written)
        above = fallbackAbove(written)
    }
    if (below.isEmpty() && above.isEmpty()) {
        below = fallbackBelow(written)
        above = fallbackAbove(written)
    }
    if (below.isEmpty()) {
        return listOf(written) + above.take(SERVING_CHOICES_PER_SIDE)
    }
    if (above.isEmpty()) {
        return below.takeLast(SERVING_CHOICES_PER_SIDE) + written
    }
    val count = minOf(below.size, above.size, SERVING_CHOICES_PER_SIDE)
    return below.takeLast(count) + written + above.take(count)
}

private fun nearestBelow(proposed: List<Long>, original: Long): List<Long> =
    proposed
        .filter { it in 1..MAX_SERVINGS && it < original }
        .distinct()
        .sorted()
        .takeLast(SERVING_CHOICES_PER_SIDE)

private fun nearestAbove(proposed: List<Long>, original: Long): List<Long> =
    proposed
        .filter { it > original && it <= MAX_SERVINGS }
        .distinct()
        .sorted()
        .take(SERVING_CHOICES_PER_SIDE)

private fun fallbackBelow(original: Long): List<Long> =
    listOf((original + 2) / 4, (original + 1) / 2)
        .filter { it >= 1 && it < original && it <= MAX_SERVINGS }
        .distinct()
        .sorted()

private fun fallbackAbove(original: Long): List<Long> {
    val values = if (original == 1L) listOf(2L, 4L) else listOf((original * 3 + 1) / 2, original * 2)
    return values
        .filter { it > original && it <= MAX_SERVINGS }
        .distinct()
        .sorted()
}

/** One servings link: its count, whether it is the one shown, and whether it is the recipe as written. */
data class ServesLink(val serves: Long, val active: Boolean, val asWritten: Boolean)

private data class Amount(
    val values: List<Double>,
    /** The text between the two ends of a range, kept as written. */
    val separator: String,
    /** The characters of the text the amount took. */
    val end: Int,
)

// Port of src/scale.rs::scale_text
/**
 * Scales the amount at the start of [text] by [factor], keeping the rest as written.
 * Returns [text] unchanged when it has no leading amount, when the number goes on past
 * what could be read, or when the factor is 1.
 */
fun scaleText(text: String, unit: String, factor: Double): String {
    if (abs(factor - 1.0) < 1e-9 || !factor.isFinite() || factor <= 0.0) {
        return text
    }
    val leading = text.indexOfFirst { !it.isUnicodeSpace() }.let { if (it < 0) text.length else it }
    val body = text.substring(leading)
    val amount = parseAmount(body) ?: return text
    val rest = body.substring(amount.end)
    if (continuesNumber(rest)) {
        return text
    }
    // The unit is the ingredient's own field, else the word after the amount.
    val unitWord: String
    val unitEnd: Int
    if (unit.trimUnicode().isEmpty()) {
        val start = rest.indexOfFirst { !isUnitBreak(it) }.let { if (it < 0) rest.length else it }
        val length = rest.substring(start).indexOfFirst(::isUnitBreak)
        unitEnd = if (length < 0) rest.length else start + length
        unitWord = rest.substring(start, unitEnd)
    } else {
        unitWord = unit.trimUnicode()
        unitEnd = 0
    }
    val metric = isMetric(unitWord)
    val values = amount.values.map { formatAmount(it * factor, metric) }
    val scaled = when (values.size) {
        1 -> values[0]
        2 -> values[0] + amount.separator + values[1]
        else -> return text
    }
    // A second measure after a slash ("400g/14oz") is the same amount in other units, so it scales too.
    val tail = rest.substring(unitEnd).trimStart { it.isUnicodeSpace() }
    val alternate = if (tail.startsWith('/')) tail.substring(1) else null
    val restText = if (alternate != null && parseAmount(alternate.trimStart { it.isUnicodeSpace() }) != null) {
        rest.substring(0, rest.length - alternate.length) + scaleText(alternate, "", factor)
    } else {
        rest
    }
    return text.substring(0, leading) + scaled + restText
}

/** What ends a unit written after an amount: the "g" of "200 g, sifted", "200g (7oz)", or "400g/14oz". */
private fun isUnitBreak(c: Char): Boolean = c.isUnicodeSpace() || c == '(' || c == ',' || c == '/'

/**
 * Whether the text after a read amount still belongs to its number: a decimal comma, a
 * slash or fraction glyph the reader did not take, or a fraction after a decimal.
 */
private fun continuesNumber(rest: String): Boolean {
    val first = rest.firstOrNull() ?: return false
    return when {
        first == ',' || first == '.' -> rest.getOrNull(1)?.isAsciiDigit() == true
        first.isAsciiDigit() || isSlash(first) || isFractionGlyph(first) -> true
        first.isUnicodeSpace() -> {
            val after = rest.trimStart { it.isUnicodeSpace() }
            after.firstOrNull()?.let(::isFractionGlyph) == true ||
                integer(after)?.let { (_, used) -> stripSlash(after.substring(used)) != null } == true
        }
        else -> false
    }
}

private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

/**
 * A leading number, fraction, mixed number, or range of two of those. A dash or "to"
 * before a smaller number ("3-2") reads as no amount at all.
 */
private fun parseAmount(text: String): Amount? {
    val (first, firstEnd) = parseNumber(text) ?: return null
    var end = firstEnd
    var separator = ""
    val after = text.substring(end)
    val trimmed = after.trimStart { it.isUnicodeSpace() }
    val gap = after.length - trimmed.length
    for (dash in listOf("-", "\u2013", "\u2014", "to ")) {
        if (trimmed.startsWith(dash)) {
            val tail = trimmed.substring(dash.length)
            val tailTrimmed = tail.trimStart { it.isUnicodeSpace() }
            val second = parseNumber(tailTrimmed)
            if (second != null) {
                if (second.first < first) {
                    return null
                }
                val consumed = gap + dash.length + (tail.length - tailTrimmed.length)
                separator = after.substring(0, consumed)
                end += consumed + second.second
                return Amount(listOf(first, second.first), separator, end)
            }
            break
        }
    }
    return Amount(listOf(first), separator, end)
}

/**
 * One number at the start of the text: "2", "1.5", "1/2", "1 1/2", "1-1/2", "½", "1½".
 * Returns the value and the characters it took.
 */
private fun parseNumber(text: String): Pair<Double, Int>? {
    glyph(text)?.let { return it }
    val digits = text.indexOfFirst { !(it.isAsciiDigit() || it == '.') }.let { if (it < 0) text.length else it }
    if (digits == 0) {
        return null
    }
    val wholeText = text.substring(0, digits).trimEnd('.')
    val whole = wholeText.toDoubleOrNull() ?: return null
    val end = wholeText.length
    val rest = text.substring(end)
    // A plain fraction: "1/2".
    val denominator = stripSlash(rest)
    if (denominator != null) {
        val (bottom, used) = integer(denominator) ?: return null
        if (bottom == 0 || wholeText.contains('.')) {
            return null
        }
        return (whole / bottom) to (text.length - denominator.length + used)
    }
    if (!wholeText.contains('.')) {
        fractionPart(rest)?.let { (part, used) -> return (whole + part) to (end + used) }
    }
    return whole to end
}

/**
 * The proper fraction that follows a whole number: a glyph, glued on or after spaces or a
 * hyphen, or "a/b" with a < b after spaces or a hyphen ("-1/2" as in the American "1-1/2").
 */
private fun fractionPart(rest: String): Pair<Double, Int>? {
    val after = if (rest.startsWith('-')) rest.substring(1) else rest.trimStart { it.isUnicodeSpace() }
    val gap = rest.length - after.length
    glyph(after)?.let { (part, used) -> return part to (gap + used) }
    if (gap == 0) {
        return null
    }
    val (top, topUsed) = integer(after) ?: return null
    val bottomText = stripSlash(after.substring(topUsed)) ?: return null
    val (bottom, bottomUsed) = integer(bottomText) ?: return null
    return if (bottom != 0 && top < bottom) {
        (top.toDouble() / bottom) to (rest.length - bottomText.length + bottomUsed)
    } else {
        null
    }
}

/** A slash, or the Unicode fraction slash of "1⁄2". */
private fun isSlash(c: Char): Boolean = c == '/' || c == '\u2044'

/** The text after a leading slash, if the text starts with one. */
private fun stripSlash(text: String): String? = if (text.firstOrNull()?.let(::isSlash) == true) text.substring(1) else null

/** Any Unicode vulgar fraction, whether [GLYPHS] reads it or not ("⅟", "↉"). */
private fun isFractionGlyph(c: Char): Boolean = c in '\u00BC'..'\u00BE' || c in '\u2150'..'\u215F' || c == '\u2189'

private fun integer(text: String): Pair<Int, Int>? {
    val used = text.indexOfFirst { !it.isAsciiDigit() }.let { if (it < 0) text.length else it }
    if (used == 0) {
        return null
    }
    val value = text.substring(0, used).toIntOrNull() ?: return null
    return value to used
}

private val GLYPHS: Map<Char, Double> = mapOf(
    '½' to 0.5,
    '⅓' to 1.0 / 3.0,
    '⅔' to 2.0 / 3.0,
    '¼' to 0.25,
    '¾' to 0.75,
    '⅛' to 0.125,
    '⅜' to 0.375,
    '⅝' to 0.625,
    '⅞' to 0.875,
    '⅕' to 0.2,
    '⅖' to 0.4,
    '⅗' to 0.6,
    '⅘' to 0.8,
    '⅙' to 1.0 / 6.0,
    '⅚' to 5.0 / 6.0,
    '⅐' to 1.0 / 7.0,
    '⅑' to 1.0 / 9.0,
    '⅒' to 0.1,
)

private fun glyph(text: String): Pair<Double, Int>? {
    val first = text.firstOrNull() ?: return null
    val value = GLYPHS[first] ?: return null
    return value to 1
}

/** Metric weights and volumes round to decimals; everything else (spoons, cups, ounces, counted items) to fractions. */
private fun isMetric(unit: String): Boolean = unit.trimEnd('.').lowercase() in METRIC_UNITS

private val METRIC_UNITS = setOf(
    "g", "gr", "gram", "grams", "kg", "kgs", "kilogram", "kilograms", "mg",
    "ml", "millilitre", "millilitres", "milliliter", "milliliters",
    "l", "litre", "litres", "liter", "liters", "cl", "dl",
)

private fun formatAmount(value: Double, metric: Boolean): String =
    if (metric) formatMetric(value) else formatFraction(value)

/** 437 → "435", 37.4 → "37", 2.25 → "2.3", 0.333 → "0.33". */
private fun formatMetric(value: Double): String {
    val rounded = when {
        value >= 100.0 -> round(value / 5.0) * 5.0
        value >= 10.0 -> round(value)
        value >= 1.0 -> round(value * 10.0) / 10.0
        else -> max(round(value * 100.0) / 100.0, 0.01)
    }
    return String.format(Locale.ROOT, "%.2f", rounded).trimEnd('0').trimEnd('.')
}

/**
 * The nearest kitchen fraction: halves, thirds, quarters, or ⅛ for a small amount (3/8
 * comes out as ⅓ and 7/8 as ¾), as "1½"; whole numbers from 10 up. Never rounds a real
 * amount down to 0.
 */
private fun formatFraction(value: Double): String {
    if (value >= 10.0) {
        return round(value).toLong().toString()
    }
    val parts = listOf(
        0.0 to "",
        0.125 to "⅛",
        0.25 to "¼",
        1.0 / 3.0 to "⅓",
        0.5 to "½",
        2.0 / 3.0 to "⅔",
        0.75 to "¾",
        1.0 to "",
    )
    var whole = truncate(value)
    val remainder = value - whole
    var best = parts[0]
    for (part in parts) {
        if (abs(part.first - remainder) < abs(best.first - remainder)) {
            best = part
        }
    }
    if (best.first == 1.0) {
        whole += 1.0
    }
    return when (val count = whole.toLong()) {
        0L -> if (best.second.isEmpty()) "⅛" else best.second
        else -> "$count${best.second}"
    }
}
