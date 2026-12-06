package com.reciperepository.app.data.repo

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * JPEGs on disk, under filesDir/images. Room stores only the bare file name;
 * the repositories delete a file after the transaction that drops its row
 * commits.
 */
class ImageStore(context: Context) {

    private val root = File(context.filesDir, "images")

    /** Writes [jpeg] as a new file and returns its file name. */
    suspend fun store(jpeg: ByteArray): String = withContext(Dispatchers.IO) {
        root.mkdirs()
        val name = "${UUID.randomUUID()}.jpg"
        val file = File(root, name)
        try {
            file.writeBytes(jpeg)
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
        name
    }

    /** The file named [name], or null for anything that is not a bare file name in this store. */
    fun file(name: String): File? {
        if (name.isEmpty() || name == "." || name == ".." || name != File(name).name) return null
        val file = File(root, name)
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        return file.takeIf { runCatching { it.canonicalFile.parentFile }.getOrNull() == canonicalRoot }
    }

    suspend fun read(name: String): ByteArray? = withContext(Dispatchers.IO) {
        file(name)?.takeIf { it.isFile }?.readBytes()
    }

    /** Deletes the files that exist; a missing or foreign name is ignored. */
    suspend fun delete(names: Collection<String>) = withContext(Dispatchers.IO) {
        names.distinct().forEach { file(it)?.delete() }
    }
}
