package com.reciperepository.app.data.repo

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One library ticket: the fields the A-to-Z library renders. */
data class LibraryCard(
    val id: String,
    val title: String,
    val description: String,
    val servings: Long?,
    val prepMinutes: Long?,
    val cookMinutes: Long?,
    /** The bare image file name, or null without a dish photo. */
    val thumbnailPath: String?,
    val folder: String,
    val cuisine: String,
    val createdAt: String,
    val updatedAt: String,
    /** The ingredient lines printed on the ticket, in recipe order. */
    val ingredients: List<Block>,
    /** The UTC date the recipe was added, filled by [stampAdded]. */
    val added: String = "",
) {
    /** "Serves 4", or empty when the recipe has no serving count. */
    val serves: String
        get() = when {
            servings != null && servings > 0 -> "Serves $servings"
            else -> ""
        }

    /** Prep plus cook time, such as "35 min" or "1 h 10 min". */
    val totalTime: String
        get() = formatTotalTime(prepMinutes, cookMinutes)

    /** Ingredient lists longer than this print in two columns. */
    val packed: Boolean
        get() = ingredients.size > TICKET_COLUMNS_AFTER

    /** How many ingredients a phone-sized ticket leaves out behind its "…". */
    val phoneHidden: Int
        get() = (ingredients.size - TICKET_PHONE_ITEMS).coerceAtLeast(0)
}

/** Ingredient lists longer than this print in two columns. */
const val TICKET_COLUMNS_AFTER: Int = 8

/** A phone-sized ticket shows this many ingredients. */
const val TICKET_PHONE_ITEMS: Int = 6

/** Prep plus cook time, such as "35 min" or "1 h 10 min"; empty when neither is set. */
fun totalTime(prepMinutes: Long?, cookMinutes: Long?): String =
    formatTotalTime(prepMinutes, cookMinutes)

private fun formatTotalTime(prepMinutes: Long?, cookMinutes: Long?): String {
    val minutes = (prepMinutes ?: 0).coerceAtLeast(0) + (cookMinutes ?: 0).coerceAtLeast(0)
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        minutes == 0L -> ""
        hours == 0L -> "$rest min"
        rest == 0L -> "$hours h"
        else -> "$hours h $rest min"
    }
}

/** The title's first letter or digit, upper-cased; empty when it has neither. */
fun plateInitial(title: String): String =
    title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: ""

/** The letter a title is filed under: A-Z, or '#' for anything else. */
fun fileLetter(title: String): Char {
    val first = title.firstOrNull { it.isLetterOrDigit() } ?: return '#'
    return if (first in 'A'..'Z' || first in 'a'..'z') first.uppercaseChar() else '#'
}

/** The order the library files a title in: by letter, then title. */
fun aToZKey(title: String): Pair<Char, String> = Pair(fileLetter(title), title.lowercase())

/** Files the library A to Z. */
fun fileAToZ(cards: List<LibraryCard>): List<LibraryCard> =
    cards.sortedWith(
        compareBy<LibraryCard>({ fileLetter(it.title) }, { it.title.lowercase() }),
    )

private val DAY_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
private val DAY_TIME_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH)

/**
 * Stamps each ticket with the UTC date its recipe was added, e.g.
 * "15 Oct 2026", adding the time when another ticket shares that date.
 */
fun stampAdded(cards: List<LibraryCard>): List<LibraryCard> {
    val times = cards.map { utcTime(it.createdAt) }
    val perDay = times.filterNotNull().groupingBy { it.toLocalDate() }.eachCount()
    return cards.mapIndexed { index, card ->
        val time = times[index]
        card.copy(
            added = when {
                time == null -> ""
                perDay.getValue(time.toLocalDate()) > 1 -> time.format(DAY_TIME_FORMAT)
                else -> time.format(DAY_FORMAT)
            },
        )
    }
}

/** A stored RFC 3339 timestamp as a short UTC date, e.g. "15 Oct 2026, 22:11". */
fun displayTimestamp(stored: String): String =
    utcTime(stored)?.format(DAY_TIME_FORMAT) ?: stored

private fun utcTime(stored: String): OffsetDateTime? =
    runCatching { OffsetDateTime.parse(stored) }
        .getOrNull()
        ?.withOffsetSameInstant(ZoneOffset.UTC)

/**
 * Rust's `str::trim()`: Unicode White_Space at both ends.
 * TODO(merge): domain.text.trim.
 */
internal fun trimUnicode(text: String): String = text.trim { it.isWhitespace() }

/** Character count in Unicode code points, as Rust's `chars().count()`. */
// TODO(merge): domain.text.charCount.
internal fun charCount(text: String): Int = text.codePointCount(0, text.length)
