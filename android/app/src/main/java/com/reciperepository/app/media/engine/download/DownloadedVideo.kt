package com.reciperepository.app.media.engine.download

import java.io.File

/**
 * The files a download left in the work directory. yt-dlp is never asked to
 * merge streams, so audio and video may be separate: decode [audio] for
 * speech, and [video] for frames and dish photos. A progressive download
 * carries both, in which case [audio] is null and [video] is decodable.
 */
data class DownloadedVideo(
    val video: File?,
    val audio: File?,
    val metadataJson: String?,
    val durationSeconds: Long?,
) {
    /** The file whose audio track the decoder should read. */
    val audioSource: File? get() = audio ?: video
}
