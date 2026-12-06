package com.reciperepository.app.media.engine.stt

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Bzip2Test {

    @Test
    fun decodesTheReleaseFixturesAcrossBlocksAndRuns() {
        val small = decompress("sample.txt.bz2").toString(Charsets.UTF_8)
        assertEquals(resource("sample.txt").toString(Charsets.UTF_8), small)

        // The large fixture spans several bzip2 blocks and long RLE1 runs.
        val large = decompress("large.txt.bz2")
        assertEquals(LARGE_BYTES, large.size)
        assertEquals(LARGE_SHA256, sha256(large))
    }

    @Test
    fun extractsOnlyTheKeptModelFiles() {
        val target = Files.createTempDirectory("tar-bz2-test").toFile()
        try {
            TarBz2.extract(resourceFile("sample.tar.bz2"), target) { name ->
                name.substringAfterLast('/') in setOf("tokens.txt", "encoder.int8.onnx")
            }
            assertEquals("a\nb\nc\n", File(target, "tokens.txt").readText())
            val encoder = File(target, "encoder.int8.onnx")
            assertTrue(encoder.isFile)
            assertEquals(ENCODER_SHA256, sha256(encoder.readBytes()))
            assertFalse(File(target, "tokens-copy.txt").exists())
            assertFalse(File(target, "test_wavs").exists())
        } finally {
            target.deleteRecursively()
        }
    }

    @Test
    fun refusesPathsThatEscapeTheTarget() {
        val parent = Files.createTempDirectory("tar-bz2-escape").toFile()
        try {
            val target = File(parent, "out")
            assertThrows(IOException::class.java) {
                TarBz2.extract(resourceFile("traversal.tar.bz2"), target) { true }
            }
            assertFalse(File(parent, "escape.txt").exists())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun corruptStreamsFailAsIoErrors() {
        checkAll(Arb.list(Arb.int(0..255), 0..300)) { bytes ->
            try {
                Bzip2.decompress(ByteArrayInputStream(bytes.toByteArray()), ByteArrayOutputStream())
            } catch (_: IOException) {
                // The expected outcome for an arbitrary byte string.
            }
        }
        val truncated = resource("sample.txt.bz2").take(200)
        assertThrows(IOException::class.java) {
            Bzip2.decompress(ByteArrayInputStream(truncated), ByteArrayOutputStream())
        }
    }

    private fun decompress(name: String): ByteArray {
        val output = ByteArrayOutputStream()
        Bzip2.decompress(ByteArrayInputStream(resource(name)), output)
        return output.toByteArray()
    }

    private fun resource(name: String): ByteArray =
        javaClass.getResourceAsStream("/media/engine/stt/$name")?.use { it.readBytes() }
            ?: error("missing test resource $name")

    private fun resourceFile(name: String): File {
        val temp = File.createTempFile(name, ".tar.bz2")
        temp.writeBytes(resource(name))
        temp.deleteOnExit()
        return temp
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val LARGE_BYTES = 3_658_080
        const val LARGE_SHA256 = "0a3733aa682b4bb618c7d042c84cdd9460684a654808ba0824cc600fbfded96a"
        const val ENCODER_SHA256 = "85ae35420b39ad38769eae5b4e596a48fe310789a5e4aaeefbcd1443bdbc6613"
    }
}
