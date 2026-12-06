package com.reciperepository.app.domain

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.UUID

/** A new RFC 4122 random identifier, as the server stores its IDs. */
fun newId(): String = UUID.randomUUID().toString()

/**
 * Always six fraction digits: stamps are compared and sorted as text (draft expiry,
 * ORDER BY created_at), which is only chronological when every stamp has the same width.
 * `Instant.toString()` drops a zero fraction, so `…:47Z` would sort after `…:47.5Z`.
 */
private val STAMP: DateTimeFormatter = DateTimeFormatterBuilder().appendInstant(6).toFormatter()

/** [instant] as a fixed-width RFC 3339 UTC stamp, e.g. `2026-12-06T07:15:02.120000Z`. */
fun stamp(instant: Instant = Instant.now()): String = STAMP.format(instant)
