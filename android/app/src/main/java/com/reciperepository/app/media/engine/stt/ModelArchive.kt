package com.reciperepository.app.media.engine.stt

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * Extracts the needed files from a sherpa-onnx model archive. The release
 * archives wrap everything in one top-level directory; entries are stored
 * directly in the model directory. Links are skipped and any entry that would
 * escape [target] aborts the installation.
 */
internal object ModelArchive {

    fun extract(archive: File, target: File, keep: (String) -> Boolean) {
        target.mkdirs()
        FileInputStream(archive).buffered(64 * 1024).use { file ->
            BZip2CompressorInputStream(file).use { compressed ->
                TarArchiveInputStream(compressed).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        if (!entry.isFile) continue
                        if (!keep(entry.name)) continue
                        val relative = relativePath(entry.name)
                        val destination = File(target, relative)
                        if (!destination.canonicalPath.startsWith(target.canonicalPath + File.separator)) {
                            throw IOException("Model archive entry escapes the target: ${entry.name}")
                        }
                        destination.parentFile?.mkdirs()
                        destination.outputStream().use { output -> tar.copyTo(output) }
                    }
                }
            }
        }
    }

    private fun relativePath(name: String): String {
        if (name.startsWith('/') || name.contains('\u0000')) {
            throw IOException("Model archive entry has an absolute path: $name")
        }
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) {
            throw IOException("Model archive entry escapes the target: $name")
        }
        val relative = parts.drop(1)
        if (relative.isEmpty()) throw IOException("Model archive entry has no name: $name")
        return relative.joinToString("/")
    }
}
