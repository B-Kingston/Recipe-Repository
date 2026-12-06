package com.reciperepository.app.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.reciperepository.app.media.engine.audio.AudioDecoder
import com.reciperepository.app.media.engine.frames.DishPhotoCandidates
import com.reciperepository.app.media.engine.frames.FrameSampler
import com.reciperepository.app.media.engine.ocr.TextRecognizer
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The media engines Android actually runs: MediaCodec audio decode,
 * MediaMetadataRetriever frame sampling, ML Kit OCR, and dish-photo crops.
 *
 * The 4 s fixture is 640x360 H.264 + 44.1 kHz AAC with "2 cups flour" on
 * screen from 0.2-2.6 s and "1 tsp salt" from 2.6-3.9 s. Reproduce from
 * android/ with:
 * docker run --rm -v "$PWD/app/src/main/res/font/geist.ttf:/geist.ttf:ro" -v "$PWD":/w -w /w --entrypoint ffmpeg jrottenberg/ffmpeg:4.4-alpine -y -f lavfi -i "color=c=0xB8503C:s=640x360:r=10:d=4" -f lavfi -i "sine=frequency=440:sample_rate=44100:duration=4" -vf "drawtext=fontfile=/geist.ttf:text='2 cups flour':fontcolor=white:fontsize=64:x=(w-text_w)/2:y=(h-text_h)/2:enable='between(t,0.2,2.6)',drawtext=fontfile=/geist.ttf:text='1 tsp salt':fontcolor=white:fontsize=64:x=(w-text_w)/2:y=(h-text_h)/2:enable='between(t,2.6,3.9)'" -c:v libx264 -profile:v baseline -pix_fmt yuv420p -crf 28 -preset veryslow -c:a aac -b:a 48k -ac 1 -movflags +faststart app/src/androidTest/assets/media/engine/recipe-clip.mp4
 */
@RunWith(AndroidJUnit4::class)
class MediaEnginesTest {

    @Test
    fun decodesAudioReadsTheTextFrameAndCropsDishPhotos() = runBlocking {
        val video = copyAsset(
            "media/engine/recipe-clip.mp4",
            File(appContext.cacheDir, "media/engine/recipe-clip.mp4"),
        )
        val warnings = mutableListOf<String>()

        val samples = AudioDecoder().decode(video, warnings)
        val seconds = samples.size / 16_000.0
        assertTrue("decoded $seconds s: $warnings", abs(seconds - 4.0) < 0.15)
        assertTrue(samples.all { it.isFinite() && it in -1.05f..1.05f })
        assertTrue("the tone is missing", samples.maxOf { abs(it) } > 0.01f)

        val texts = FrameSampler(video).use { sampler ->
            val signals = sampler.sample(warnings)
            assertTrue("no frame signals: $warnings", signals.size >= 8)
            assertTrue(signals.all { it.ydif >= 0.0 && it.seconds < 4.1 })

            val bitmap = checkNotNull(sampler.frameAt(1.0))
            assertTrue(bitmap.width >= 600)
            assertTrue(abs(bitmap.width / bitmap.height.toDouble() - 16.0 / 9.0) < 0.02)
            val recognized = TextRecognizer().use { it.recognize(bitmap, warnings) }
            bitmap.recycle()
            recognized
        }
        assertFalse("the frame was skipped", texts.skipped)
        assertTrue("read '${texts.text}'", texts.text.lowercase().contains("flour"))

        val candidates = DishPhotoCandidates().extract(video, ocrSeconds = listOf(1, 3), durationHint = 4, warnings)
        assertTrue("no dish-photo candidate: $warnings", candidates.isNotEmpty())
        assertTrue(candidates.all { it.jpeg.size > 2 && it.jpeg[0] == 0xFF.toByte() && it.jpeg[1] == 0xD8.toByte() })
    }
}
