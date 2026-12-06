package com.reciperepository.app.media.engine.stt

import java.io.File

/**
 * Loads sherpa-onnx's native libraries in dependency order before any of its
 * API classes are touched. Their Kotlin companions call
 * `System.loadLibrary("sherpa-onnx-jni")` on class load, which is a no-op once
 * the library is already mapped here — so [load] must be called first.
 *
 * With a null directory the libraries come from the APK's lib directory. A
 * non-null directory is for a downloaded import pack that ships its own
 * copies; Android may refuse arbitrary app-writable paths on newer releases,
 * which is the pack's concern.
 */
object NativeLibraries {
    @Volatile private var loaded = false

    @Synchronized
    fun load(directory: File?) {
        if (loaded) return
        for (name in Libraries) {
            if (directory == null) {
                System.loadLibrary(name)
            } else {
                System.load(File(directory, "lib$name.so").absolutePath)
            }
        }
        loaded = true
    }

    private val Libraries = listOf("onnxruntime", "sherpa-onnx-c-api", "sherpa-onnx-jni")
}
