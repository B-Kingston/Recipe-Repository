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
    /** Rough installed size for the storage UI. */
    val approximateBytes: Long,
    val memoryHint: String? = null,
    internal val archiveUrl: String,
    internal val archiveBytes: Long,
    internal val files: List<String>,
) {
    Moonshine(
        id = "moonshine-base",
        title = "Moonshine base",
        detail = "English. Fast and the smallest download.",
        approximateBytes = 287L * 1024 * 1024,
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-moonshine-base-en-int8.tar.bz2",
        archiveBytes = 250_807_309,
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
        approximateBytes = 375L * 1024 * 1024,
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-whisper-small.tar.bz2",
        archiveBytes = 639_387_718,
        files = listOf("small-encoder.int8.onnx", "small-decoder.int8.onnx", "small-tokens.txt"),
    ),
    Parakeet(
        id = "parakeet-tdt-0.6b-v3",
        title = "Parakeet TDT 0.6B v3",
        detail = "Best accuracy. English and European languages.",
        approximateBytes = 670L * 1024 * 1024,
        memoryHint = "Parakeet needs about 1 GB of free memory while transcribing.",
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
        archiveBytes = 487_211_443,
        files = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
    ),
    ;

    companion object {
        val Default: SttModel = Moonshine
    }
}
