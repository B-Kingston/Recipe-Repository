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
    fun planner_reads_the_reference_reels_and_follows_its_shot_change_rules() {
        // Two handheld reels and a caption-free one, captured from real posts:
        // the ratio rule finds cuts a fixed threshold would drown in motion.
        val reel1 = planReel("reel-1-ocr-signals.txt")
        assertEquals(60, reel1.size)
        assertTrue(reel1.contains(34))
        val reel2 = planReel("reel-2-ocr-signals.txt")
        assertEquals(50, reel2.size)
        assertTrue(reel2.contains(99) && reel2.contains(136))
        assertEquals(49, planReel("reel-3-ocr-signals.txt").size)

        // A cut between grid samples is an extra 0-priority sample; the grid is
        // every fourth 4 Hz candidate.
        val cuts = planPicks(40, timeline(footage(40, 8.0, mapOf(5 to 60.0, 14 to 60.0))))
        assertEquals((grid(40) + listOf(5, 14)).sorted(), cuts.map { it.first })
        assertTrue(cuts.contains(5 to 0) && cuts.contains(14 to 0) && cuts.contains(8 to 1))
        assertEquals(0 to 0, cuts.first())

        // Steady shake is not a cut; the same spike is a cut on a tripod only.
        val shaky = MutableList(40) { if (it % 2 == 0) 11.0 else 10.0 }
        shaky[0] = 0.0
        assertEquals(grid(40), planPicks(40, timeline(shaky)).map { it.first })
        assertTrue(planPicks(40, timeline(footage(40, 2.0, mapOf(6 to 30.0)))).contains(6 to 0))
        assertFalse(planPicks(40, timeline(footage(40, 20.0, mapOf(6 to 30.0)))).any { it.first == 6 })

        // Sensor noise never counts, but an overlay popping onto a still scene
        // does, and a two-sample spike is one cut (the peak is the second sample).
        val noisy = MutableList(40) { if (it % 2 == 0) 0.1 else 0.05 }
        noisy[0] = 0.0
        noisy[6] = 2.5
        assertEquals((grid(40) + 6).sorted(), planPicks(40, timeline(noisy)).map { it.first })
        val twin = planPicks(40, timeline(footage(40, 8.0, mapOf(10 to 60.0, 11 to 60.0))))
        assertEquals(1, twin.count { it.first > 0 && it.second == 0 })

        // A truncated change timeline keeps the tail on the grid, placed by the
        // extraction interval, and says so.
        val truncated = planOcrJobs(
            FrameSample(frames(12), 15, timeline(footage(4, 0.0, emptyMap()))),
            60.0,
        )
        assertTrue(truncated.warnings.single().contains("uniform fallback"))
        assertEquals(
            listOf("frame-0005.jpg" to 1.0, "frame-0009.jpg" to 2.0),
            truncated.jobs.drop(1).map { it.frame to it.seconds },
        )
    }

    @Test
    fun planner_stays_within_the_budget_and_follows_the_extraction_cadence() {
        // 600 candidates with captions held a second or more: a cut on every
        // third sample alone exceeds the budget, so the plan keeps exactly the
        // budget, all onsets, spread over the whole reel.
        val dense = planPicks(600, timeline(footage(600, 0.1, (3 until 600 step 3).associateWith { 20.0 })))
        assertEquals(OCR_MAX_FRAME_JOBS, dense.size)
        assertTrue(dense.all { it.second == 0 })
        assertEquals(0, dense.first().first)
        assertTrue(dense.last().first >= 590)
        assertTrue(dense.zipWithNext().all { (a, b) -> a.first < b.first })

        // With the grid in the plan as well, only grid samples are dropped.
        val mixed = planPicks(400, timeline(footage(400, 0.1, (3 until 400 step 3).associateWith { 20.0 })))
        assertEquals(OCR_MAX_FRAME_JOBS, mixed.size)
        assertEquals(134, mixed.count { it.second == 0 })
        assertTrue(mixed.zipWithNext().all { (a, b) -> a.first < b.first })

        // Without a change timeline the baseline grid applies, still capped: 800
        // candidates thin to a stride of five.
        assertEquals(grid(40), planPicks(40, emptyList()).map { it.first })
        assertEquals(OCR_MAX_FRAME_JOBS, planPicks(800, emptyList()).size)

        // A 2 fps video yields one candidate per decoded frame, so the 1 Hz grid
        // is every other candidate, never every fourth.
        val slowSignals = (0 until 20).map { FrameSignal(it * 0.5, if (it == 0) 0.0 else 8.0) }
        val twoFps = planOcrJobs(FrameSample(frames(20), 1, slowSignals), 2.0)
        assertTrue(twoFps.warnings.isEmpty())
        assertEquals((0 until 10).map { it.toDouble() }, twoFps.jobs.map { it.seconds })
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

    private fun planReel(name: String): List<Int> {
        val signals = parseFrameSignals(resource(name).toByteArray(Charsets.UTF_8))
        val plan = planOcrJobs(FrameSample(frames(signals.size), 15, signals), 60.0)
        assertTrue(plan.warnings.isEmpty())
        assertTrue(plan.jobs.zipWithNext().all { (a, b) -> a.seconds <= b.seconds })
        return plan.jobs.map(::frameIndex)
    }

    private fun planPicks(frames: Int, signals: List<FrameSignal>): List<Pair<Int, Int>> =
        planOcrJobs(FrameSample(this.frames(frames), 15, signals), 60.0)
            .jobs
            .map { frameIndex(it) to it.priority }

    private fun frames(count: Int): List<String> =
        (1..count).map { "frame-${it.toString().padStart(4, '0')}.jpg" }

    private fun frameIndex(job: OcrJob): Int =
        job.frame.removePrefix("frame-").removeSuffix(".jpg").toInt() - 1

    private fun footage(length: Int, level: Double, overrides: Map<Int, Double>): List<Double> {
        val ydif = MutableList(length) { level }
        ydif[0] = 0.0
        for ((index, value) in overrides) ydif[index] = value
        return ydif
    }

    private fun timeline(ydif: List<Double>): List<FrameSignal> =
        ydif.mapIndexed { index, value -> FrameSignal(index * 0.25, value) }

    private fun grid(length: Int): List<Int> = (0 until length step 4).toList()
}
