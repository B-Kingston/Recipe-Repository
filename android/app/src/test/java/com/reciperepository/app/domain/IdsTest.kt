package com.reciperepository.app.domain

import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.time.Instant
import kotlin.math.sign
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class IdsTest {

    /** Text order must equal time order, since the database compares stamps as text. */
    @Test
    fun stampsSortChronologicallyAsText() = runTest {
        val range = Arb.long(0L, 4_102_444_800_000_000L) // 1970 to 2100, in microseconds
        checkAll(range, range) { a, b ->
            val first = Instant.EPOCH.plusNanos(a * 1_000)
            val second = Instant.EPOCH.plusNanos(b * 1_000)
            assertEquals(first.compareTo(second).sign, stamp(first).compareTo(stamp(second)).sign)
            assertEquals(first, Instant.parse(stamp(first)))
        }
    }
}
