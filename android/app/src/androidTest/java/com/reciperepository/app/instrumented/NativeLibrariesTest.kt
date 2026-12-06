package com.reciperepository.app.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.reciperepository.app.media.engine.stt.NativeLibraries
import com.reciperepository.app.media.engine.stt.SherpaSpeechToText
import com.reciperepository.app.media.engine.stt.SttModel
import java.io.File
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * sherpa-onnx's native libraries load from the APK's lib directory on a real
 * device. A missing model must surface as the library's own exception, not an
 * UnsatisfiedLinkError or a native crash.
 */
@RunWith(AndroidJUnit4::class)
class NativeLibrariesTest {

    @Test
    fun loadsFromTheApkAndRejectsAMissingModelWithAnException() {
        NativeLibraries.load(null)
        val missing = File(appContext.cacheDir, "stt-missing")
        val error = assertThrows(IllegalArgumentException::class.java) {
            SherpaSpeechToText(SttModel.Default, missing, File(missing, "silero_vad.onnx"))
        }
        assertTrue("unexpected error: ${error.message}", error.message.orEmpty().contains("Vad"))
    }
}
