package com.reciperepository.app.media.evidence

/*
 * The server counts and indexes Unicode scalar values (`str::chars`), never
 * UTF-16 units, so every text helper here walks code points: an emoji must
 * count as one character for the OCR caps and the similarity keys.
 */

internal inline fun String.forEachCodePoint(action: (Int) -> Unit) {
    var index = 0
    while (index < length) {
        val codePoint = codePointAt(index)
        action(codePoint)
        index += Character.charCount(codePoint)
    }
}

internal inline fun String.anyCodePoint(predicate: (Int) -> Boolean): Boolean {
    var index = 0
    while (index < length) {
        val codePoint = codePointAt(index)
        if (predicate(codePoint)) return true
        index += Character.charCount(codePoint)
    }
    return false
}

internal fun String.codePointCount(): Int {
    var count = 0
    forEachCodePoint { count++ }
    return count
}

internal fun String.codePointList(): List<Int> {
    val points = ArrayList<Int>(length)
    forEachCodePoint { points += it }
    return points
}

internal fun List<Int>.codePointString(): String {
    val builder = StringBuilder(size)
    for (codePoint in this) builder.appendCodePoint(codePoint)
    return builder.toString()
}

/** Rust's `char::is_alphabetic`: the Unicode Alphabetic property. */
/*
 * Rust's character classes come from the Unicode scalar tables. On the JVM these use
 * java.lang.Character's tables; on API 29 the platform's ICU tables are older (Unicode
 * 12), so a character added later may classify differently on a device than in the
 * JVM goldens. ASCII, emoji and the scripts the OCR fixtures contain are the same.
 */

/**
 * Rust's `char::is_alphabetic`: the Unicode Alphabetic property. The JVM and Android's
 * ICU tables are not the same Unicode version (see the note above).
 */
internal fun isAlphabetic(codePoint: Int): Boolean = Character.isAlphabetic(codePoint)

/**
 * Rust's `char::is_numeric`: the Nd, Nl and No general categories, with the same
 * JVM-vs-device Unicode table caveat as [isAlphabetic].
 */
internal fun isNumeric(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
    Character.DECIMAL_DIGIT_NUMBER.toInt(),
    Character.LETTER_NUMBER.toInt(),
    Character.OTHER_NUMBER.toInt(),
    -> true
    else -> false
}

internal fun isAlphanumeric(codePoint: Int): Boolean = isAlphabetic(codePoint) || isNumeric(codePoint)

internal fun isAsciiAlphabetic(codePoint: Int): Boolean =
    codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code

/** Rust's `char::is_whitespace`: the Unicode White_Space property. */
internal fun isWhitespace(codePoint: Int): Boolean =
    Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x85

internal fun String.splitWhitespace(): List<String> {
    val parts = ArrayList<String>()
    var start = -1
    var index = 0
    while (index < length) {
        val codePoint = codePointAt(index)
        if (isWhitespace(codePoint)) {
            if (start >= 0) {
                parts += substring(start, index)
                start = -1
            }
        } else if (start < 0) {
            start = index
        }
        index += Character.charCount(codePoint)
    }
    if (start >= 0) parts += substring(start)
    return parts
}

internal fun String.trimWhitespace(): String {
    var start = 0
    var end = length
    while (start < end) {
        val codePoint = codePointAt(start)
        if (!isWhitespace(codePoint)) break
        start += Character.charCount(codePoint)
    }
    while (end > start) {
        val codePoint = codePointBefore(end)
        if (!isWhitespace(codePoint)) break
        end -= Character.charCount(codePoint)
    }
    return substring(start, end)
}

/** Rust's `char::to_lowercase`: the full, possibly multi-character mapping. */
internal fun lowercaseCodePoint(codePoint: Int): String =
    String(Character.toChars(codePoint)).lowercase()

/** Rust's `to_ascii_lowercase`, which leaves every non-ASCII character alone. */
internal fun String.asciiLowercase(): String {
    val builder = StringBuilder(length)
    for (char in this) builder.append(if (char in 'A'..'Z') char + ('a' - 'A') else char)
    return builder.toString()
}

/** Rust's `eq_ignore_ascii_case`. */
internal fun String.equalsAsciiIgnoreCase(other: String): Boolean {
    if (length != other.length) return false
    for (index in indices) {
        val left = this[index]
        val right = other[index]
        if (left != right && left.lowercaseAscii() != right.lowercaseAscii()) return false
    }
    return true
}

private fun Char.lowercaseAscii(): Char = if (this in 'A'..'Z') this + ('a' - 'A') else this

internal fun alphanumericCount(value: String): Int {
    var count = 0
    value.forEachCodePoint { if (isAlphanumeric(it)) count++ }
    return count
}

internal fun alphabeticCount(value: String): Int {
    var count = 0
    value.forEachCodePoint { if (isAlphabetic(it)) count++ }
    return count
}

internal fun numericCount(value: String): Int {
    var count = 0
    value.forEachCodePoint { if (isNumeric(it)) count++ }
    return count
}

/** Trimmed text cut to at most [max] code points, with an ellipsis when cut. */
internal fun boundedText(value: String, max: Int): String {
    val text = value.trimWhitespace()
    var index = 0
    var count = 0
    while (index < text.length && count < max) {
        index += Character.charCount(text.codePointAt(index))
        count++
    }
    return if (index < text.length) text.substring(0, index) + "…" else text
}

internal fun List<Int>.containsSlice(slice: List<Int>): Boolean {
    if (slice.isEmpty()) return true
    for (start in 0..size - slice.size) {
        var matches = true
        for (offset in slice.indices) {
            if (this[start + offset] != slice[offset]) {
                matches = false
                break
            }
        }
        if (matches) return true
    }
    return false
}
