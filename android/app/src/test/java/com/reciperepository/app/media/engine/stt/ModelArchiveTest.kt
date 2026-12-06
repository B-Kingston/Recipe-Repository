package com.reciperepository.app.media.engine.stt

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelArchiveTest {

    @Test
    fun extractsOnlyTheKeptModelFilesAndDropsTheTopDirectory() {
        val target = Files.createTempDirectory("model-archive-test").toFile()
        try {
            ModelArchive.extract(resourceFile("sample.tar.bz2"), target) { name ->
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
        val parent = Files.createTempDirectory("model-archive-escape").toFile()
        try {
            assertThrows(IOException::class.java) {
                ModelArchive.extract(resourceFile("traversal.tar.bz2"), File(parent, "out")) { true }
            }
            assertFalse(File(parent, "escape.txt").exists())
        } finally {
            parent.deleteRecursively()
        }
    }

    private fun resourceFile(name: String): File {
        val temp = File.createTempFile(name, ".tar.bz2")
        temp.writeBytes(
            javaClass.getResourceAsStream("/media/engine/stt/$name")?.use { it.readBytes() }
                ?: error("missing test resource $name"),
        )
        temp.deleteOnExit()
        return temp
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }

    private companion object {
        const val ENCODER_SHA256 = "85ae35420b39ad38769eae5b4e596a48fe310789a5e4aaeefbcd1443bdbc6613"
    }
}
