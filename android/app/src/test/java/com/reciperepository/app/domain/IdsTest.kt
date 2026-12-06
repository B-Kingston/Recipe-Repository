package com.reciperepository.app.domain

import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdsTest {

    @Test
    fun newIdIsARandomUuid() {
        val id = newId()
        assertEquals(id, UUID.fromString(id).toString())
        assertNotEquals(id, newId())
    }

    @Test
    fun stampIsAnRfc3339Instant() {
        val stamp = stamp()
        assertEquals(stamp, Instant.parse(stamp).toString())
        assertTrue(stamp.endsWith("Z"))
    }
}
