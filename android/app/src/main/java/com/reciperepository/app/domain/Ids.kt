package com.reciperepository.app.domain

import java.time.Instant
import java.util.UUID

/** A new RFC 4122 random identifier, as the server stores its IDs. */
fun newId(): String = UUID.randomUUID().toString()

/** The current time as an RFC 3339 / ISO-8601 instant, as the server stores it. */
fun stamp(): String = Instant.now().toString()
