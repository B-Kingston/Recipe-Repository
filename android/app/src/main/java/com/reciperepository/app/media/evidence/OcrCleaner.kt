package com.reciperepository.app.media.evidence

/** A cleaned row needs at least this many letters or digits to be kept. */
internal const val OCR_ROW_MIN_ALNUM: Int = 3

/** Total characters one frame's cleaned rows may keep. */
private const val OCR_ROW_CHAR_BUDGET = 2_400

/** Units a quantity is measured in, lower case, attached or as the next word. */
private val OCR_UNITS = setOf(
    "c", "f", "g", "l", "kg", "lb", "lbs", "mg", "ml", "oz", "cm", "°c", "°f",
    "cup", "cups", "gram", "grams", "liter", "liters", "litre", "litres",
    "ounce", "ounces", "pound", "pounds", "tbsp", "tsp", "tablespoon", "tablespoons",
    "teaspoon", "teaspoons", "inch", "inches", "degree", "degrees",
    "sec", "secs", "second", "seconds", "min", "mins", "minute", "minutes",
    "hr", "hrs", "hour", "hours",
)

/** Function words that may pass the short-word filter. */
private val SHORT_OCR_WORDS = setOf(
    "a", "am", "an", "as", "at", "be", "by", "do", "i", "if", "in", "is", "it",
    "me", "my", "no", "of", "on", "or", "so", "to", "up", "us", "we",
)

private val OCR_SEPARATORS = setOf(',', ';', ':', '.', '|', '+', '=', '&', '…', '·')

private val OCR_EDGE_PUNCTUATION = setOf(
    ',', ';', ':', '.', '!', '?',
    '，', '。', '、', '！', '？',
    '(', ')', '[', ']', '{', '}', '"', '\'',
    '“', '”', '‘', '’', '«', '»', '…',
)

private val STEP_WORDS = setOf("step", "steps")

/**
 * Word pairs OCR reads as one token when the space between them falls between two
 * characters. Only a token that is one of these with its space removed is split
 * again; nothing else is rewritten, so the repair never corrects spelling.
 */
private val OCR_JOINED_PAIRS = listOf(
    "a hefty",
    "all the",
    "cook on",
    "i got",
    "in the",
    "lightly oiled",
    "meat and",
    "of long",
    "oiled pan",
    "the middle",
    "tsp of",
    "very well",
    "with a",
    "with the",
    "you like",
)

/** A word that makes a bare number before it a quantity. */
private val QUANTITY_CONTEXT_WORDS = setOf(
    "banana", "bananas", "beef", "black", "butter", "carrot", "carrots", "cheese",
    "chicken", "chili", "clove", "cloves", "cream", "egg", "eggs", "flour", "garlic",
    "grain", "handful", "handfuls", "head", "heads", "heavy", "juice", "meat", "oil",
    "onion", "onions", "pancake", "pancakes", "paprika", "pasta", "parmesan", "pepper",
    "pinch", "piece", "pieces", "pork", "potato", "potatoes", "rice", "salt", "sauce",
    "servings", "spinach", "spring", "stalk", "stalks", "stock", "tomato", "tomatoes",
    "water", "white", "yogurt", "zucchini",
)

private val QUANTITY_CONNECTORS = setOf(
    "a", "an", "and", "chopped", "cooked", "diced", "dried", "fresh", "grain",
    "large", "long", "of", "ripe", "small", "smoked", "sun", "the",
)

/** Words that anchor a caption as real cooking text. */
private val READABILITY_ANCHORS = setOf(
    "add", "ahead", "all-purpose", "and", "aromatic", "asian", "basmati", "bbq",
    "basic", "before", "black", "break", "butter", "chicken", "chili", "cook",
    "cooked", "cooking", "cream", "cup", "cups", "egg", "easy", "fold", "for",
    "fried", "garlic", "get", "gochujang", "grill", "head", "heat", "in",
    "ingredients", "into", "just", "later", "let", "light", "like", "little", "low",
    "mash", "master", "me", "medium", "mix", "minutes", "noodle", "noodles",
    "oyster", "oil", "on", "onion", "once", "paprika", "pan", "pantry", "pepper",
    "perfect", "pinch", "place", "plate", "pasta", "recipe", "remove", "rice",
    "salt", "sauce", "season", "serve", "serving", "sesame", "shaoxing", "skewers",
    "soft", "spring", "stock", "sugar", "table", "till", "timing", "tomato",
    "tomatoes", "top", "touch", "until", "very", "well", "with", "wrong", "you",
)

private fun isInvisibleMark(char: Char): Boolean =
    char in '\u200B'..'\u200F' || char == '\uFEFF' || char == '\u00AD'

/** An ASCII digit or a vulgar fraction, which the engine can read as one glyph. */
private fun isOcrDigit(char: Char): Boolean =
    char in '0'..'9' || char in '\u00BC'..'\u00BE' || char in '\u2150'..'\u215E'

private fun isOcrSeparator(char: Char): Boolean = char in OCR_SEPARATORS

private fun isOcrEdgePunctuation(char: Char): Boolean = char in OCR_EDGE_PUNCTUATION

private fun isOcrUnit(value: String): Boolean = value in OCR_UNITS

private fun isShortOcrWord(value: String): Boolean = value in SHORT_OCR_WORDS

private fun isQuantityContextWord(value: String): Boolean =
    isOcrUnit(value) || value in QUANTITY_CONTEXT_WORDS

private fun isQuantityConnector(value: String): Boolean = value in QUANTITY_CONNECTORS

private fun isNumericOcrToken(value: String): Boolean = value.any(::isOcrDigit)

private fun ocrDigitCount(value: String): Int = value.count(::isOcrDigit)

private fun numericShape(value: String): Boolean =
    ocrDigitCount(value) > 0 && value.all { isOcrDigit(it) || it == '/' || it == '-' || it == '.' || it == ':' || it == '%' }

private fun validNumericToken(value: String): Boolean {
    if (!numericShape(value)) return false
    val digits = ocrDigitCount(value)
    return if (value.contains(':')) {
        // A short clock/timer value can be a real recipe fact, but a burned-in
        // video counter such as 00:00:00.000 must never pass this gate.
        value.count { it == ':' } == 1 && digits <= 4
    } else {
        // Keep ordinary quantities, fractions, ranges, and decimals. Long digit
        // runs are almost invariably counters, watermarks, or garbage.
        digits <= 3
    }
}

/** A number with its unit attached (`200g`, `1½cups`, `180°C`): up to three digits, then one unit. */
private fun validAttachedQuantity(value: String): Boolean {
    var index = 0
    while (index < value.length && isOcrDigit(value[index])) index++
    return index in 1..3 && isOcrUnit(value.substring(index).asciiLowercase())
}

/** Normalizes the invisible marks and look-alike punctuation every OCR pass shares. */
private fun normalizeOcrCharacters(value: String): String {
    val builder = StringBuilder(value.length)
    for (char in value) {
        when (char) {
            in '\u200B'..'\u200F', '\uFEFF', '\u00AD' -> Unit
            '\u2019', '\u2018' -> builder.append('\'')
            '\u2013', '\u2014' -> builder.append('-')
            else -> builder.append(char)
        }
    }
    return builder.toString()
}

/**
 * Split punctuation that OCR inserted between words while retaining valid numeric
 * forms such as `1/2`, `2-3`, and `180°C`.
 */
internal fun splitRawOcrToken(raw: String): List<String> {
    val token = normalizeOcrCharacters(raw)
    if (numericShape(token)) return listOf(token)
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    for (char in token) {
        if (isOcrSeparator(char)) {
            if (current.isNotEmpty()) {
                parts += current.toString()
                current.clear()
            }
        } else {
            current.append(char)
        }
    }
    if (current.isNotEmpty()) parts += current.toString()
    return parts.ifEmpty { listOf(token) }
}

/**
 * Normalize and validate one OCR token: reject letter-first digit soup (`F11-10`),
 * long numeric runs, mixed-script fragments, and punctuation-heavy texture
 * readings before they reach the recipe model.
 */
internal fun normalizeOcrToken(value: String): String? {
    var token = normalizeOcrCharacters(value)
    // Edge punctuation and a decorative hyphen are stripped until neither is
    // exposed any more, so cleaning a row twice gives the same token.
    while (true) {
        val trimmed = token.trim(::isOcrEdgePunctuation)
        // A hyphen hugging a word is decoration or a line-break artefact
        // (-FOOD-); numbers keep theirs (-18).
        val stripped = if (trimmed.anyCodePoint(::isAlphabetic)) trimmed.trim('-') else trimmed
        if (stripped == token) break
        token = stripped
    }
    if (token.isEmpty() || token == "&") return null
    val alphanumeric = alphanumericCount(token)
    if (alphanumeric == 0 || alphanumeric * 2 < token.codePointCount()) return null
    val alphabetic = alphabeticCount(token)
    val lower = token.asciiLowercase()
    if (alphabetic == 0) {
        if (!validNumericToken(token)) return null
    } else {
        // A token with letters and digits must be a number with its unit;
        // anything else mixing them is digit soup.
        val attachedQuantity = validAttachedQuantity(token)
        if (token.any(::isOcrDigit) && !attachedQuantity) return null
        if (alphabetic < 3 && !isOcrUnit(lower) && !isShortOcrWord(lower) && !attachedQuantity) {
            return null
        }
    }
    // Tokens that mix Latin letters with Arabic letters are almost always
    // background-texture misreads; genuine bilingual overlays keep each script in
    // its own word.
    val latin = token.anyCodePoint(::isAsciiAlphabetic)
    val arabic = token.anyCodePoint { it in 0x0600..0x06FF }
    return if (latin && arabic) null else token
}

private fun repairJoinedToken(token: String): String? {
    val lower = token.asciiLowercase()
    return OCR_JOINED_PAIRS.firstOrNull { pair -> pair.replace(" ", "") == lower }
}

private fun repairOcrSpacing(text: String): String {
    val repaired = mutableListOf<String>()
    val words = text.splitWhitespace().flatMap { token ->
        val replacement = repairJoinedToken(token)?.let { pair ->
            if (token.firstOrNull()?.let { Character.isUpperCase(it.code) } == true) {
                pair.replaceFirstChar { it.uppercase() }
            } else {
                pair
            }
        } ?: token
        replacement.splitWhitespace()
    }
    for (word in words) {
        val letters = word.count { it in 'a'..'z' || it in 'A'..'Z' }
        // Duplicate OCR boxes frequently make an overlay read as `SAUCE SAUCE` or
        // `MASTER SAUCE MASTER`. Keep one occurrence per reading; temporal
        // consolidation still supplies corroboration across frames.
        val isUppercaseWord = letters >= 4 && word.none { it in 'a'..'z' }
        val duplicate = repaired.lastOrNull()?.equalsAsciiIgnoreCase(word) == true ||
            (isUppercaseWord && repaired.any { it.equalsAsciiIgnoreCase(word) })
        if (!duplicate) repaired += word
    }
    return repaired.joinToString(" ")
}

private fun numericTokenHasContext(tokens: List<String>, index: Int): Boolean {
    if (tokens[index].anyCodePoint(::isAlphabetic)) return true
    // `STEP 2`: the number labels a step rather than being a stray digit.
    if (index > 0 && tokens[index - 1].asciiLowercase() in STEP_WORDS) return true
    val end = minOf(tokens.size, index + 4)
    for (candidate in index + 1 until end) {
        val lower = tokens[candidate].asciiLowercase()
        if (isQuantityContextWord(lower)) return true
        if (!isQuantityConnector(lower)) break
    }
    return false
}

internal data class ScrubbedRows(val rows: List<String>, val droppedNumbers: Int)

/**
 * Drops invisible marks and unreadable tokens from the rows of one frame while
 * retaining quantities only when they are attached to a unit or an
 * ingredient-like word, which may sit on the next row. Keeps one entry per input
 * row.
 */
internal fun scrubOcrRows(rows: List<String>): ScrubbedRows {
    val tokens = mutableListOf<Pair<Int, String>>()
    rows.forEachIndexed { row, text ->
        for (word in text.splitWhitespace()) {
            for (raw in splitRawOcrToken(word)) {
                val token = normalizeOcrToken(raw) ?: continue
                tokens += row to token
            }
        }
    }
    val words = tokens.map { it.second }
    val kept = List(rows.size) { mutableListOf<String>() }
    var noise = 0
    tokens.forEachIndexed { index, (row, token) ->
        if (!isNumericOcrToken(token) || numericTokenHasContext(words, index)) {
            kept[row] += token
        } else {
            noise++
        }
    }
    return ScrubbedRows(kept.map { repairOcrSpacing(it.joinToString(" ")) }, noise)
}

/**
 * Whether any raw token is garbled beyond a misread: a long digit run that is not
 * a clock, letters before digits, or Latin mixed with Arabic.
 */
private fun hasSevereOcrNoise(raw: String): Boolean = raw.splitWhitespace().any { rawToken ->
    val token = buildString {
        for (char in rawToken) if (!isInvisibleMark(char)) append(char)
    }
    val digits = token.count { it in '0'..'9' }
    val alphabetic = alphabeticCount(token)
    val startsWithDigit = token.firstOrNull()?.let { it in '0'..'9' } == true
    (digits >= 7 && !token.contains(':')) ||
        (digits > 0 && alphabetic > 0 && !startsWithDigit) ||
        (token.anyCodePoint { it in 0x0600..0x06FF } && token.anyCodePoint(::isAsciiAlphabetic))
}

private fun hasReadabilityAnchor(text: String): Boolean =
    text.splitWhitespace().any { it.asciiLowercase() in READABILITY_ANCHORS }

/**
 * A scrubbed reading is kept only when it carries real words rather than
 * background noise: enough letters overall, not mostly digits, and at least one
 * word of two-plus letters.
 */
internal fun readingIsUseful(text: String): Boolean {
    if (alphabeticCount(text) < 3 || text.codePointCount() < 3) return false
    val alphanumeric = alphanumericCount(text)
    val digits = numericCount(text)
    if (alphanumeric > 0 && digits * 2 > alphanumeric) return false
    val tokens = text.splitWhitespace()
    val digitTokens = tokens.count { token -> !token.anyCodePoint(::isAlphabetic) }
    if (tokens.isNotEmpty() && digitTokens * 5 > tokens.size * 2) return false
    return hasRealWords(text)
}

/**
 * Real captions contain either two substantial words or one substantial cooking
 * word. The anchor check prevents plausible-looking random fragments such as
 * `loviaas uus` from becoming a singleton snippet.
 */
internal fun hasRealWords(text: String): Boolean {
    val strong = text.splitWhitespace().map(::alphabeticCount).filter { it >= 3 }
    return (strong.size >= 2 && strong.any { it >= 4 }) ||
        (strong.isNotEmpty() && hasReadabilityAnchor(text))
}

/**
 * Full engine-agnostic cleanup for one frame: scrub the tokens of every row,
 * repair known caption joins, bound the size, and reject the frame entirely when
 * nothing readable remains.
 */
internal fun cleanOcrRows(rows: List<OcrRow>): OcrReading? {
    val texts = rows.map { it.text }
    val raw = texts.joinToString(" ")
    val (scrubbed, numericNoise) = scrubOcrRows(texts)
    var budget = OCR_ROW_CHAR_BUDGET
    val cleaned = mutableListOf<OcrRow>()
    for ((row, text) in rows.zip(scrubbed)) {
        val bounded = boundedText(text, budget)
        if (alphanumericCount(bounded) < OCR_ROW_MIN_ALNUM) continue
        budget = (budget - bounded.codePointCount()).coerceAtLeast(0)
        cleaned += OcrRow(bounded, row.score)
        if (budget == 0) break
    }
    val reading = OcrReading(cleaned)
    val text = reading.plain()
    if (!readingIsUseful(text)) return null
    // A valid caption can share a frame with a counter or watermark. Keep the
    // caption when it still contains several substantial words, but do not turn
    // a lone surviving word next to severe digit soup into evidence.
    val substantialWords = text.splitWhitespace().count { alphabeticCount(it) >= 3 }
    if (numericNoise >= 3 || (substantialWords < 2 && hasSevereOcrNoise(raw))) return null
    return reading
}

/**
 * A chain backed by a single sample has no neighbouring corroboration, so it must
 * carry an anchor word (or three substantial words) on its own; corroborated
 * chains can carry uncommon ingredient names without a fixed dictionary.
 */
internal fun standaloneReadingIsStrong(text: String): Boolean {
    val substantialWords = text.splitWhitespace().count { alphabeticCount(it) >= 3 }
    return hasRealWords(text) &&
        substantialWords >= 2 &&
        (hasReadabilityAnchor(text) || substantialWords >= 3 || text.anyCodePoint { it in 0x0600..0x06FF })
}
