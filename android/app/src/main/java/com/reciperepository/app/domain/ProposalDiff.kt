package com.reciperepository.app.domain

import kotlinx.serialization.encodeToString

/*
 * What the chat drawer shows for a proposed change: the model's label, a summary
 * of what differs, and word-level diffs of the edited items. Port of the view
 * half of src/chat.rs.
 */

/** How a run of words relates to the recipe the chat started from. */
enum class DiffKind(val wire: String) {
    Same("same"),
    Insert("ins"),
    Delete("del"),
}

/** A run of words that stayed, were inserted, or were deleted. */
data class Segment(val kind: DiffKind, val text: String)

enum class ItemKind(val wire: String) {
    Added("added"),
    Removed("removed"),
    Changed("changed"),
    Moved("moved"),
}

/** One added, removed, changed, or moved ingredient or step. */
data class ItemChange(
    val kind: ItemKind,
    /** "Step 3" for steps (the old number when removed); empty for ingredients. */
    val place: String,
    /** The text with the changed words marked. */
    val words: List<Segment>,
    /** A step's ingredient lines, marked the same way; empty when they did not change. */
    val uses: List<Segment>,
    /** "was step 5" when the item also moved. */
    val movedFrom: String,
)

/** One changed detail, e.g. Servings 4 → 6. */
data class DetailChange(val name: String, val before: String, val after: String)

/** A proposed change as the drawer lists it: only what differs. */
data class ProposalView(
    val details: List<DetailChange>,
    val ingredients: List<ItemChange>,
    val steps: List<ItemChange>,
    /** e.g. "2 ingredients · 1 step"; what the change touches, in a line. */
    val summary: String,
    /** The recipe changed after the chat read it, so Accept would refuse. */
    val stale: Boolean,
)

/** Most sources an answer keeps, and the longest title and URL kept. */
const val MAX_SOURCES = 8
private const val MAX_SOURCE_TITLE_CHARS = 160
private const val MAX_SOURCE_URL_CHARS = 600

// Port of src/chat.rs::sources_json
/**
 * The sources an answer stores, as JSON ("" for none): only web links (the pills render
 * them as hrefs, so never another scheme), each once, with a bounded title falling back
 * to the URL itself.
 */
fun sourcesJson(sources: List<Source>): String {
    val kept = ArrayList<Source>()
    for (source in sources) {
        val url = source.url.trimUnicode()
        val web = url.startsWith("https://") || url.startsWith("http://")
        if (!web || url.length > MAX_SOURCE_URL_CHARS || kept.any { it.url == url }) {
            continue
        }
        val title = clip(source.title.trimUnicode(), MAX_SOURCE_TITLE_CHARS)
        kept.add(Source(title = title.ifEmpty { url }, url = url))
        if (kept.size == MAX_SOURCES) {
            break
        }
    }
    return if (kept.isEmpty()) "" else AppJson.encodeToString(kept)
}

private const val MAX_PROPOSAL_ITEMS = 200
private const val MAX_PROPOSAL_TEXT_CHARS = 4_000

// Port of src/chat.rs::valid_proposal
/**
 * Whether a proposal can be stored: a title, named ingredients, worded steps, sane
 * numbers and sizes, every `from` naming a distinct item of the recipe the chat saw, and
 * some change the cook would see.
 */
fun validProposal(before: RecipeSnapshot, proposal: RecipeProposal): Boolean {
    fun fits(text: String): Boolean = text.charCount() <= MAX_PROPOSAL_TEXT_CHARS
    fun distinct(froms: List<Int?>, length: Int): Boolean {
        val seen = HashSet<Int>()
        return froms.filterNotNull().all { it in 0 until length && seen.add(it) }
    }
    val numbers = listOf(proposal.servings, proposal.prepMinutes, proposal.cookMinutes)
    return proposal.title.trimUnicode().isNotEmpty() &&
        fits(proposal.title) &&
        fits(proposal.description) &&
        numbers.all { it == null || it in 0..100_000L } &&
        proposal.ingredients.size <= MAX_PROPOSAL_ITEMS &&
        proposal.steps.size <= MAX_PROPOSAL_ITEMS &&
        proposal.ingredients.all {
            it.name.trimUnicode().isNotEmpty() && fits(it.name) && fits(it.quantity) && fits(it.unit)
        } &&
        proposal.steps.all {
            it.text.trimUnicode().isNotEmpty() && fits(it.text) &&
                it.ingredients.size <= MAX_PROPOSAL_ITEMS && it.ingredients.all(::fits)
        } &&
        distinct(proposal.ingredients.map { it.from }, before.ingredients.size) &&
        distinct(proposal.steps.map { it.from }, before.steps.size) &&
        proposal.changes(before)
}

private const val MAX_LABEL_WORDS = 3
private const val MAX_LABEL_CHARS = 24

// Port of src/chat.rs::model_label
/** The model's name for a change, tidied: one to three words, sentence case, no full stop. */
fun modelLabel(raw: String): String {
    val words = raw.trimUnicode().trimEnd('.', '!').splitWhitespace()
    val label = words.joinToString(" ")
    if (words.isEmpty() || words.size > MAX_LABEL_WORDS || label.charCount() > MAX_LABEL_CHARS) {
        return ""
    }
    return sentenceCase(label)
}

// Port of src/chat.rs::sentence_case
/** [text] with its first character upper-cased. */
private fun sentenceCase(text: String): String {
    if (text.isEmpty()) {
        return text
    }
    val first = text.codePointAt(0)
    val size = Character.charCount(first)
    return text.substring(0, size).uppercase() + text.substring(size)
}

// Port of src/chat.rs::change_summary
/** A short name for what differs between two versions of a recipe, for when the model gave no usable label. */
fun changeSummary(before: RecipeSnapshot, after: RecipeSnapshot): String {
    val parts = mutableListOf<String>()
    if (before.title != after.title) {
        parts.add("title")
    } else if (before.description != after.description) {
        parts.add("description")
    }
    if (before.servings != after.servings) {
        parts.add("servings")
    }
    if (before.prepMinutes != after.prepMinutes || before.cookMinutes != after.cookMinutes) {
        parts.add("timing")
    }
    if (before.ingredients != after.ingredients) {
        parts.add("ingredients")
    }
    if (before.steps != after.steps) {
        parts.add("method")
    }
    val summary = when (parts.size) {
        0 -> return "Recipe saved"
        1 -> "${parts[0]} changed"
        2 -> "${parts[0]} and ${parts[1]} changed"
        else -> "recipe changed"
    }
    return sentenceCase(summary)
}

// Port of src/chat.rs::divider_label
/** The divider's label: the model's own name for the change when it gave a usable one, else a summary. */
fun dividerLabel(modelLabelText: String, before: RecipeSnapshot, after: RecipeSnapshot): String {
    val label = modelLabel(modelLabelText)
    return label.ifEmpty { changeSummary(before, after) }
}

/** Past this many words a side, a change is shown as old text then new text rather than word by word. */
private const val MAX_DIFF_WORDS = 400

// Port of src/chat.rs::diff_tokens
/**
 * Each item of [old] and [new] marked kept, deleted, or inserted by a longest-common-
 * subsequence diff, deletions before the insertions that replace them. Past
 * [MAX_DIFF_WORDS] a side, everything old is deleted and everything new inserted.
 */
fun diffTokens(old: List<String>, new: List<String>): List<DiffToken> {
    val tokens = ArrayList<DiffToken>()
    if (old.size > MAX_DIFF_WORDS || new.size > MAX_DIFF_WORDS) {
        old.forEach { tokens.add(DiffToken(DiffKind.Delete, it)) }
        new.forEach { tokens.add(DiffToken(DiffKind.Insert, it)) }
        return tokens
    }
    // lengths[i][j]: the longest common run of old[i..] and new[j..].
    val lengths = Array(old.size + 1) { IntArray(new.size + 1) }
    for (i in old.indices.reversed()) {
        for (j in new.indices.reversed()) {
            lengths[i][j] = if (old[i] == new[j]) {
                lengths[i + 1][j + 1] + 1
            } else {
                maxOf(lengths[i + 1][j], lengths[i][j + 1])
            }
        }
    }
    var i = 0
    var j = 0
    while (i < old.size || j < new.size) {
        if (i < old.size && j < new.size && old[i] == new[j]) {
            tokens.add(DiffToken(DiffKind.Same, old[i]))
            i++
            j++
        } else if (i < old.size && (j == new.size || lengths[i + 1][j] >= lengths[i][j + 1])) {
            tokens.add(DiffToken(DiffKind.Delete, old[i]))
            i++
        } else {
            tokens.add(DiffToken(DiffKind.Insert, new[j]))
            j++
        }
    }
    return tokens
}

/** One token of a diff: which side it belongs to and its text. */
data class DiffToken(val kind: DiffKind, val text: String)

// Port of src/chat.rs::word_diff
/** The words of [before] and [after] marked as kept, deleted, or inserted, neighbours of a kind joined. */
fun wordDiff(before: String, after: String): List<Segment> {
    val tokens = diffTokens(before.splitWhitespace(), after.splitWhitespace())
    val runs = ArrayList<Segment>()
    for (token in tokens) {
        val last = runs.lastOrNull()
        if (last != null && last.kind == token.kind) {
            runs[runs.lastIndex] = last.copy(text = last.text + " " + token.text)
        } else {
            runs.add(Segment(token.kind, token.text))
        }
    }
    return runs
}

/** A step's ingredient lines, each marked kept, deleted, or inserted; empty when the lines are the same. */
private fun usesDiff(before: List<String>, after: List<String>): List<Segment> {
    if (before == after) {
        return emptyList()
    }
    return diffTokens(before, after).map { Segment(it.kind, it.text) }
}

private fun ingredientLine(name: String, quantity: String, unit: String, optional: Boolean): String {
    val line = listOf(quantity, unit, name)
        .map { it.trimUnicode() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
    return if (optional) "$line (optional)" else line
}

/**
 * The positions (into [froms]) of the kept items that keep their order: the longest
 * increasing run of origins. Every other kept item moved.
 */
private fun inOrder(froms: List<Int?>): Set<Int> {
    val kept = froms.mapIndexedNotNull { at, from -> from?.let { at to it } }
    val best = ArrayList<Pair<Int, Int?>>(kept.size)
    for (k in kept.indices) {
        var entry: Pair<Int, Int?> = 1 to null
        for (p in 0 until k) {
            if (kept[p].second < kept[k].second && best[p].first + 1 > entry.first) {
                entry = (best[p].first + 1) to p
            }
        }
        best.add(entry)
    }
    val ordered = HashSet<Int>()
    // On a tie the run ending latest wins, so the item that jumped furthest forward
    // is the one shown as moved.
    var last = -1
    for (k in best.indices.reversed()) {
        if (last < 0 || best[k].first > best[last].first) {
            last = k
        }
    }
    var at: Int? = last.takeIf { it >= 0 }
    while (at != null) {
        ordered.add(kept[at].first)
        at = best[at].second
    }
    return ordered
}

private fun <T> sectionChanges(
    before: List<T>,
    after: List<Pair<Int?, T>>,
    numbered: String?,
    text: (T) -> String,
    uses: (T, T) -> List<Segment>,
): List<ItemChange> {
    val froms = after.map { it.first }
    val ordered = inOrder(froms)
    val kept = froms.filterNotNull().toSet()
    fun place(number: Int): String = numbered?.let { "$it $number" } ?: ""
    fun removedPlace(number: Int): String = numbered?.let { "Was ${it.lowercase()} $number" } ?: ""
    val removed = (before.indices).filter { it !in kept }
    var removedIndex = 0
    val changes = ArrayList<ItemChange>()
    for ((at, pair) in after.withIndex()) {
        val (from, item) = pair
        // Removed items that sat before this one's origin go first; only items still
        // in order say where that is.
        if (from != null && at in ordered) {
            while (removedIndex < removed.size && removed[removedIndex] < from) {
                val gone = removed[removedIndex++]
                changes.add(removedChange(removedPlace(gone + 1), text(before[gone])))
            }
        }
        if (from == null) {
            changes.add(
                ItemChange(
                    kind = ItemKind.Added,
                    place = place(at + 1),
                    words = listOf(Segment(DiffKind.Insert, text(item))),
                    uses = emptyList(),
                    movedFrom = "",
                ),
            )
            continue
        }
        val original = before[from]
        val moved = at !in ordered
        if (original == item && !moved) {
            continue
        }
        val edited = original != item
        changes.add(
            ItemChange(
                kind = if (edited) ItemKind.Changed else ItemKind.Moved,
                place = place(at + 1),
                words = if (edited) {
                    wordDiff(text(original), text(item))
                } else {
                    listOf(Segment(DiffKind.Same, text(item)))
                },
                uses = uses(original, item),
                movedFrom = if (moved) {
                    numbered?.let { "was ${it.lowercase()} ${from + 1}" } ?: "moved"
                } else {
                    ""
                },
            ),
        )
    }
    while (removedIndex < removed.size) {
        val gone = removed[removedIndex++]
        changes.add(removedChange(removedPlace(gone + 1), text(before[gone])))
    }
    return changes
}

private fun removedChange(place: String, text: String): ItemChange = ItemChange(
    kind = ItemKind.Removed,
    place = place,
    words = listOf(Segment(DiffKind.Delete, text)),
    uses = emptyList(),
    movedFrom = "",
)

private fun minutes(value: Long?): String = value?.let { "$it min" } ?: "none"

// Port of src/chat.rs::proposal_view
/** Lists what a proposal changes, for the drawer. */
fun proposalView(proposal: ChatProposal, stale: Boolean): ProposalView {
    val before = proposal.before
    val after = proposal.after
    val details = ArrayList<DetailChange>()
    if (before.title != after.title.trimUnicode()) {
        details.add(DetailChange("Title", before.title, after.title.trimUnicode()))
    }
    if (before.description.trimUnicode() != after.description.trimUnicode()) {
        fun shown(text: String): String = text.trimUnicode().ifEmpty { "none" }
        details.add(DetailChange("Description", shown(before.description), shown(after.description)))
    }
    if (before.servings != after.servings) {
        fun serves(value: Long?): String = value?.toString() ?: "none"
        details.add(DetailChange("Servings", serves(before.servings), serves(after.servings)))
    }
    if (before.prepMinutes != after.prepMinutes) {
        details.add(DetailChange("Prep", minutes(before.prepMinutes), minutes(after.prepMinutes)))
    }
    if (before.cookMinutes != after.cookMinutes) {
        details.add(DetailChange("Cook", minutes(before.cookMinutes), minutes(after.cookMinutes)))
    }
    val snapshot = after.snapshot()
    val ingredients = sectionChanges(
        before.ingredients,
        after.ingredients.map { it.from }.zip(snapshot.ingredients),
        numbered = null,
        text = { ingredientLine(it.name, it.quantity, it.unit, it.optional) },
        uses = { _, _ -> emptyList() },
    )
    val steps = sectionChanges(
        before.steps,
        after.steps.map { it.from }.zip(snapshot.steps),
        numbered = "Step",
        text = { it.text },
        uses = { old, new -> usesDiff(old.ingredients, new.ingredients) },
    )
    val parts = mutableListOf<String>()
    if (details.isNotEmpty()) {
        parts.add(plural(details.size, "detail", "details"))
    }
    if (ingredients.isNotEmpty()) {
        parts.add(plural(ingredients.size, "ingredient", "ingredients"))
    }
    if (steps.isNotEmpty()) {
        parts.add(plural(steps.size, "step", "steps"))
    }
    return ProposalView(details, ingredients, steps, parts.joinToString(" · "), stale)
}

/** "1 step", "3 steps". */
private fun plural(count: Int, one: String, many: String): String = "$count ${if (count == 1) one else many}"

// Port of src/chat.rs::clip
/** [text] cut to at most [max] characters; a cut text ends in "…". */
fun clip(text: String, max: Int): String {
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
