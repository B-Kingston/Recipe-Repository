package com.reciperepository.app.ui.transfer

import android.content.ContentResolver
import android.net.Uri
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.domain.TransferRead
import com.reciperepository.app.domain.encodeTransfer
import com.reciperepository.app.domain.normalizePhotos
import com.reciperepository.app.domain.readTransfer
import com.reciperepository.app.media.image.normalizedPhotoJpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * Writes the export of every recipe, or just [recipeId], to the document at [uri] and
 * returns how many recipes it holds.
 */
internal suspend fun ContentResolver.writeExport(
    recipes: RecipeRepository,
    uri: Uri,
    recipeId: String? = null,
): Int {
    val library = recipes.exportRecipes(recipeId)
    withContext(Dispatchers.IO) {
        val stream = openOutputStream(uri, "wt") ?: throw FileNotFoundException("No stream for $uri")
        stream.use { it.write(encodeTransfer(library).toByteArray(Charsets.UTF_8)) }
    }
    return library.size
}

/** The largest import file read: the same 64 MiB limit the web app enforces. */
private const val MAX_IMPORT_BYTES = 64 * 1024 * 1024

private const val IMPORT_TOO_LARGE = "The import could not be read. Files are limited to 64 MiB."
private const val NOT_UTF8 = "The file is not UTF-8 text."

/**
 * Reads and checks the import file at [uri] (UTF-8 JSON). Once every JSON check has passed,
 * the photos in it are normalised as uploaded photos are, off the main thread.
 */
internal suspend fun ContentResolver.readImport(uri: Uri): TransferRead =
    withContext(Dispatchers.IO) {
        val stream = openInputStream(uri) ?: throw FileNotFoundException("No stream for $uri")
        val bytes = ByteArrayOutputStream()
        stream.use { input ->
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) break
                if (bytes.size() + count > MAX_IMPORT_BYTES) {
                    return@withContext TransferRead.Rejected(listOf(IMPORT_TOO_LARGE))
                }
                bytes.write(chunk, 0, count)
            }
        }
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (error: CharacterCodingException) {
            return@withContext TransferRead.Rejected(listOf(NOT_UTF8))
        }
        when (val read = readTransfer(text)) {
            is TransferRead.Recipes -> normalizePhotos(read.recipes) { normalizedPhotoJpeg(it) }
            is TransferRead.Rejected -> read
        }
    }
