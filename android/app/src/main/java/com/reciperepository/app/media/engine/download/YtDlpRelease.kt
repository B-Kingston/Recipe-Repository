package com.reciperepository.app.media.engine.download

/** One yt-dlp release, identified by its exact upstream artifact and digest. */
data class YtDlpRelease(val version: String, val url: String, val sha256: String)

/**
 * The yt-dlp release the app installs.
 *
 * This is the server's pin (`yt-dlp==2026.8.19` in the root Dockerfile);
 * bump the two together. The digest is from that release's SHA2-256SUMS on
 * GitHub, and the URL keeps the zero-padded tag GitHub uses.
 */
val PinnedYtDlp = YtDlpRelease(
    version = "2026.08.19",
    url = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.08.19/yt-dlp",
    sha256 = "1fa6733c37ea6fb51c99ad8fe785e7b7e5f3246c9b980230329d4fb72ed8d4d6",
)

/** The warning an import shows when the pinned install failed and the old binary stayed. */
internal const val YT_DLP_UPDATE_WARNING =
    "The video downloader could not be updated; the installed version was used."
