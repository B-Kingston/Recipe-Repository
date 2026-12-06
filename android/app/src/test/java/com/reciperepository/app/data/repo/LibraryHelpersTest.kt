package com.reciperepository.app.data.repo

import com.reciperepository.app.data.libraryCard
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalKotest::class)
class LibraryHelpersTest {

    @Test
    fun golden_library_helpers_match_the_server_and_never_break_on_arbitrary_text(): Unit = runBlocking {
        assertEquals("35 min", totalTime(15, 20))
        assertEquals("1 h 10 min", totalTime(15, 55))
        assertEquals("2 h", totalTime(null, 120))
        assertEquals("", totalTime(null, null))
        assertEquals("", totalTime(-5, 0))

        assertEquals("Pad thai", cleanPlateName("  Pad   thai "))
        assertEquals("", cleanPlateName("Soft wholemeal roti"))
        assertEquals("", cleanPlateName("Supercalifragilistic"))
        assertEquals("C", plateInitial("chicken adobo"))
        assertEquals("É", plateInitial("  \u201céclairs\u201d"))
        assertEquals("1", plateInitial("10-minute soup"))
        assertEquals("", plateInitial("--"))

        val filed = fileAToZ(
            listOf(
                libraryCard("chicken adobo"),
                libraryCard("Banana bread"),
                libraryCard("10-minute soup"),
                libraryCard("Charred corn"),
                libraryCard("Éclairs"),
            ),
        )
        assertEquals(
            listOf("10-minute soup", "Éclairs", "Banana bread", "Charred corn", "chicken adobo"),
            filed.map { it.title },
        )

        val stamped = stampAdded(
            listOf(
                "Dal" to "2026-10-15T09:05:00+00:00",
                "Pho" to "2026-10-15T22:11:00+00:00",
                "Ragu" to "2026-10-16T08:00:00+00:00",
                "Old" to "not a time",
            ).map { (title, created) -> libraryCard(title, createdAt = created) },
        )
        assertEquals(
            listOf("15 Oct 2026, 09:05", "15 Oct 2026, 22:11", "16 Oct 2026", ""),
            stamped.map { it.added },
        )
        assertEquals("15 Oct 2026, 22:05", displayTimestamp("2026-10-16T08:05:00+10:00"))
        assertEquals("not a date", displayTimestamp("not a date"))

        checkAll(PropTestConfig(iterations = 300), Arb.string()) { raw ->
            val plate = cleanPlateName(raw)
            assertTrue(plate.isEmpty() || codePointLength(plate) <= PLATE_NAME_MAX)
            assertTrue(plate.isEmpty() || plate.split(' ').size <= 2)
            assertEquals(plate, cleanPlateName(plate))

            val squashed = squash(raw)
            assertTrue(squashed == squash(squashed))
            assertTrue(squashed.none { it == '\n' || it == '\t' })
            assertTrue(!squashed.contains("http://") && !squashed.contains("https://"))

            val clipped = clip(raw, 12)
            assertTrue(codePointLength(clipped) <= 12)
            assertEquals(clipped, clip(clipped, 12))
            assertTrue(codePointLength(raw) <= 12 || clipped.endsWith("…"))
        }
    }
}
