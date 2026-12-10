package ru.podyom

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.podyom.ui.MutedVideoView
import ru.podyom.ui.readableVideo

@RunWith(AndroidJUnit4::class)
class AlarmVideoTest {
    @Test fun decoderDisplaysLocalVideoAndReleasesItOnRemoval() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, "podyom-test.mp4")
            put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        }
        val uri = requireNotNull(resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        try {
            instrumentation.context.assets.open("media/video-test.mp4").use { input ->
                requireNotNull(resolver.openOutputStream(uri)).use { output -> input.copyTo(output) }
            }
            androidx.test.core.app.ActivityScenario.launch(ru.podyom.ui.MainActivity::class.java).use { scenario ->
                lateinit var view: MutedVideoView
                val failed = java.util.concurrent.atomic.AtomicBoolean(false)
                scenario.onActivity { activity ->
                    view = MutedVideoView(activity, uri, true) { failed.set(true) }
                    activity.setContentView(view)
                }
                var rendered = false
                var color = 0
                var timestamp = 0L
                val end = android.os.SystemClock.elapsedRealtime() + 15_000
                while (!rendered && !failed.get() && android.os.SystemClock.elapsedRealtime() < end) {
                    instrumentation.runOnMainSync { timestamp = view.surfaceTexture?.timestamp ?: 0L }
                    // Capture the composed window. A scaled TextureView readback can include the fit transform twice.
                    if (timestamp > 0) {
                        val frame = instrumentation.uiAutomation.takeScreenshot()
                        if (frame != null) {
                            color = frame.getPixel(frame.width / 2, frame.height / 2)
                            rendered = android.graphics.Color.red(color) > 160 &&
                                android.graphics.Color.green(color) < 70 && android.graphics.Color.blue(color) < 70
                            frame.recycle()
                        }
                    }
                    if (!rendered) android.os.SystemClock.sleep(120)
                }
                scenario.onActivity { activity -> view.close(); activity.setContentView(android.view.View(activity)) }
                assertTrue("Expected a visible red frame, color=${Integer.toHexString(color)}, timestamp=$timestamp, decoderFailed=${failed.get()}", rendered)
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun missingDocumentFallsBackAndWorkerIsBoundToThePreviewSurface() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val missing = Uri.parse("content://ru.podyom.missing/video")
        assertNull(context.readableVideo(missing.toString()))
        assertNull(context.readableVideo("https://example.invalid/video"))
        val before = Thread.getAllStackTraces().keys
        instrumentation.runOnMainSync {
            val view = MutedVideoView(context, missing, false) {}
            assertTrue(Thread.getAllStackTraces().keys.none { it !in before && it.name == "alarm-video" })
            view.close()
            view.close()
        }
        val unavailable = java.util.concurrent.CountDownLatch(1)
        androidx.test.core.app.ActivityScenario.launch(ru.podyom.ui.MainActivity::class.java).use { scenario ->
            lateinit var view: MutedVideoView
            scenario.onActivity { activity ->
                view = MutedVideoView(activity, missing, false) { unavailable.countDown() }
                activity.setContentView(view)
            }
            assertTrue("The missing document must notify the caller", unavailable.await(8, java.util.concurrent.TimeUnit.SECONDS))
            val worker = Thread.getAllStackTraces().keys.single { it !in before && it.name == "alarm-video" }
            scenario.onActivity { activity ->
                view.close()
                view.close()
                activity.setContentView(android.view.View(activity))
            }
            worker.join(3000)
            assertFalse(worker.isAlive)
        }
    }
}
