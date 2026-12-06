package com.reciperepository.app.media.engine.stt

/**
 * The selectable on-device speech recognisers, in the order the settings
 * screen should offer them. Moonshine is the default because it is the
 * smallest; Parakeet is the most accurate and needs roughly a gigabyte of RAM.
 */
enum class SttModel(
    val id: String,
    val title: String,
    val detail: String,
    /** Bytes to download for the packed release archive. */
    val downloadBytes: Long,
    /** Installed size of the int8 files the app keeps, in bytes. */
    val installedSizeBytes: Long,
    val memoryHint: String? = null,
    internal val archiveUrl: String,
    /** SHA-256 from the release's `checksum.txt` asset. */
    internal val archiveSha256: String,
    internal val files: List<String>,
) {
    Moonshine(
        id = "moonshine-base",
        title = "Moonshine base",
        detail = "English. Fast and the smallest download.",
        downloadBytes = 250_807_309,
        installedSizeBytes = 286_929_760,
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-moonshine-base-en-int8.tar.bz2",
        archiveSha256 = "21870cecaa2e44e4e2bf63e02d1072bed183ccd10284871353bd9d24dad14e5e",
        files = listOf(
            "preprocess.onnx",
            "encode.int8.onnx",
            "uncached_decode.int8.onnx",
            "cached_decode.int8.onnx",
            "tokens.txt",
        ),
    ),
    WhisperSmall(
        id = "whisper-small",
        title = "Whisper small",
        detail = "Multilingual. Slower, but reads many languages.",
        downloadBytes = 639_387_718,
        installedSizeBytes = 375_485_327,
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-whisper-small.tar.bz2",
        archiveSha256 = "486a46afbb7ba798507190ffe02fea2dd726049af212e774537efac6afb210a6",
        files = listOf("small-encoder.int8.onnx", "small-decoder.int8.onnx", "small-tokens.txt"),
    ),
    Parakeet(
        id = "parakeet-tdt-0.6b-v3",
        title = "Parakeet TDT 0.6B v3",
        detail = "Best accuracy. English and European languages.",
        downloadBytes = 487_211_443,
        installedSizeBytes = 670_576_784,
        memoryHint = "Parakeet needs about 1 GB of free memory while transcribing.",
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
        archiveSha256 = "1495e91b59d7fc53ddca91f3431758ec99f8fa253fdb0e1e851be0f72b14b0f9",
        files = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
    ),
    ;

    companion object {
        val Default: SttModel = Moonshine
    }
}
