package com.reciperepository.app.media.engine.page

import com.reciperepository.app.media.evidence.DESCRIPTION_MAX_CHARS

/** Open Graph/title metadata of the social post page, as written on the page. */
data class PageMetadata(val title: String, val description: String) {
    companion object {
        val EMPTY = PageMetadata(title = "", description = "")
    }
}

/**
 * A fetched HTML page with an ASCII-lowercased copy, so matches in the copy
 * index the original. Only ASCII is folded, which keeps every offset valid.
 */
internal class PageHtml(private val html: String) {
    private val lower = html.asciiLowercase()

    /** The decoded and bounded `<title>` text, or null when there is none. */
    fun title(): String? {
        val start = lower.indexOf("<title")
        if (start < 0) return null
        val contentStart = lower.indexOf('>', start).let { if (it < 0) return null else it + 1 }
        val contentEnd = lower.indexOf("</title>", contentStart)
        if (contentEnd < 0) return null
        val text = boundedText(decodeEntities(stripTags(html.substring(contentStart, contentEnd))))
        return text.takeIf { it.trimUnicode().isNotEmpty() }
    }

    /**
     * The `content` of the first non-empty `<meta>` whose `property` or `name`
     * is [wanted]. Entities are left for the caller, as Rust's `PageHtml::meta`.
     */
    fun meta(wanted: String): String? {
        var cursor = 0
        while (true) {
            val start = lower.indexOf("<meta", cursor)
            if (start < 0) return null
            val end = lower.indexOf('>', start)
            if (end < 0) return null
            val tag = html.substring(start, end + 1)
            val property = htmlAttribute(tag, "property") ?: htmlAttribute(tag, "name").orEmpty()
            if (property.equals(wanted, ignoreCase = true)) {
                val content = htmlAttribute(tag, "content")
                if (content != null && content.trimUnicode().isNotEmpty()) return content
            }
            cursor = end + 1
        }
    }
}

/** The value of [wanted] inside one tag, quoted or bare, as written. */
internal fun htmlAttribute(tag: String, wanted: String): String? {
    val index = tag.asciiLowercase().indexOf("$wanted=")
    if (index < 0) return null
    val after = tag.substring(index + wanted.length + 1).trimStart()
    if (after.startsWith('"')) return after.substring(1).substringBefore('"')
    if (after.startsWith('\'')) return after.substring(1).substringBefore('\'')
    return after.split(Whitespace).firstOrNull().orEmpty().trimEnd('>')
}

internal fun stripTags(value: String): String {
    val output = StringBuilder(value.length)
    var inside = false
    for (character in value) {
        when {
            character == '<' -> inside = true
            character == '>' -> inside = false
            !inside -> output.append(character)
        }
    }
    return output.toString()
}

/**
 * Decodes HTML character references in one pass, so decoded text is never
 * decoded again (`&amp;lt;` becomes `&lt;`, not `<`). Unknown or malformed
 * references stay as written.
 */
internal fun decodeEntities(value: String): String {
    val output = StringBuilder(value.length)
    var index = 0
    while (index < value.length) {
        val ampersand = value.indexOf('&', index)
        if (ampersand < 0) {
            output.append(value, index, value.length)
            break
        }
        output.append(value, index, ampersand)
        // The longest reference decoded here, `#x10FFFF`, ends within eight
        // characters, as in the server's decoder.
        val semicolon = (ampersand + 1 until minOf(ampersand + 11, value.length))
            .firstOrNull { value[it] == ';' }
        val decoded = semicolon?.let { decodeReference(value.substring(ampersand + 1, it)) }
        if (decoded == null) {
            output.append('&')
            index = ampersand + 1
        } else {
            output.append(decoded)
            index = semicolon + 1
        }
    }
    return output.toString()
}

private fun decodeReference(name: String): String? {
    when (name) {
        "amp" -> return "&"
        "quot" -> return "\""
        "apos" -> return "'"
        "lt" -> return "<"
        "gt" -> return ">"
    }
    if (!name.startsWith('#')) return null
    val number = name.substring(1)
    val (radix, digits) = when {
        number.startsWith('x') || number.startsWith('X') -> 16 to number.substring(1)
        else -> 10 to number
    }
    if (digits.isEmpty() || !digits.all { Character.digit(it, radix) >= 0 }) return null
    val codePoint = digits.toIntOrNull(radix) ?: return null
    if (codePoint !in 0..0x10FFFF || codePoint in 0xD800..0xDFFF) return null
    return String(Character.toChars(codePoint))
}

/**
 * Trims [value] and cuts it to at most [max] characters, appending an ellipsis
 * when something was cut.
 */
internal fun boundedText(value: String, max: Int = DESCRIPTION_MAX_CHARS): String {
    val trimmed = value.trimUnicode()
    var end = 0
    var characters = 0
    while (characters < max && end < trimmed.length) {
        end += Character.charCount(trimmed.codePointAt(end))
        characters++
    }
    if (end >= trimmed.length) return trimmed
    return trimmed.substring(0, end) + "…"
}

/** Platforms whose page titles read `<account> on <Platform>: "<caption>"`. */
private val TitlePlatformSuffixes = listOf(" on instagram", " on facebook")

/**
 * Instagram and Facebook page titles embed the whole caption, which the
 * cleaner would read twice and the draft would use as its source title. When
 * a title has the shape `<account>: "<quoted text>"` and either the account
 * ends with a platform marker or the quoted text repeats the caption, only the
 * account part is kept. Any other title is unchanged.
 */
internal fun accountTitle(title: String, description: String): String {
    fun isMark(character: Char) = isUnicodeSpace(character) || isInvisibleMark(character)
    fun flatten(text: String): String = text.split(EditMarks)
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .lowercase()

    val trimmed = title.trim { isMark(it) }
    val caption = flatten(description)
    for (colon in trimmed.indices.filter { trimmed[it] == ':' }) {
        val account = trimmed.substring(0, colon).trim { isMark(it) }
        val quoted = trimmed.substring(colon + 1).trim { isMark(it) }
        if (!quoted.startsWith("\"") && !quoted.startsWith("“")) continue
        val unquoted = quoted.substring(1)
        if (!unquoted.endsWith("\"") && !unquoted.endsWith("”")) continue
        val flattened = flatten(unquoted.dropLast(1))
        val platform = account.lowercase()
        val namesPlatform = TitlePlatformSuffixes.any { platform.endsWith(it) }
        val repeatsCaption = flattened.isNotEmpty() && caption.isNotEmpty() &&
            (caption.startsWith(flattened) || flattened.startsWith(caption))
        if (account.isNotEmpty() && (namesPlatform || repeatsCaption)) return account
    }
    return trimmed
}

/** Bidi controls, zero-width characters and soft hyphens found around script transitions. */
private fun isInvisibleMark(character: Char): Boolean =
    character in '\u200b'..'\u200f' || character == '\ufeff' || character == '\u00ad'

/** Rust's char::is_whitespace: Java omits the non-breaking spaces and NEL. */
private fun isUnicodeSpace(character: Char): Boolean =
    character.isWhitespace() || Character.isSpaceChar(character) || character == '\u0085'

private fun String.trimUnicode(): String {
    var start = 0
    var end = length
    while (start < end && isUnicodeSpace(this[start])) start++
    while (end > start && isUnicodeSpace(this[end - 1])) end--
    return substring(start, end)
}

private fun String.asciiLowercase(): String {
    val characters = CharArray(length)
    for (index in indices) {
        val character = this[index]
        characters[index] = if (character in 'A'..'Z') character + ('a' - 'A') else character
    }
    return String(characters)
}

private val Whitespace = Regex("\\s+")

/** Whitespace, bidi controls and zero-width marks: the delimiters account titles pad with. */
private val EditMarks = Regex("[\\s\\p{Z}\\u0085\\u200B-\\u200F\\uFEFF\\u00AD]+")
