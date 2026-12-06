package com.reciperepository.app.media.evidence

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToLong

/** Separator between the on-screen rows of one card; the cleaner prompt explains it. */
internal const val OCR_ROW_SEPARATOR: String = " / "

/** Shortest row (in letters) dropped when another row already contains it. */
private const val OCR_REPEAT_MIN_KEY = 5

/** Rows the engine scored below this are dropped from a card no other sample corroborates. */
private const val OCR_LOW_ROW_SCORE = 0.85

/** A row or token needs this many samples reading it to survive a chain. */
private const val OCR_MIN_SUPPORT = 2

/**
 * Two rows are the same on-screen row when their space-less lower-case text is at
 * least this similar (edits / longer length). Rows shorter than
 * [OCR_SHORT_KEY] letters must be closer: one edit is a quarter of them.
 */
private const val OCR_ROW_MATCH = 0.75
private const val OCR_ROW_MATCH_SHORT = 0.8
private const val OCR_SHORT_KEY = 6

/**
 * A reading joins a chain when this share of its text, or of the previous
 * sample's text, consists of rows the other side has too; the shared text must
 * span at least [OCR_JOIN_MIN_CHARS] letters.
 */
private const val OCR_JOIN_CONTAINED_PERCENT = 60
private const val OCR_JOIN_MIN_CHARS = 4

/** A reading also joins when its whole text, ignoring spaces and row breaks, is this similar to the previous sample's. */
private const val OCR_JOIN_WHOLE = 0.7

/** Distinct readings remembered per row cluster for matching. */
private const val OCR_CLUSTER_KEYS = 8

/** Distinct readings compared when picking a medoid. */
private const val OCR_MEDOID_GROUPS = 24

/** One visual row of on-screen text; `score` is the engine's confidence, when it gave one. */
data class OcrRow(val text: String, val score: Double? = null)

/** The rows of one frame that survived cleaning, top to bottom. */
data class OcrReading(val rows: List<OcrRow>) {
    /** The rows as one line of plain text, for the token gates. */
    fun plain(): String = rows.joinToString(" ") { it.text }

    /** The rows the way a snippet and the media debugger show them. */
    fun display(): String = rows.joinToString(OCR_ROW_SEPARATOR) { it.text }
}

/** One engine reading of a sampled frame: the raw rows next to the cleaned reading. */
data class SlotCapture(val raw: String, val cleaned: OcrReading?)

/**
 * One engine frame result. [lines] are visual rows with scores when the engine
 * emitted them; otherwise [text] is split on newlines, which is how old fixtures
 * and the benchmark CLI carry rows.
 */
data class OcrFrameInput(
    val text: String,
    val lines: List<Pair<String, Double?>> = emptyList(),
    val skipped: Boolean = false,
) {
    companion object {
        fun fromJson(frame: JsonObject): OcrFrameInput {
            val lines = ((frame["lines"] as? JsonArray) ?: emptyList()).mapNotNull { element ->
                val line = element as? JsonObject ?: return@mapNotNull null
                val text = line.stringOrNull("text") ?: return@mapNotNull null
                text to line.doubleOrNull("score")
            }
            return OcrFrameInput(
                text = frame.stringOrNull("text") ?: "",
                lines = lines,
                skipped = frame.booleanOrNull("skipped") ?: false,
            )
        }
    }
}

/** One caption chain's outcome for the media debugger. */
data class OcrCardTrace(val seconds: Long, val text: String, val kept: Boolean)

/** The snippets of one collapse plus the per-slot and per-chain mapping the debugger needs. */
data class CollapseOutcome(
    val snippets: List<OcrSnippet>,
    /** Per sampled-frame slot, which chain the reading joined. */
    val cardOfSlot: List<Int?>,
    /** One trace per chain in creation order; [OcrCardTrace.kept] marks the ones that became snippets. */
    val cards: List<OcrCardTrace>,
)

/** The rows of one engine frame result, `lines` first and newline text as the fallback. */
fun frameRows(frame: OcrFrameInput): List<OcrRow> {
    if (frame.lines.isNotEmpty()) {
        return frame.lines.map { (text, score) -> OcrRow(text, score) }
    }
    return frame.text.split('\n').map { OcrRow(it) }
}

/** Reads one engine frame result; `null` when it carries no text at all. */
fun frameCapture(frame: OcrFrameInput): SlotCapture? {
    val rows = frameRows(frame)
    val raw = rows.map { it.text.trimWhitespace() }
        .filter { it.isNotEmpty() }
        .joinToString(OCR_ROW_SEPARATOR)
    if (raw.isEmpty()) return null
    return SlotCapture(raw, cleanOcrRows(rows))
}

/**
 * Collapses per-frame OCR readings into caption chains. A recipe caption stays on
 * screen for many consecutive samples and each sample reads slightly differently,
 * so readings whose rows resemble the chain's rows are chained, then one
 * consolidated card is emitted per chain.
 */
fun collapseOcrReadings(jobs: List<OcrJob>, readings: List<OcrReading?>): CollapseOutcome {
    val snippets = mutableListOf<OcrSnippet>()
    var totalChars = 0
    var card: CaptionChain? = null
    val cards = mutableListOf<CardTrace>()
    val cardOfSlot = arrayOfNulls<Int>(jobs.size)
    jobs.forEachIndexed { slot, job ->
        if (totalChars >= OCR_MAX_CHARS) return@forEachIndexed
        val reading = readings.getOrNull(slot) ?: return@forEachIndexed
        // Planned jobs carry the exact on-screen second from the ffmpeg timeline
        // (or the grid fallback), so no index math happens here.
        val seconds = wholeSeconds(job.seconds)
        val plan = card?.joinPlan(reading)
        val current = card
        if (current != null && plan != null) {
            current.absorb(reading, plan)
        } else {
            totalChars += closeCard(current, snippets, cards)
            cards += CardTrace(seconds)
            card = CaptionChain(seconds).apply { absorb(reading, emptyList()) }
        }
        cardOfSlot[slot] = cards.lastIndex
    }
    closeCard(card, snippets, cards)
    return CollapseOutcome(
        snippets = snippets,
        cardOfSlot = cardOfSlot.toList(),
        cards = cards.map { OcrCardTrace(it.seconds, it.text, it.kept) },
    )
}

/** Applies the frame gate and the temporal collapse to engine frames, as `--clean-ocr` does. */
fun cleanOcrBatch(envelope: JsonObject, defaultStepSeconds: Double): List<OcrSnippet> {
    val frames = envelope["frames"] as? JsonArray ?: return emptyList()
    val jobs = mutableListOf<OcrJob>()
    val readings = mutableListOf<OcrReading?>()
    frames.forEachIndexed { index, element ->
        val frame = element as? JsonObject ?: return@forEachIndexed
        val reading = frameCapture(OcrFrameInput.fromJson(frame))?.cleaned ?: return@forEachIndexed
        val seconds = frame.doubleOrNull("seconds") ?: index * defaultStepSeconds
        jobs += OcrJob("benchmark-frame-${index.toString().padStart(4, '0')}.jpg", seconds, 0)
        readings += reading
    }
    return collapseOcrReadings(jobs, readings).snippets
}

/** Same gate and collapse for frames that are already plain data (the on-device engine). */
fun cleanOcrBatch(frames: List<OcrFrameInput>, defaultStepSeconds: Double): List<OcrSnippet> {
    val jobs = frames.mapIndexed { index, _ ->
        OcrJob("frame-$index", index * defaultStepSeconds, 0)
    }
    return collapseOcrReadings(jobs, frames.map { frameCapture(it)?.cleaned }).snippets
}

/**
 * The `--clean-ocr` command: reads an engine envelope, applies the production gate
 * and collapse, and prints the snippets as serde_json's pretty format (with the
 * trailing newline `println!` adds).
 */
fun cleanOcrEnvelope(json: String): String {
    val value = Json.parseToJsonElement(json)
    val snippets = (value as? JsonObject)?.let { cleanOcrBatch(it, 0.5) } ?: emptyList()
    return formatSnippets(snippets)
}

private data class Settlement(val kept: Boolean, val text: String)

private class CardTrace(val seconds: Long) {
    var text: String = ""
    var kept: Boolean = false
}

/**
 * One chain member's reading of a visual row, filed under the row cluster it
 * corroborates.
 */
private class RowVariant(val member: Int, val row: OcrRow, val key: List<Int>)

/** The same on-screen row as read by different chain members. */
private class RowCluster(val id: Int) {
    val variants = mutableListOf<RowVariant>()

    /** Distinct keys of the most recent variants; held cards repeat one reading. */
    private val recentKeys = mutableListOf<List<Int>>()

    fun push(variant: RowVariant) {
        if (recentKeys.none { it == variant.key }) {
            if (recentKeys.size == OCR_CLUSTER_KEYS) recentKeys.removeAt(0)
            recentKeys += variant.key
        }
        variants += variant
    }

    /** Best similarity between [key] and the cluster's readings when it clears the matching bar. */
    fun matchScore(key: List<Int>): Double? {
        var best: Double? = null
        for (known in recentKeys) {
            val bar = if (minOf(known.size, key.size) < OCR_SHORT_KEY) OCR_ROW_MATCH_SHORT else OCR_ROW_MATCH
            val similarity = keySimilarity(known, key)
            if (similarity >= bar && (best == null || similarity > best)) best = similarity
        }
        return best
    }

    /** The variant most similar to all the others; ties go to the higher score, then the earlier sample. */
    fun medoid(): RowVariant =
        variants[medoidIndex(variants.map { it.key }, variants.map { it.row.score ?: 0.0 })]
}

/**
 * One caption chain: consecutive samples of the same card. Rows are aligned across
 * the members into clusters (top to bottom), which lets a progressively revealed
 * list, a held card with one blurred frame, and a card whose words were glued
 * differently in one sample all stay one card.
 */
private class CaptionChain(val seconds: Long) {
    private val members = mutableListOf<OcrReading>()
    private val clusters = mutableListOf<RowCluster>()
    private var nextClusterId = 0

    private fun positionOf(id: Int): Int? = clusters.indexOfFirst { it.id == id }.takeIf { it >= 0 }

    /**
     * Matches each row of [reading] to the cluster it repeats and decides whether
     * the reading belongs to this chain: most of its text is already here, most of
     * the previous sample's text is in it, or its whole text is near-identical to
     * the previous sample's. Returns the cluster id per row, `null` for unseen rows.
     */
    fun joinPlan(reading: OcrReading): List<Int?>? {
        val keys = reading.rows.map { textKey(it.text) }
        val candidates = mutableListOf<Triple<Double, Int, Int>>()
        keys.forEachIndexed { row, key ->
            clusters.forEachIndexed { position, cluster ->
                cluster.matchScore(key)?.let { similarity -> candidates += Triple(similarity, row, position) }
            }
        }
        candidates.sortByDescending { it.first }
        val plan = arrayOfNulls<Int>(keys.size)
        val taken = BooleanArray(clusters.size)
        for ((_, row, position) in candidates) {
            if (plan[row] == null && !taken[position]) {
                plan[row] = clusters[position].id
                taken[position] = true
            }
        }
        val total = keys.sumOf { it.size }
        val matched = keys.zip(plan).filter { it.second != null }.sumOf { it.first.size }
        val previous = members.size - 1
        if (previous < 0) return null
        var previousTotal = 0
        var previousMatched = 0
        clusters.forEachIndexed { position, cluster ->
            val variant = cluster.variants.lastOrNull()?.takeIf { it.member == previous } ?: return@forEachIndexed
            previousTotal += variant.key.size
            if (taken[position]) previousMatched += variant.key.size
        }
        val mostly = { part: Int, whole: Int ->
            whole >= OCR_JOIN_MIN_CHARS && part * 100 >= whole * OCR_JOIN_CONTAINED_PERCENT
        }
        val joins = mostly(matched, total) ||
            mostly(previousMatched, previousTotal) ||
            keySimilarity(keys.flatten(), readingKey(members[previous])) >= OCR_JOIN_WHOLE
        return if (joins) plan.toList() else null
    }

    /**
     * Adds a reading, filing each row under the cluster [plan] names and opening
     * new clusters for unseen rows right after their upper neighbour (or before
     * their lower one when they come first).
     */
    fun absorb(reading: OcrReading, plan: List<Int?>) {
        val member = members.size
        var cursor: Int? = null
        reading.rows.forEachIndexed { index, row ->
            val variant = RowVariant(member, row, textKey(row.text))
            val known = plan.getOrNull(index)?.let(::positionOf)
            val position = if (known != null) {
                clusters[known].push(variant)
                known
            } else {
                val at = cursor
                    ?: plan.drop(index).firstNotNullOfOrNull { id -> id?.let(::positionOf) }
                    ?: clusters.size
                clusters.add(at, RowCluster(nextClusterId++).apply { push(variant) })
                at
            }
            cursor = position + 1
        }
        members += reading
    }

    /** The member reading most similar to all the others. */
    private fun representative(): OcrReading {
        val keys = members.map(::readingKey)
        val scores = members.map { reading ->
            val scored = reading.rows.mapNotNull { it.score }
            scored.sum() / maxOf(scored.size, 1)
        }
        return members[medoidIndex(keys, scores)]
    }

    /** The chain's most typical reading, shown when the card was dropped. */
    fun typicalReading(): OcrReading = representative()

    /** The rows this chain contributes, or `null` when nothing readable survived. */
    fun emittedRows(): List<String>? =
        if (members.size == 1) standaloneRows(members[0]) else consolidatedRows()

    /**
     * Rows of a chain backed by several samples: a row survives when at least two
     * members read it, and its text is the medoid reading with every token dropped
     * that fewer than two members support. Falls back to the most typical single
     * reading when nothing consolidates.
     */
    fun consolidatedRows(): List<String>? {
        val rows = clusters
            .filter { it.variants.size >= OCR_MIN_SUPPORT }
            .mapNotNull { cluster ->
                val template = cluster.medoid()
                val tokens = template.row.text.splitWhitespace()
                val kept = tokens.filterIndexed { index, _ ->
                    cluster.variants.count { tokenSupported(tokens, index, it.row) } >= OCR_MIN_SUPPORT
                }
                val text = kept.joinToString(" ")
                text.takeIf { alphanumericCount(it) >= OCR_ROW_MIN_ALNUM }
            }
        if (rows.isNotEmpty() && readingIsUseful(rows.joinToString(" "))) return rows
        return standaloneRows(representative())
    }
}

/** Emits the pending chain as one snippet; a dropped card still reports its typical reading. */
private fun emitCard(card: CaptionChain?, snippets: MutableList<OcrSnippet>): Settlement? {
    if (card == null) return null
    val rows = card.emittedRows() ?: return Settlement(false, card.typicalReading().display())
    val text = withoutRepeatedRows(rows).joinToString(OCR_ROW_SEPARATOR)
    snippets += OcrSnippet(card.seconds, text)
    return Settlement(true, text)
}

/** Emits the pending chain, records its outcome on the newest trace, and counts its characters. */
private fun closeCard(card: CaptionChain?, snippets: MutableList<OcrSnippet>, cards: MutableList<CardTrace>): Int {
    val settlement = emitCard(card, snippets) ?: return 0
    cards.lastOrNull()?.apply {
        kept = settlement.kept
        text = settlement.text
    }
    return if (settlement.kept) settlement.text.codePointCount() else 0
}

/** Rows of a reading nobody corroborated; rows the engine was unsure of are dropped. */
private fun standaloneRows(reading: OcrReading): List<String>? {
    val rows = reading.rows
        .filter { it.score == null || it.score >= OCR_LOW_ROW_SCORE }
        .map { it.text }
    return if (standaloneReadingIsStrong(rows.joinToString(" "))) rows else null
}

/**
 * Drops a row whose letters are wholly inside another row of the same card
 * (`KENWOOD` beside `KENWOOD with`, or a row read twice); rows shorter than five
 * letters are never dropped, since `salt` inside `sea salt` may be its own line.
 */
internal fun withoutRepeatedRows(rows: List<String>): List<String> {
    val keys = rows.map(::textKey)
    fun repeated(index: Int): Boolean {
        val key = keys[index]
        if (key.size < OCR_REPEAT_MIN_KEY) return false
        return keys.withIndex().any { (other, longer) ->
            other != index &&
                (longer.size > key.size || (longer.size == key.size && other < index)) &&
                longer.containsSlice(key)
        }
    }
    return rows.filterIndexed { index, _ -> !repeated(index) }
}

/** Lower-case letters and digits of a text, with every space, mark, and punctuation removed. */
internal fun textKey(text: String): List<Int> {
    val key = mutableListOf<Int>()
    text.forEachCodePoint { codePoint ->
        if (isAlphanumeric(codePoint)) lowercaseCodePoint(codePoint).forEachCodePoint { key += it }
    }
    return key
}

private fun readingKey(reading: OcrReading): List<Int> = reading.rows.flatMap { textKey(it.text) }

/** Levenshtein distance between two character strings. */
internal fun editDistance(left: List<Int>, right: List<Int>): Int {
    var previous = IntArray(right.size + 1) { it }
    var current = IntArray(right.size + 1)
    for ((row, a) in left.withIndex()) {
        current[0] = row + 1
        for ((column, b) in right.withIndex()) {
            val substitution = previous[column] + if (a == b) 0 else 1
            current[column + 1] = minOf(substitution, previous[column + 1] + 1, current[column] + 1)
        }
        val swap = previous
        previous = current
        current = swap
    }
    return previous[right.size]
}

/** `1 - edits / longer length`: 1.0 for identical keys, 0.0 for nothing shared. */
internal fun keySimilarity(left: List<Int>, right: List<Int>): Double {
    val longest = maxOf(left.size, right.size)
    if (longest == 0) return 1.0
    return 1.0 - editDistance(left, right).toDouble() / longest
}

/**
 * Smallest edit distance between [needle] and any substring of [haystack]
 * (Sellers' approximate matching: the match may start and end anywhere).
 */
private fun bestSubstringDistance(needle: List<Int>, haystack: List<Int>): Int {
    var column = IntArray(needle.size + 1) { it }
    var best = column[needle.size]
    for (character in haystack) {
        var diagonal = column[0]
        column[0] = 0
        for (index in 1..needle.size) {
            val above = column[index]
            column[index] = minOf(
                diagonal + if (needle[index - 1] == character) 0 else 1,
                above + 1,
                column[index - 1] + 1,
            )
            diagonal = above
        }
        best = minOf(best, column[needle.size])
    }
    return best
}

/** Edits tolerated when matching a word of [length] letters: none up to four, then one per four. */
private fun wordEditBudget(length: Int): Int = if (length <= 0) 0 else (length - 1) / 4

/** One word as exact text, keeping the punctuation that carries meaning inside quantities. */
private fun wordKey(word: String): String {
    val key = mutableListOf<Int>()
    word.forEachCodePoint { codePoint ->
        if (isAlphanumeric(codePoint) || codePoint in WORD_KEY_PUNCTUATION) {
            lowercaseCodePoint(codePoint).forEachCodePoint { key += it }
        }
    }
    var start = 0
    var end = key.size
    while (start < end && !isAlphanumeric(key[start])) start++
    while (end > start && !isAlphanumeric(key[end - 1])) end--
    return key.subList(start, end).codePointString()
}

private val WORD_KEY_PUNCTUATION = setOf('/'.code, '-'.code, '.'.code, ':'.code, '%'.code, '°'.code)

private fun wordsClose(left: String, right: String): Boolean {
    if (left == right) return true
    val a = left.codePointList()
    val b = right.codePointList()
    val longest = maxOf(a.size, b.size)
    return longest >= 4 && editDistance(a, b) <= wordEditBudget(longest)
}

/**
 * Whether [other] backs up the token at [index] of a template row. A word counts
 * when it occurs in the other row within a small edit budget, wherever the row's
 * spacing falls (`MisoProtain` backs both `Miso` and `Protein`). A bare number is
 * judged together with its neighbour, so a misread quantity never rides on its
 * unit's votes.
 */
private fun tokenSupported(tokens: List<String>, index: Int, other: OcrRow): Boolean {
    val words = other.text.splitWhitespace().map(::wordKey)
    val wanted = wordKey(tokens[index])
    if (!wanted.anyCodePoint(::isAlphabetic)) {
        val neighbour: String
        val offset: Int
        if (index + 1 < tokens.size) {
            neighbour = wordKey(tokens[index + 1])
            offset = 1
        } else if (index > 0) {
            neighbour = wordKey(tokens[index - 1])
            offset = -1
        } else {
            return wanted in words
        }
        return words.withIndex().any { (position, word) ->
            word == wanted &&
                position + offset in words.indices &&
                wordsClose(neighbour, words[position + offset])
        }
    }
    val key = textKey(tokens[index])
    if (key.size < 4 || tokens[index].any { it in '0'..'9' }) return wanted in words
    val haystack = words.flatMap { word -> word.codePointList().filter(::isAlphanumeric) }
    return bestSubstringDistance(key, haystack) <= wordEditBudget(key.size)
}

/**
 * Index of the item whose summed similarity to all the others is highest. Items
 * with identical keys count once with a weight, so a card held for dozens of
 * samples costs a handful of comparisons.
 */
private fun medoidIndex(keys: List<List<Int>>, scores: List<Double>): Int {
    class Group(val key: List<Int>, var weight: Int, var best: Int)

    val groups = mutableListOf<Group>()
    keys.forEachIndexed { index, key ->
        val group = groups.firstOrNull { it.key == key }
        if (group == null) {
            groups += Group(key, 1, index)
        } else {
            group.weight++
            if (scores[index] > scores[group.best]) group.best = index
        }
    }
    val compared = groups.sortedByDescending { it.weight }.take(OCR_MEDOID_GROUPS)
    var best: Triple<Double, Double, Int>? = null
    for (group in compared) {
        val typical = compared.sumOf { other ->
            if (group === other) {
                (group.weight - 1).toDouble()
            } else {
                other.weight * keySimilarity(group.key, other.key)
            }
        }
        val candidate = Triple(typical, scores[group.best], group.best)
        val current = best
        val better = current == null ||
            typical > current.first ||
            (typical == current.first &&
                (candidate.second > current.second ||
                    (candidate.second == current.second && candidate.third < current.third)))
        if (better) best = candidate
    }
    return best?.third ?: 0
}

private fun wholeSeconds(seconds: Double): Long = when {
    seconds.isNaN() || seconds <= 0.0 -> 0
    else -> seconds.roundToLong()
}

private fun formatSnippets(snippets: List<OcrSnippet>): String {
    if (snippets.isEmpty()) return "[]\n"
    val builder = StringBuilder()
    builder.append("[\n")
    snippets.forEachIndexed { index, snippet ->
        if (index > 0) builder.append(",\n")
        builder.append("  {\n")
        builder.append("    \"timestamp_seconds\": ").append(snippet.timestampSeconds).append(",\n")
        builder.append("    \"text\": ")
        appendJsonString(builder, snippet.text)
        builder.append("\n  }")
    }
    builder.append("\n]\n")
    return builder.toString()
}

/** serde_json's escaping: quotes, backslashes and control characters, nothing else. */
private fun appendJsonString(builder: StringBuilder, value: String) {
    builder.append('"')
    for (char in value) {
        when (char) {
            '"' -> builder.append("\\\"")
            '\\' -> builder.append("\\\\")
            '\b' -> builder.append("\\b")
            '\u000C' -> builder.append("\\f")
            '\n' -> builder.append("\\n")
            '\r' -> builder.append("\\r")
            '\t' -> builder.append("\\t")
            else -> if (char < ' ') {
                builder.append("\\u").append(char.code.toString(16).padStart(4, '0'))
            } else {
                builder.append(char)
            }
        }
    }
    builder.append('"')
}

private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.doubleOrNull(key: String): Double? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()

private fun JsonObject.booleanOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
