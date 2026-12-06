package com.reciperepository.app.domain

/*
 * Rust splits and trims on the Unicode White_Space property; Java's
 * Character.isWhitespace leaves out no-break spaces (U+00A0, U+202F), which
 * recipe text uses ("1½" written with a no-break space). These helpers keep
 * the ported text handling faithful.
 */

internal fun Char.isUnicodeSpace(): Boolean =
    this == ' ' || this == '\t' || this == '\n' || this == '\u000B' || this == '\u000C' || this == '\r' ||
        this == '\u0085' || this == '\u00A0' || this == '\u1680' ||
        this in '\u2000'..'\u200A' || this == '\u2028' || this == '\u2029' || this == '\u202F' ||
        this == '\u205F' || this == '\u3000'

/** The words of [text], split as Rust's `split_whitespace`. */
internal fun String.splitWhitespace(): List<String> {
    val words = ArrayList<String>()
    var start = -1
    for (index in indices) {
        if (this[index].isUnicodeSpace()) {
            if (start >= 0) {
                words.add(substring(start, index))
                start = -1
            }
        } else if (start < 0) {
            start = index
        }
    }
    if (start >= 0) {
        words.add(substring(start))
    }
    return words
}

/** [text] without leading and trailing Unicode whitespace, as Rust's `trim`. */
internal fun String.trimUnicode(): String = trim { it.isUnicodeSpace() }

/** The number of characters (not UTF-16 units), as Rust's `chars().count()`. */
internal fun String.charCount(): Int = codePointCount(0, length)

/** The number of bytes in UTF-8, as Rust's `str::len()`. */
internal fun String.byteCount(): Int = toByteArray(Charsets.UTF_8).size

// Port of src/chat.rs::clip
/** [text] cut to at most [max] characters; a cut text ends in "…". */
internal fun clip(text: String, max: Int): String {
    if (text.charCount() <= max) {
        return text
    }
    var index = 0
    var taken = 0
    while (index < text.length && taken < max - 1) {
        index += Character.charCount(text.codePointAt(index))
        taken++
    }
    return text.substring(0, index) + "…"
}
