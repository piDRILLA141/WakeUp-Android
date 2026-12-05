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
                val end = android.os.SystemClock.elapsedRealtime() + 8000
                while (!rendered && !failed.get() && android.os.SystemClock.elapsedRealtime() < end) {
                    instrumentation.runOnMainSync {
                        val frame = view.getBitmap(4, 4)
                        if (frame != null) {
                            rendered = android.graphics.Color.red(frame.getPixel(2, 2)) > 160
                            frame.recycle()
                        }
                    }
                    android.os.SystemClock.sleep(80)
                }
                scenario.onActivity { activity -> view.close(); activity.setContentView(android.view.View(activity)) }
                assertTrue("Decoder must render the red test frame", rendered)
            }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun missingDocumentFallsBackAndClosingPreviewReleasesWorker() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val missing = Uri.parse("content://ru.podyom.missing/video")
        assertNull(context.readableVideo(missing.toString()))
        assertNull(context.readableVideo("https://example.invalid/video"))
        val before = Thread.getAllStackTraces().keys
        lateinit var worker: Thread
        instrumentation.runOnMainSync {
            val view = MutedVideoView(context, missing, false) {}
            worker = Thread.getAllStackTraces().keys.single { it !in before && it.name == "alarm-video" }
            view.close()
            view.close()
        }
        worker.join(3000)
        assertFalse(worker.isAlive)
    }
}
