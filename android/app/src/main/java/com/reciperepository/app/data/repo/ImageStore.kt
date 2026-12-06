package com.reciperepository.app.data.repo

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * JPEGs on disk, under filesDir/images. Room only ever stores the path; the
 * repositories delete a file after the transaction that drops its row commits.
 */
class ImageStore(context: Context) {

    private val root = File(context.filesDir, "images")

    /** Writes [jpeg] as a new file and returns its absolute path. */
    suspend fun store(jpeg: ByteArray): String = withContext(Dispatchers.IO) {
        root.mkdirs()
        val file = File(root, "${UUID.randomUUID()}.jpg")
        try {
            file.writeBytes(jpeg)
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
        file.absolutePath
    }

    /** The file at [path], or null for a path outside this store. */
    fun file(path: String): File? {
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        return file.takeIf { it.parentFile == canonicalRoot }
    }

    suspend fun read(path: String): ByteArray? = withContext(Dispatchers.IO) {
        file(path)?.takeIf { it.isFile }?.readBytes()
    }

    /** Deletes the files that exist; a missing or foreign path is ignored. */
    suspend fun delete(paths: Collection<String>) = withContext(Dispatchers.IO) {
        paths.distinct().forEach { file(it)?.delete() }
    }
}
