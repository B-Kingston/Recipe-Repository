package com.reciperepository.app.search

import com.reciperepository.app.data.repo.Block
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.isUnicodeSpace
import com.reciperepository.app.domain.splitWhitespace
import com.reciperepository.app.domain.trimUnicode
import kotlin.math.ln

/*
 * The server's word search: src/search.rs keyword_terms and keyword_rank.
 * The embedding path (and so recipe_document, title bonuses and phrase
 * matching) is gone; BM25 over every word of a recipe is the whole search,
 * computed in memory because a phone library is small.
 */

/** Longest accepted search query, in characters. */
internal const val QUERY_LIMIT: Int = 200

/** Most recipes a search returns. */
internal const val MAX_RESULTS: Int = 24

/** A word match must score at least this share of the best word match. */
private const val KEYWORD_CUTOFF: Float = 0.25f

/** BM25 term-frequency saturation. */
private const val BM25_K1: Float = 1.2f

/** BM25 document-length normalisation. */
private const val BM25_B: Float = 0.75f

/** Title words count this many times, so a title match outweighs a passing mention. */
private const val TITLE_WEIGHT: Int = 3

/** Words too common in recipes and queries to rank by. */
private val STOPWORDS: Set<String> = setOf(
    "a", "an", "and", "as", "at", "by", "for", "from", "in", "into", "of", "on", "or", "the", "to",
    "with",
)

/** Trims a raw search value and caps it at 200 characters. */
fun normalizeQuery(raw: String): String {
    val trimmed = raw.trimUnicode()
    val capped = if (trimmed.charCount() <= QUERY_LIMIT) {
        trimmed
    } else {
        trimmed.substring(0, trimmed.offsetByCodePoints(0, QUERY_LIMIT))
    }
    return capped.trimEnd { it.isUnicodeSpace() }
}

/**
 * Collapses runs of whitespace (including newlines) to single spaces and
 * drops web addresses: a Markdown link keeps its label, a bare URL goes.
 * A citation's slug ("…/spanish-rice-recipe-using-leftover-rice") once
 * outweighed the dish itself and filed an Egyptian tomato rice as Spanish.
 */
fun squash(text: String): String =
    text.splitWhitespace().mapNotNull { word ->
        val http = word.indexOf("http://")
        val start = if (http >= 0) http else word.indexOf("https://")
        val kept = if (start >= 0) {
            word.substring(0, start)
                .trimEnd { it in "([]<" }
                .trimStart { it in "([" }
        } else {
            word
        }
        kept.takeIf { it.isNotEmpty() }
    }.joinToString(" ")

/**
 * Lowercased words of [text], split on anything but letters and digits,
 * stopwords dropped and each cut to a stem its singular and plural share
 * ("tomatoes" and "tomato" -> "tomato").
 */
fun tokens(text: String): List<String> {
    val words = ArrayList<String>()
    val current = StringBuilder()

    fun flush() {
        if (current.isEmpty()) return
        val word = current.toString().lowercase()
        if (word !in STOPWORDS) words += stem(word)
        current.setLength(0)
    }

    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        if (isAlphanumeric(codePoint)) current.appendCodePoint(codePoint) else flush()
        index += Character.charCount(codePoint)
    }
    flush()
    return words
}

/**
 * Drops a plural "s", then a final "e", then turns a final "y" into "i",
 * so both forms of a word meet: dish(es) -> "dish", cookie(s) -> "cooki",
 * berry/berries -> "berri", quiche(s) -> "quich". Words of three letters or
 * fewer, and "-ss" and "-us" words (glass, hummus), keep their "s".
 */
private fun stem(word: String): String {
    var stem = word
    if (stem.charCount() > 3 && stem.endsWith('s') && !stem.endsWith("ss") && !stem.endsWith("us")) {
        stem = stem.dropLast(1)
    }
    if (stem.charCount() > 3 && stem.endsWith('e')) {
        stem = stem.dropLast(1)
    }
    if (stem.charCount() > 3 && stem.endsWith('y')) {
        stem = stem.dropLast(1) + "i"
    }
    return stem
}

/**
 * Every word of a recipe for BM25: the title (counted [TITLE_WEIGHT] times),
 * description, ingredient lines and method, uncapped.
 */
fun keywordTerms(title: String, description: String, blocks: List<Block>): List<String> {
    val titleTerms = tokens(title)
    val terms = ArrayList<String>(titleTerms.size * TITLE_WEIGHT)
    repeat(TITLE_WEIGHT) { terms.addAll(titleTerms) }
    terms.addAll(tokens(squash(description)))
    for (block in blocks) {
        terms.addAll(tokens(squash("${block.quantity} ${block.unit} ${block.text}")))
    }
    return terms
}

/** One recipe's searchable words, as [keywordRank] compares them. */
data class KeywordDocument(val id: String, val terms: List<String>)

/**
 * Ids of the recipes that match a query by BM25, best first: at least one
 * query word, a score of at least `KEYWORD_CUTOFF` times the best, at most
 * `MAX_RESULTS`.
 */
fun keywordRank(query: String, documents: List<KeywordDocument>): List<String> {
    val terms = tokens(query).sorted().distinct()
    if (terms.isEmpty() || documents.isEmpty()) return emptyList()

    val wanted = terms.toSet()
    val count = documents.size.toFloat()
    val average = (documents.sumOf { it.terms.size }.toFloat() / count).coerceAtLeast(1f)
    val frequencies = documents.map { document ->
        val found = HashMap<String, Int>()
        for (word in document.terms) {
            if (word in wanted) found[word] = (found[word] ?: 0) + 1
        }
        found
    }
    val idf = terms.map { term ->
        val with = frequencies.count { it.containsKey(term) }.toFloat()
        ln(1f + (count - with + 0.5f) / (with + 0.5f))
    }

    val scored = ArrayList<Scored>(documents.size)
    documents.forEachIndexed { index, document ->
        val found = frequencies[index]
        if (found.isEmpty()) return@forEachIndexed
        val norm = BM25_K1 * (1f - BM25_B + BM25_B * document.terms.size / average)
        var score = 0f
        for ((term, weight) in terms.zip(idf)) {
            val frequency = found[term]?.toFloat() ?: continue
            score += weight * frequency * (BM25_K1 + 1f) / (frequency + norm)
        }
        scored += Scored(score, document.id)
    }
    scored.sortWith(compareByDescending<Scored> { it.score }.thenBy { it.id })

    val best = scored.firstOrNull()?.score ?: return emptyList()
    return scored.asSequence()
        .takeWhile { it.score >= best * KEYWORD_CUTOFF }
        .take(MAX_RESULTS)
        .map { it.id }
        .toList()
}

private class Scored(val score: Float, val id: String)

/** Rust's `char::is_alphanumeric`: the Unicode Alphabetic property or a numeric category. */
private fun isAlphanumeric(codePoint: Int): Boolean =
    Character.isAlphabetic(codePoint) || when (Character.getType(codePoint)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(),
        Character.LETTER_NUMBER.toInt(),
        Character.OTHER_NUMBER.toInt(),
        -> true
        else -> false
    }
