package com.reciperepository.app.domain

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RecipeTransferTest {

    private val shakshuka = TransferRecipe(
        title = "Shakshuka",
        plateName = "Shakshuka",
        description = "Eggs poached in tomato sauce.",
        servings = 4,
        servingChoices = listOf(2, 4, 6),
        prepMinutes = 10,
        cookMinutes = 25,
        folder = "breakfast",
        cuisine = "other",
        ingredients = listOf(
            TransferIngredient("eggs", "6", "", false),
            TransferIngredient("olive oil", "2", "tbsp", true),
        ),
        steps = listOf(
            TransferStep("Heat the oil.", listOf("2 tbsp olive oil")),
            TransferStep("Poach the eggs.", listOf("6 eggs")),
        ),
        sources = listOf(TransferSource("Reel", "https://example.com/reel")),
    )

    /** The envelope around recipe JSON, as both apps write it. */
    private fun wrap(recipes: String): String =
        """{"format":"recipe-repository","version":1,"recipes":[$recipes]}"""

    private fun recipes(input: String): List<ImportRecipe> =
        (readTransfer(input) as TransferRead.Recipes).recipes

    private fun errors(input: String): List<String> =
        (readTransfer(input) as TransferRead.Rejected).errors

    @Test
    fun an_export_reads_back_as_the_same_recipe() {
        val read = recipes(encodeTransfer(listOf(shakshuka)))

        assertEquals(
            ImportRecipe(
                title = "Shakshuka",
                plateName = "Shakshuka",
                description = "Eggs poached in tomato sauce.",
                servings = 4,
                servingChoices = listOf(2, 4, 6),
                prepMinutes = 10,
                cookMinutes = 25,
                folder = "breakfast",
                cuisine = "other",
                ingredients = listOf(
                    SnapshotIngredient("eggs", "6", "", false),
                    SnapshotIngredient("olive oil", "2", "tbsp", true),
                ),
                steps = listOf(
                    SnapshotStep("Heat the oil.", listOf("2 tbsp olive oil")),
                    SnapshotStep("Poach the eggs.", listOf("6 eggs")),
                ),
                sources = listOf(Source("Reel", "https://example.com/reel")),
            ),
            read.single(),
        )
    }

    @Test
    fun a_bare_array_and_an_object_without_the_envelope_are_refused() {
        val notThisApp = listOf("This is not a Recipe Repository JSON file.")
        assertEquals(notThisApp, errors("""[{"title":"A"},{"title":" B "}]"""))
        assertEquals(notThisApp, errors("""{"title":"Soup","steps":[{"text":"Stir."}]}"""))
    }

    @Test
    fun an_envelope_the_app_cannot_read_is_refused_with_one_message() {
        assertEquals(
            listOf("This file is version 2; this app reads version 1."),
            errors("""{"format":"recipe-repository","version":2,"recipes":[{"title":"A"}]}"""),
        )
        assertEquals(
            listOf("This file is version none; this app reads version 1."),
            errors("""{"format":"recipe-repository","recipes":[{"title":"A"}]}"""),
        )
        assertEquals(
            listOf("This file is version \"1\"; this app reads version 1."),
            errors("""{"format":"recipe-repository","version":"1","recipes":[{"title":"A"}]}"""),
        )
        assertEquals(
            listOf("This is not a Recipe Repository JSON file."),
            errors("""{"format":"other-app","version":1,"recipes":[{"title":"A"}]}"""),
        )
        assertEquals(
            listOf("This is not a Recipe Repository JSON file."),
            errors("""{"version":1,"recipes":[{"title":"A"}]}"""),
        )
        assertEquals(
            listOf("The file has no \"recipes\" list."),
            errors("""{"format":"recipe-repository","version":1,"recipes":{"title":"A"}}"""),
        )
        assertEquals(
            listOf("The file has no \"recipes\" list."),
            errors("""{"format":"recipe-repository","version":1,"name":"A"}"""),
        )
        assertEquals(
            listOf("This is not a Recipe Repository JSON file."),
            errors("42"),
        )
        assertTrue(errors("{not json").single().startsWith("The JSON could not be read: "))
    }

    @Test
    fun an_empty_list_has_no_recipes() {
        assertEquals(listOf("The file has no recipes."), errors(wrap("")))
    }

    @Test
    fun one_bad_recipe_rejects_the_file_and_every_problem_is_reported() {
        val input = wrap(
            """
            {"title":"Good"},
             {"title":"  "},
             {"title":"Fine","ingredients":[{"name":"salt"},{"name":" "}]},
             {"title":"Steps","steps":[{"text":"Stir."},{"text":""}]},
             {"title":"Links","sources":[{"url":"https://a"},{"title":"x","url":" "}]},
             {"title":"Neg","cookMinutes":-1},
             {"title":"Typed","servings":"four"}
            """.trimIndent(),
        )

        val found = errors(input)

        assertEquals(
            listOf(
                "Recipe 2: the title is required.",
                "Recipe 3: ingredient 2 has no name.",
                "Recipe 4: step 2 has no text.",
                "Recipe 5: source 2 is not a web link.",
                "Recipe 6: cook time cannot be negative.",
            ),
            found.take(5),
        )
        assertTrue(found[5].startsWith("Recipe 7: "))
        assertEquals(6, found.size)
    }

    @Test
    fun a_source_that_is_not_a_web_link_refuses_the_file() {
        for (url in listOf("javascript:alert(1)", "intent://x#Intent;end", "ftp://x")) {
            assertEquals(
                listOf("Recipe 1: source 1 is not a web link."),
                errors(wrap("""{"title":"Soup","sources":[{"title":"x","url":"$url"}]}""")),
            )
        }
    }

    @Test
    fun values_are_trimmed_and_unknown_pins_and_repeated_urls_are_dropped() {
        val recipe = recipes(
            wrap(
                """
                {"title":"  Dal ","plateName":" Dal  ","description":" Lentils. ","folder":" soups ","cuisine":"martian",
                 "ingredients":[{"name":" lentils ","quantity":" 1 ","unit":" cup "}],
                 "steps":[{"text":" Boil. ","ingredients":[" 1 cup lentils ","  "]}],
                 "sources":[{"title":" A ","url":" https://x "},{"title":"B","url":"https://x"},{"title":"C","url":"https://y"}]}
                """.trimIndent(),
            ),
        ).single()

        assertEquals("Dal", recipe.title)
        assertEquals("Dal", recipe.plateName)
        assertEquals("Lentils.", recipe.description)
        assertEquals("soups", recipe.folder)
        assertEquals("", recipe.cuisine)
        assertEquals(SnapshotIngredient("lentils", "1", "cup", false), recipe.ingredients.single())
        assertEquals(SnapshotStep("Boil.", listOf("1 cup lentils")), recipe.steps.single())
        assertEquals(listOf(Source("A", "https://x"), Source("C", "https://y")), recipe.sources)
    }

    @Test
    fun missingServingChoicesFallBackToCenteredChoicesAroundTheDefault() {
        val recipe = recipes(wrap("""{"title":"Soup","servings":4}""")).single()
        assertEquals(listOf(1L, 2L, 4L, 6L, 8L), recipe.servingChoices)
    }

    @Test
    fun the_export_file_name_is_safe() {
        assertEquals("Mum-s-pie.json", exportFileName("Mum's pie"))
        assertEquals("a-b.json", exportFileName("../a/b\\"))
        assertEquals("recipe.json", exportFileName("  ?? "))
    }

    // ---- photo, versions, chat, and notes ----

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
    private val jpegText: String = Base64.getEncoder().encodeToString(jpeg)

    private fun snapshotJson(title: String): JsonElement = AppJson.encodeToJsonElement(
        RecipeSnapshot(
            title = title,
            plateName = null,
            description = "",
            servings = null,
            prepMinutes = null,
            cookMinutes = null,
            ingredients = emptyList(),
            steps = emptyList(),
        ),
    )

    private val full = TransferRecipe(
        title = "Soup",
        photo = jpegText,
        versions = listOf(
            TransferVersion(1, "Recipe created with AI", "2026-12-01T09:00:00Z", snapshotJson("Soup")),
            TransferVersion(4, "Chat: Less salt", "2026-12-02T09:00:00Z", snapshotJson("Soup v4")),
        ),
        chat = listOf(
            TransferChat("user", "Less salt?", "done", createdAt = "2026-12-02T08:00:00Z"),
            TransferChat(
                "assistant",
                "Yes.",
                "done",
                changeLabel = "Less salt",
                changeState = "applied",
                sources = listOf(TransferSource("Salt", "https://example.com/salt")),
                createdAt = "2026-12-02T08:01:00Z",
            ),
        ),
        notes = listOf(
            TransferNote(null, "Lovely.", null, null, "2026-12-03T10:00:00Z", "2026-12-03T10:00:00Z"),
            TransferNote(5, "", jpegText, 1, "2026-12-03T11:00:00Z", "2026-12-03T11:00:00Z"),
        ),
    )

    @Test
    fun photo_versions_chat_and_notes_read_back_as_written() {
        val read = recipes(encodeTransfer(listOf(full))).single()

        assertArrayEquals(jpeg, read.photo)
        assertEquals(listOf(1L, 4L), read.versions.map { it.version })
        assertEquals("Soup v4", read.versions[1].snapshot.title)
        assertEquals(listOf("user", "assistant"), read.chat.map { it.role })
        assertEquals("applied", read.chat[1].changeState)
        assertEquals(listOf(Source("Salt", "https://example.com/salt")), read.chat[1].sources)
        assertEquals("2026-12-02T08:01:00.000000Z", read.chat[1].createdAt)
        assertNull(read.notes[0].photo)
        assertArrayEquals(jpeg, read.notes[1].photo)
        assertEquals(1, read.notes[1].chatMessage)
        assertEquals(5L, read.notes[1].version)
    }

    @Test
    fun a_recipe_without_the_new_fields_still_reads() {
        val read = recipes(wrap("""{"title":"Soup"}""")).single()
        assertNull(read.photo)
        assertTrue(read.versions.isEmpty() && read.chat.isEmpty() && read.notes.isEmpty())
    }

    private fun refusal(recipe: String, expected: String) =
        assertEquals(listOf(expected), errors(wrap(recipe)))

    private val v = """{"schemaVersion":1,"title":"A","description":"","servings":null,"prepMinutes":null,"cookMinutes":null,"ingredients":[],"steps":[]}"""
    private val at = """"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-01T00:00:00Z""""

    @Test
    fun bad_photos_versions_chat_and_notes_refuse_the_file() {
        refusal("""{"title":"A","photo":"not base64!"}""", "Recipe 1: the photo could not be read.")
        refusal(
            """{"title":"A","notes":[{"body":"x","photo":"***",$at}]}""",
            "Recipe 1: note 1's photo could not be read.",
        )
        refusal(
            """{"title":"A","chat":[{"role":"assistant","status":"pending","createdAt":"2026-12-01T00:00:00Z"}]}""",
            "Recipe 1: chat message 1 has an unknown status.",
        )
        refusal(
            """{"title":"A","chat":[{"role":"bot","status":"done","createdAt":"2026-12-01T00:00:00Z"}]}""",
            "Recipe 1: chat message 1 has an unknown role.",
        )
        refusal(
            """{"title":"A","chat":[{"role":"user","status":"done","changeState":"ready","createdAt":"2026-12-01T00:00:00Z"}]}""",
            "Recipe 1: chat message 1 has an unknown change state.",
        )
        refusal(
            """{"title":"A","chat":[{"role":"assistant","status":"done","sources":[{"title":"x","url":"ftp://x"}],"createdAt":"2026-12-01T00:00:00Z"}]}""",
            "Recipe 1: chat message 1 has a source that is not a web link.",
        )
        refusal(
            """{"title":"A","versions":[{"version":2,"createdAt":"2026-12-01T00:00:00Z","snapshot":$v},{"version":2,"createdAt":"2026-12-01T00:00:00Z","snapshot":$v}]}""",
            "Recipe 1: saved versions must be in ascending order, and version 2 is not.",
        )
        refusal(
            """{"title":"A","versions":[{"version":1,"createdAt":"2026-12-01T00:00:00Z","snapshot":{"title":"A"}}]}""",
            "Recipe 1: version 1 has a snapshot that could not be read.",
        )
        refusal(
            """{"title":"A","versions":[{"version":1,"createdAt":"yesterday","snapshot":$v}]}""",
            "Recipe 1: version 1 has no valid date.",
        )
        refusal(
            """{"title":"A","notes":[{"body":"x","chatMessage":0,$at}]}""",
            "Recipe 1: note 1 points at a chat message that is not there.",
        )
        refusal(
            """{"title":"A","notes":[{"body":" ",$at}]}""",
            "Recipe 1: note 1 has no text and no photo.",
        )
        // The recipe will have version 1 (the import) and no more.
        refusal(
            """{"title":"A","notes":[{"version":2,"body":"x",$at}]}""",
            "Recipe 1: note 1 is about a version the recipe will not have.",
        )
        // With version 4 imported, the import is version 5.
        assertEquals(
            1,
            recipes(
                wrap(
                    """{"title":"A","versions":[{"version":4,"createdAt":"2026-12-01T00:00:00Z","snapshot":$v}],
                       "notes":[{"version":5,"body":"x",$at}]}""",
                ),
            ).size,
        )
    }

    @Test
    fun photos_are_normalised_after_the_checks_and_a_failure_refuses_the_file(): Unit = runBlocking {
        val read = recipes(encodeTransfer(listOf(full)))
        val converted = normalizePhotos(read) { it + 9 } as TransferRead.Recipes
        assertEquals(9.toByte(), converted.recipes.single().photo!!.last())
        assertEquals(9.toByte(), converted.recipes.single().notes[1].photo!!.last())

        val refused = normalizePhotos(read) { throw IllegalStateException("not an image") } as TransferRead.Rejected
        assertEquals(
            listOf("Recipe 1: the photo could not be read.", "Recipe 1: note 2's photo could not be read."),
            refused.errors,
        )
    }
}
