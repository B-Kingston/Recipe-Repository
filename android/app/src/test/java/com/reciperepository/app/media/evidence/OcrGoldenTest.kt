package com.reciperepository.app.media.evidence

import com.reciperepository.app.domain.splitWhitespace
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bench fixtures are the server's tuned OCR behaviour: identical inputs must
 * produce the server's exact snippets, in order, with the same timestamps. The
 * expected JSON files were produced by the reference binary's `--clean-ocr`.
 */
class OcrGoldenTest {
    private fun resource(name: String): String =
        checkNotNull(javaClass.getResource("/ocr/$name")) { "missing test resource $name" }.readText()

    @Test
    fun every_bench_envelope_matches_the_servers_clean_ocr_output() {
        val fixtures = listOf(
            "miso-reel-contract-a",
            "rice-reel-contract-a",
            "run-paddle-output",
            "run2-paddle-output-e2e",
            "dznq-live-paddle-output",
        )
        for (fixture in fixtures) {
            assertEquals(fixture, resource("$fixture.expected.json"), cleanOcrEnvelope(resource("$fixture.json")))
        }
    }

    @Test
    fun engine_frames_keep_the_servers_card_semantics() {
        val envelope = Json.parseToJsonElement(resource("run-paddle-output.json")).jsonObject
        val expected = listOf(
            "Place 6 tomatoes in a lightly oiled pan",
            "Place 6 tomatoes in a lightly oiled pan",
            "Add a diced onion in the middle",
            "Add a diced onion in the middle",
            "Cook on low for 10 minutes",
            "Cook on low for 10 minutes",
            "Mash everything very well",
            "Mash everything very well",
            "Add 1 tbsp paprika and mix",
            "Add 1 tbsp paprika and mix",
            "Skewer the meat for the grill",
            "Skewer the meat for the grill",
            "Serve with sauce you like",
            "Serve with sauce you like",
            "2 cups cooked basmati rice",
            "2 cups cooked basmati rice",
        )
        val frames = envelope["frames"] as JsonArray
        assertEquals(expected.size, frames.size)
        frames.forEachIndexed { index, element ->
            val cleaned = frameCapture(ocrFrameFromJson(element.jsonObject))?.cleaned?.plain()
            assertEquals("frame $index", expected[index], cleaned)
        }

        // Newline text is the fallback contract; a skipped frame has no capture.
        assertEquals(
            "Add 2 tbsp oil / Cook on low",
            frameCapture(textFrame("Add 2 tbsp oil\nCook on low"))?.raw,
        )
        assertNull(frameCapture(textFrame("").copy(skipped = true)))

        // Frames carry their own seconds when present; otherwise they sit
        // defaultStepSeconds apart and round to the nearest whole second.
        val timed = Json.parseToJsonElement(
            """
            {"frames": [
              {"text": "Creamy Miso Protein Pasta", "seconds": 12.4},
              {"text": "Creamy Miso Protein Pasta", "seconds": 12.9},
              {"text": "Place the rice on the serving plate", "seconds": 30.0},
              {"text": "Place the rice on the serving plate", "seconds": 30.5},
              {"text": "", "skipped": true}
            ]}
            """.trimIndent(),
        ).jsonObject
        val snippets = cleanOcrBatch(timed, 0.5)
        assertEquals(listOf(12L, 30L), snippets.map { it.timestampSeconds })
        val untimed = Json.parseToJsonElement(
            """
            {"frames": [
              {"text": "Creamy Miso Protein Pasta"},
              {"text": "Creamy Miso Protein Pasta"},
              {"text": "Place the rice on the serving plate"},
              {"text": "Place the rice on the serving plate"}
            ]}
            """.trimIndent(),
        ).jsonObject
        assertEquals(listOf(0L, 1L), cleanOcrBatch(untimed, 0.5).map { it.timestampSeconds })
    }

    @Test
    fun planner_keeps_the_one_hertz_grid_for_normal_clips() {
        assertEquals((0..42).map { it.toDouble() }, planOcrJobs(43.0).map { it.seconds })
        assertEquals((0..42).map { it.toDouble() }, planOcrJobs(42.676).map { it.seconds })
        assertEquals((0..26).map { it.toDouble() }, planOcrJobs(26.867).map { it.seconds })
        assertEquals(listOf(0.0), planOcrJobs(0.4).map { it.seconds })
        assertEquals(OCR_MAX_FRAME_JOBS, planOcrJobs(160.0).size)
    }

    @Test
    fun planner_thins_a_long_clip_evenly_to_the_job_budget() {
        val long = planOcrJobs(300.0)
        assertEquals(150, long.size)
        assertEquals(listOf(0.0, 2.0, 4.0), long.take(3).map { it.seconds })
        assertEquals(298.0, long.last().seconds, 0.0)
        assertTrue(long.zipWithNext().all { (a, b) -> a.seconds < b.seconds })

        // A fractional boundary keeps the extra one-second grid slot, then thins evenly.
        assertEquals(81, planOcrJobs(160.5).size)
        assertEquals(81, planOcrJobs(161.0).size)
        assertEquals(160.0, planOcrJobs(161.0).last().seconds, 0.0)

        // Durations past the media cap use the same 300 s cap.
        assertEquals(150, planOcrJobs(480.0).size)

        // Missing duration metadata still covers the one-second job budget.
        assertEquals(OCR_MAX_FRAME_JOBS, planOcrJobs(null).size)
        assertEquals(OCR_MAX_FRAME_JOBS, planOcrJobs(Double.NaN).size)
    }

    @Test
    fun cleaner_keeps_the_servers_tuned_row_rules() {
        fun clean(raw: String): String? =
            cleanOcrRows(frameRows(textFrame(raw)))?.plain()

        // Counters and stray digits go; quantities keep whatever unit follows.
        assertEquals("Place 6 tomatoes in a lightly oiled pan", clean("00:00:00.000 Place 6 tomatoes in a lightly oiled pan"))
        assertEquals("Cook on low for 10 minutes", clean("1548 0 Cook on low for 10 minutes"))
        assertNull(clean("0151110160 paprika ae 00"))
        assertEquals("let them cook on low for 10 minutes", clean("let them cook on low for 10\nminutes"))
        assertEquals("Step 2 blend the tofu", clean("Step 2 blend the tofu"))
        assertEquals("1 cup flour 1 cup sugar 1 cup milk", clean("1 cup flour\n1 cup sugar\n1 cup milk"))
        for (quantity in listOf(
            "200 grams pasta", "2 pounds beef", "Marinate 2 hours", "Rest 30 seconds",
            "Bake at 180 degrees", "Simmer 10min", "NO SUGAR needed", "no oil needed",
            "½ cup sugar", "1½ cups flour", "Add ¾tsp salt", "ملح فلفل",
        )) {
            assertEquals(quantity, clean(quantity))
        }
        assertEquals("Stir well", clean("Stir well ½"))
        // Decorative hyphens go; a hyphenated word keeps its own.
        assertEquals("FOOD Garlic Granules", clean("-FOOD- Garlic Granules"))
        assertEquals("ALL-PURPOSE Soy Sauce", clean("ALL-PURPOSE Soy Sauce"))
        // Captured production noise must not become evidence.
        for (junk in listOf(
            "72 224+ Ss “aN", "13 we 0151110160 paprika ae 00",
            "he Gr 32 53 27 71 with the mix", "Pe 5-2 Ay 00 72 42 4و 'Place «AW",
            "viii 41", "ithe 72",
        )) {
            assertNull("kept junk: $junk", clean(junk))
        }
        // Known caption joins are repaired; names and other languages are never rewritten.
        assertEquals("MASTER SAUCE", clean("MASTER SAUCE SAUCE"))
        assertEquals("Dickie MASTER", clean("Dickie MASTER"))
        assertEquals("Serve salice with miolo", clean("Serve salice with miolo"))
        assertEquals("PEPPER", clean("200ill PEPPER"))
        assertEquals("Place 6 tomatoes in a lightly oiled pan", clean("Place 6 tomatoes in a lightly oiledpan"))
        assertEquals("With a diced onion in the middle", clean("Witha diced onion in themiddle"))
        val digitSoup = checkNotNull(clean("REAP F11-10 6390 Just like Canary"))
        assertTrue(digitSoup.endsWith("Just like Canary"))
        assertFalse(digitSoup.contains("F11") || digitSoup.contains("6390"))
        assertEquals("calab REAP", clean(":calab REAP 9 1-1-18-6308"))
        // Singleton noise without a cooking/language anchor never becomes a snippet.
        for (noise in listOf(
            "loviaas 2L: uus", "Place", "GIBBERISH NOISE", "REAP SHUCE",
            ":calab REAP 9 1-1-18-6308", "sals d sdets",
        )) {
            assertTrue(
                "singleton noise emitted: $noise",
                cleanOcrBatch(listOf(textFrame(noise)), 0.5).isEmpty(),
            )
        }
    }

    @Test
    fun quality_gate_cleans_captured_production_snippets() {
        // 81 snippets captured from a running reel: raw OCR salad that the row
        // gate must trim to ordinary words, with the unreadable ones dropped.
        val snippets = Json.decodeFromString<List<OcrSnippet>>(resource("dznq-raw-snippets.json"))
        assertEquals(81, snippets.size)
        val cleaned = snippets
            .mapNotNull { snippet -> cleanOcrRows(frameRows(textFrame(snippet.text)))?.plain() }
            .filter(::standaloneReadingIsStrong)
        assertTrue(cleaned.size < snippets.size)
        for (text in cleaned) {
            assertTrue("not useful: $text", readingIsUseful(text))
            for (token in text.splitWhitespace()) {
                assertTrue(
                    "not an OCR token: $token",
                    splitRawOcrToken(token).any { normalizeOcrToken(it) != null },
                )
            }
        }
    }

    private fun textFrame(text: String) = OcrFrameResult(text = text, score = 0.0, lines = emptyList())
}
