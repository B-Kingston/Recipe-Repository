package com.reciperepository.app.domain.sync

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs every shared vector in sync/fixtures/merge JSON files. Build.sh mounts the
 * repository's sync/ directory so the same files drive the Rust suite.
 */
class MergeFixtureTest {

    @Test
    fun everySharedMergeFixturePasses() {
        val dir = File(
            requireNotNull(javaClass.classLoader.getResource("fixtures/merge")) {
                "fixtures/merge resources are missing; build.sh mounts sync/ at /sync"
            }.toURI(),
        )
        val files = dir.listFiles { file -> file.isFile && file.extension == "json" }?.sortedBy { it.name }.orEmpty()
        assertTrue("no merge fixtures found in $dir", files.isNotEmpty())
        for (file in files) {
            runFixture(file)
        }
    }

    private fun runFixture(file: File) {
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        val name = root.string("name") ?: file.name
        val kind = root.string("kind") ?: error("$name: missing kind")
        val base = docStateOf(root["base"])
        val local = docStateOf(root["local"])
        val remote = docStateOf(root["remote"])
        requireNotNull(remote) { "$name: missing remote" }
        val expected = root["expected"]?.jsonObject ?: error("$name: missing expected")
        val expectedWinner = when (val winner = expected["winner"]) {
            null, JsonNull -> null
            else -> winner.jsonObject
        }
        val expectedExtra = expected["extraVersions"]?.jsonArray.orEmpty().map { it.jsonObject }
        val localChanged = !sameDoc(base, local)

        when (kind) {
            "recipe" -> {
                val recipeId = root.string("recipeId")
                    ?: local?.body?.string("id")
                    ?: (root["local"]?.jsonObject?.string("id"))
                    ?: error("$name: recipe fixture needs recipeId")
                val nextVersion = root.long("nextVersion") ?: error("$name: recipe fixture needs nextVersion")
                val now = root.string("now") ?: "2026-12-17T00:00:00.000000Z"
                val result = mergeRecipe(local, remote, localChanged, recipeId, nextVersion, now)
                assertDoc("$name winner", result.winner, expectedWinner)
                val extras = listOfNotNull(result.extraVersion)
                assertEquals("$name extraVersions", expectedExtra, extras)
                root.boolean("pushLocal")?.let { expectedPush ->
                    assertEquals("$name pushLocal", expectedPush, result.pushLocal)
                }
                expected.boolean("pushLocal")?.let { expectedPush ->
                    assertEquals("$name pushLocal", expectedPush, result.pushLocal)
                }
            }
            "note" -> {
                val result = mergeNote(local, remote, localChanged)
                assertDoc("$name winner", result.winner, expectedWinner)
                assertTrue("$name extraVersions", expectedExtra.isEmpty())
                expected.boolean("pushLocal")?.let { expectedPush ->
                    assertEquals("$name pushLocal", expectedPush, result.pushLocal)
                }
            }
            "chat" -> {
                val result = mergeChat(local, remote, localChanged)
                assertDoc("$name winner", result.winner, expectedWinner)
                assertTrue("$name extraVersions", expectedExtra.isEmpty())
                expected.boolean("pushLocal")?.let { expectedPush ->
                    assertEquals("$name pushLocal", expectedPush, result.pushLocal)
                }
            }
            "version" -> {
                val localEnvelope = root["local"]?.jsonObject
                val remoteEnvelope = root["remote"]?.jsonObject
                assertNotNull("$name local version", local?.body)
                assertNotNull("$name remote version", remote.body)
                val localId = localEnvelope?.string("id") ?: error("$name: local id")
                val localBody = requireNotNull(local?.body)
                val remoteBody = requireNotNull(remote.body)
                val localNumber = localBody.long("number") ?: error("$name: local number")
                val remoteNumber = remoteBody.long("number") ?: error("$name: remote number")
                val maxVersion = root.long("maxVersion") ?: maxOf(localNumber, remoteNumber)
                val notes = root["localNotes"]?.jsonArray.orEmpty().map { element ->
                    val obj = element.jsonObject
                    NoteVersionRef(obj.string("id") ?: error("note id"), obj.long("version"))
                }
                val plan = planVersionClash(
                    localVersions = listOf(
                        VersionRef(localId, localNumber, localBody.string("createdAt").orEmpty(), localBody),
                    ),
                    incomingNumbers = setOf(remoteNumber),
                    maxNumber = maxVersion,
                    notes = notes,
                )
                assertEquals("$name winner (hub version stays)", remoteBody, expectedWinner)
                assertEquals(
                    "$name renumbered local version",
                    expectedExtra,
                    plan.renumbered.map { it.body },
                )
                val expectedNoteUpdates = expected["noteUpdates"]?.jsonArray.orEmpty().map { element ->
                    val obj = element.jsonObject
                    NoteVersionUpdate(obj.string("id") ?: error("note id"), obj.long("version") ?: error("note version"))
                }
                assertEquals("$name noteUpdates", expectedNoteUpdates, plan.noteUpdates)
            }
            else -> error("$name: unknown fixture kind $kind")
        }
        assertNotNull("fixture $file", file.name)
    }

    private fun assertDoc(label: String, state: DocState, expectedWinner: JsonObject?) {
        if (expectedWinner == null) {
            assertTrue("$label should be deleted", state.deleted)
            assertEquals("$label body", null, state.body)
        } else {
            assertTrue("$label should be present", !state.deleted)
            assertEquals("$label", expectedWinner, state.body)
        }
    }
}

private fun JsonObject.string(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.long(name: String): Long? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

private fun JsonObject.boolean(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

