package org.hello.reader.core.engine.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AudioPlaybackControllerDeviceTest {
    @Test
    fun anEmptyMediaSessionCannotReportAnAudioPosition() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val trackFile = File.createTempFile("adopted-track", ".mp3", context.cacheDir)
        val tracks = listOf(AudioTrackItem(trackFile, trackFile.name, 0L, 60_000L))
        lateinit var controller: Media3AudioPlaybackController
        instrumentation.runOnMainSync {
            controller = Media3AudioPlaybackController(context)
            controller.adoptTracks(tracks)
        }
        try {
            withTimeout(10_000) {
                var connected = false
                while (!connected) {
                    instrumentation.runOnMainSync { connected = controller.isPlaybackRequested() != null }
                    if (!connected) delay(50)
                }
            }
            instrumentation.runOnMainSync {
                controller.stop()
                controller.adoptTracks(tracks)
                assertNull(controller.currentPositionMs())
            }
        } finally {
            instrumentation.runOnMainSync { controller.release() }
            trackFile.delete()
        }
    }
}
