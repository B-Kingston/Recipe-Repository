package com.reciperepository.app.media.engine

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaWorkDirTest {

    @Test
    fun closesTheRunDirectoryOnEveryOutcome() {
        val cache = Files.createTempDirectory("workdir-test").toFile()
        try {
            val dir = MediaWorkDir.open(cache, "run-1").use { work ->
                File(work.dir, "video.mp4").writeText("data")
                work.dir
            }
            assertFalse(dir.exists())

            val failed = assertThrows(IllegalStateException::class.java) {
                MediaWorkDir.open(cache, "run-2").use { work ->
                    File(work.dir, "audio.wav").writeText("data")
                    error("import failed")
                }
            }
            assertTrue(failed.message == "import failed")
            assertFalse(File(cache, "media/run-2").exists())
            assertThrows(IllegalArgumentException::class.java) {
                MediaWorkDir.open(cache, "../escape")
            }
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun reopeningARunStartsWithAnEmptyDirectory() {
        val cache = Files.createTempDirectory("workdir-reuse").toFile()
        try {
            val stale = File(cache, "media/run-1").apply { mkdirs() }
            File(stale, "video.mp4").writeText("old download")
            MediaWorkDir.open(cache, "run-1").use { work ->
                assertEquals(stale.canonicalFile, work.dir.canonicalFile)
                assertTrue(work.dir.listFiles().isNullOrEmpty())
                File(work.dir, "video.mp4").apply { writeText("new") }.also { assertTrue(it.isFile) }
            }
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun sweepRemovesOnlyStaleRunDirectories() {
        val cache = Files.createTempDirectory("workdir-sweep").toFile()
        try {
            val media = File(cache, "media").apply { mkdirs() }
            val stale = File(media, "stale").apply { mkdirs() }
            File(stale, "video.mp4").writeText("old")
            val fresh = File(media, "fresh").apply { mkdirs() }
            File(fresh, "video.mp4").writeText("new")
            val stray = File(media, "notes.txt").apply { writeText("not a run") }
            val now = System.currentTimeMillis()
            stale.setLastModified(now - 7 * 60 * 60 * 1000)
            fresh.setLastModified(now)
            stray.setLastModified(now - 7 * 60 * 60 * 1000)

            MediaWorkDir.sweepStale(cache, now)

            assertFalse(stale.exists())
            assertTrue(fresh.exists())
            assertTrue(stray.exists())
        } finally {
            cache.deleteRecursively()
        }
    }
}
