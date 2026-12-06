package com.reciperepository.app.media.engine

/**
 * Limits shared by the on-device media engines, ported from src/media.rs so
 * every channel analyses the same span of a video.
 */

/** Local analysis never looks past this many seconds of a video. */
const val MAX_MEDIA_SECONDS: Long = 300

/** Ceiling for one download, enforced by yt-dlp and re-checked afterwards. */
const val MAX_DOWNLOAD_BYTES: Long = 60L * 1024 * 1024

/** Ceiling for all files of one download (server: MAX_DOWNLOAD_DIR_BYTES). */
const val MAX_DOWNLOAD_DIR_BYTES: Long = 160L * 1024 * 1024

/** Ceiling for retained OCR candidate frames (server: MAX_FRAMES_BYTES). */
const val MAX_FRAMES_BYTES: Long = 128L * 1024 * 1024

/** A page this large is not a social post page; give up on its metadata. */
const val HTML_MAX_BYTES: Long = 4L * 1024 * 1024

/** Titles and captions are stored no longer than this. */
const val DESCRIPTION_MAX_CHARS: Int = 20_000

/** Cadence at which cheap OCR candidate frames are sampled. */
const val OCR_SCAN_HZ: Double = 4.0

/** OCR cadence of the steady grid. */
const val OCR_BASE_HZ: Double = 1.0

/** A sample is a cut when its luma change is this multiple of the local median. */
const val OCR_CUT_RATIO: Double = 2.0

/** Half-width of the median window used for cut detection, in seconds. */
const val OCR_CUT_WINDOW_SECONDS: Double = 1.0

/** Peaks below this luma change are sensor noise, whatever the median says. */
const val OCR_CUT_MIN_YDIF: Double = 1.0

/** Width of each sampled screenshot before OCR. */
const val OCR_FRAME_WIDTH: Int = 768
