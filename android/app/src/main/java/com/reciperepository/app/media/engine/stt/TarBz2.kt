package com.reciperepository.app.media.engine.stt

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Extracts the model files of a `.tar.bz2` release archive, dropping the
 * archive's top-level directory and any entry [keep] rejects. Only regular
 * files and directories are restored; links and device entries are skipped,
 * and a path that escapes [target] aborts the extraction.
 */
internal object TarBz2 {

    fun extract(archive: File, target: File, keep: (String) -> Boolean) {
        target.mkdirs()
        val sink = TarSink(target, keep)
        try {
            FileInputStream(archive).buffered(64 * 1024).use { input ->
                Bzip2.decompress(input, sink)
            }
        } finally {
            sink.close()
        }
    }

    private class TarSink(
        private val target: File,
        private val keep: (String) -> Boolean,
    ) : OutputStream() {
        private val header = ByteArray(BLOCK)
        private var headerLength = 0
        private var dataRemaining = 0L
        private var paddingRemaining = 0L
        private var current: OutputStream? = null
        private var finished = false

        override fun write(value: Int) {
            write(byteArrayOf(value.toByte()), 0, 1)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            var position = offset
            var remaining = length
            while (remaining > 0 && !finished) {
                if (dataRemaining > 0) {
                    val count = minOf(remaining.toLong(), dataRemaining).toInt()
                    current?.write(buffer, position, count)
                    dataRemaining -= count
                    position += count
                    remaining -= count
                    if (dataRemaining == 0L) closeCurrent()
                } else if (paddingRemaining > 0) {
                    val count = minOf(remaining.toLong(), paddingRemaining).toInt()
                    paddingRemaining -= count
                    position += count
                    remaining -= count
                } else {
                    val count = minOf(remaining, BLOCK - headerLength)
                    System.arraycopy(buffer, position, header, headerLength, count)
                    headerLength += count
                    position += count
                    remaining -= count
                    if (headerLength == BLOCK) {
                        headerLength = 0
                        readHeader()
                    }
                }
            }
        }

        override fun close() {
            closeCurrent()
        }

        private fun readHeader() {
            if (header.all { it == 0.toByte() }) {
                finished = true
                return
            }
            closeCurrent()
            val name = header.text(0, 100)
            val prefix = if (header.text(257, 5) == "ustar") header.text(345, 155) else ""
            val fullName = if (prefix.isEmpty()) name else "$prefix/$name"
            val size = header.octal(124, 12)
            val type = header[156].toInt().toChar()
            val destination = destinationOf(fullName)
            val isFile = type == '0' || type == '\u0000'
            if (type == '5') {
                if (destination != null) destination.mkdirs()
            } else if (isFile && destination != null && keep(fullName)) {
                destination.parentFile?.mkdirs()
                if (destination.isDirectory) {
                    throw IOException("Tar entry is a directory: $fullName")
                }
                current = FileOutputStream(destination)
                dataRemaining = size
                paddingRemaining = paddingFor(size)
            } else {
                dataRemaining = size
                paddingRemaining = paddingFor(size)
            }
        }

        private fun destinationOf(fullName: String): File? {
            if (fullName.startsWith('/') || fullName.contains('\u0000')) {
                throw IOException("Tar entry has an absolute path: $fullName")
            }
            val parts = fullName.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty()) return null
            if (parts.any { it == ".." }) throw IOException("Tar entry escapes the target: $fullName")
            // Model archives wrap everything in one named directory; keep the
            // model files directly in the model directory.
            val relative = if (parts.size > 1) parts.drop(1) else parts
            if (relative.isEmpty()) return null
            val destination = File(target, relative.joinToString(File.separator))
            if (!destination.canonicalPath.startsWith(target.canonicalPath + File.separator)) {
                throw IOException("Tar entry escapes the target: $fullName")
            }
            return destination
        }

        private fun paddingFor(size: Long): Long {
            val remainder = size % BLOCK
            return if (remainder == 0L) 0 else BLOCK - remainder
        }

        private fun closeCurrent() {
            current?.close()
            current = null
        }
    }

    private fun ByteArray.text(offset: Int, length: Int): String =
        String(this, offset, length, Charsets.UTF_8).substringBefore('\u0000').trim()

    private fun ByteArray.octal(offset: Int, length: Int): Long {
        val value = text(offset, length)
        if (value.isEmpty()) return 0
        return try {
            value.toLong(8)
        } catch (_: NumberFormatException) {
            throw IOException("Invalid tar size field: $value")
        }
    }

    private const val BLOCK = 512
}
