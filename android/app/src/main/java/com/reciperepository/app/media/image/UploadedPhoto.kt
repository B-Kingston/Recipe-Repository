package com.reciperepository.app.media.image

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.reciperepository.app.domain.AppError
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The longer side of every stored photo, as the server normalises uploads. */
const val MAX_PHOTO_SIDE = 1280

private const val JPEG_QUALITY = 85

/**
 * A picked photo as the JPEG the app stores: decoded (EXIF orientation applied),
 * scaled to at most [MAX_PHOTO_SIDE] on its longer side, and re-encoded. Re-encoding
 * drops every metadata block, so a camera photo's location never reaches storage.
 * Port of the server's ffmpeg upload normalisation (recipes.rs `normalize_upload_jpeg`).
 */
suspend fun normalizedPhotoJpeg(resolver: ContentResolver, uri: Uri): ByteArray =
    withContext(Dispatchers.IO) { normalizedJpeg(ImageDecoder.createSource(resolver, uri)) }

/**
 * The same normalisation for photo bytes already in memory, such as one carried in an
 * import file. Dish photos and note photos share it, as the app does for uploads.
 */
suspend fun normalizedPhotoJpeg(raw: ByteArray): ByteArray =
    withContext(Dispatchers.IO) { normalizedJpeg(ImageDecoder.createSource(ByteBuffer.wrap(raw))) }

/** A camera photo written to a private file, decoded and re-encoded like a picked one. */
suspend fun normalizedPhotoJpeg(file: File): ByteArray =
    withContext(Dispatchers.IO) { normalizedJpeg(ImageDecoder.createSource(file)) }

private fun normalizedJpeg(source: ImageDecoder.Source): ByteArray {
    val bitmap = runCatching {
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longer = max(info.size.width, info.size.height)
            if (longer > MAX_PHOTO_SIDE) {
                val scale = MAX_PHOTO_SIDE.toFloat() / longer
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrElse { throw AppError.BadRequest("That file is not an image this app can process.") }
    return ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        bitmap.recycle()
        out.toByteArray()
    }
}
