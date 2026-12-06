package com.reciperepository.app.media.engine

import android.content.Context
import com.reciperepository.app.media.engine.audio.AudioDecoder
import com.reciperepository.app.media.engine.stt.SherpaSpeechToText
import com.reciperepository.app.media.engine.stt.SttModel
import com.reciperepository.app.media.engine.stt.SttModelManager
import java.io.File
import kotlinx.coroutines.runBlocking

/**
 * Manual instrumented smoke test for the media engines. The app declares no
 * androidTest test dependencies yet, so this is a plain class rather than a
 * JUnit test: a future runner constructs it with the instrumentation context
 * and calls [run] on a device with the speech model installed.
 */
class MediaEnginesSmokeTest(private val context: Context) {

    fun run() = runBlocking {
        val warnings = mutableListOf<String>()
        val clip = copyBundledClip()
        val samples = AudioDecoder().decode(clip, warnings)
        check(samples.size == 3 * 16_000) {
            "expected 3 s of 16 kHz audio, got ${samples.size} samples: ${warnings.joinToString()}"
        }
        check(samples.all { it in -1f..1f }) { "decoded samples are out of range" }

        val model = SttModel.Default
        val manager = SttModelManager(context.filesDir)
        if (!manager.isInstalled(model)) return@runBlocking
        val speech = SherpaSpeechToText(model, manager.modelDir(model), manager.vadFile)
        try {
            speech.transcribe(samples, warnings)
        } finally {
            speech.close()
        }
    }

    private fun copyBundledClip(): File {
        val dir = File(context.cacheDir, "media-smoke").apply { mkdirs() }
        val clip = File(dir, "smoke.wav")
        context.assets.open("media/engine/smoke.wav").use { input ->
            clip.outputStream().use { output -> input.copyTo(output) }
        }
        return clip
    }
}
