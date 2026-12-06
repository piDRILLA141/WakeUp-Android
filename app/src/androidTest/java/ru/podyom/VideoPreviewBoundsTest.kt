package ru.podyom

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.podyom.ui.AlarmVideoSurface
import ru.podyom.ui.PodyomTheme
import ru.podyom.ui.ToggleRow
import java.io.File

@RunWith(AndroidJUnit4::class)
class VideoPreviewBoundsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver

    private fun fixture(asset: String): Uri {
        val metadata = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "podyom-$asset.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, metadata))
        instrumentation.context.assets.open("media/$asset.mp4").use { input ->
            requireNotNull(resolver.openOutputStream(uri)).use { output -> input.copyTo(output) }
        }
        return uri
    }

    private fun bitmap(name: String, valid: (Bitmap) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        do {
            val image = instrumentation.uiAutomation.takeScreenshot()
            if (image != null) {
                try {
                    if (valid(image)) {
                        val destination = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
                            ?.let(::File) ?: context.filesDir
                        val folder = File(destination, "preview-evidence").apply { mkdirs() }
                        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        return
                    }
                } finally { image.recycle() }
            }
            SystemClock.sleep(120)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Incorrect video pixels or overflow in $name")
    }

    @Test fun fillAndFitStayInsideTheSameViewportWhileControlsAndScrollRemainUsable() {
        val uri = mutableStateOf<Uri?>(null)
        val fit = mutableStateOf(false)
        val decoderFailed = mutableStateOf(false)
        val clips = linkedMapOf("portrait" to fixture("portrait"), "landscape" to fixture("landscape"),
            "square" to fixture("video-test"))
        val before = Thread.getAllStackTraces().keys
        try {
            compose.setContent {
                PodyomTheme(false) {
                    CompositionLocalProvider(LocalContentColor provides androidx.compose.ui.graphics.Color.White) {
                        Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)
                            .verticalScroll(rememberScrollState()).padding(16.dp)) {
                            TextButton(onClick = { uri.value = null }) { Text("Закрыть предпросмотр") }
                            Box(Modifier.width(216.dp).height(128.dp).testTag("video-viewport")) {
                                uri.value?.let { source ->
                                    androidx.compose.runtime.key(source) {
                                        AlarmVideoSurface(source, fit.value, Modifier.matchParentSize()) { decoderFailed.value = true }
                                    }
                                }
                            }
                            ToggleRow("Уместить видео целиком", fit.value) { fit.value = it }
                            Spacer(Modifier.height(600.dp))
                            TextButton(onClick = { uri.value = null }) { Text("Убрать видео") }
                        }
                    }
                }
            }
            for ((shape, source) in clips) {
                compose.runOnIdle { fit.value = false; uri.value = source }
                val viewport = compose.onNodeWithTag("video-viewport")
                val bounds = viewport.fetchSemanticsNode().boundsInWindow
                val offset = compose.activity.window.decorView.let { decor ->
                    val screen = IntArray(2)
                    val window = IntArray(2)
                    compose.runOnIdle { decor.getLocationOnScreen(screen); decor.getLocationInWindow(window) }
                    (screen[0] - window[0]) to (screen[1] - window[1])
                }
                val left = bounds.left.toInt() + offset.first
                val top = bounds.top.toInt() + offset.second
                val right = bounds.right.toInt() + offset.first
                val bottom = bounds.bottom.toInt() + offset.second
                val centerX = (left + right) / 2
                val centerY = (top + bottom) / 2
                val inset = 6
                for (fitMode in listOf(false, true)) {
                    if (fitMode) compose.onNodeWithText("Уместить видео целиком").assertIsDisplayed().performClick()
                    assertEquals(bounds, viewport.fetchSemanticsNode().boundsInWindow)
                    bitmap("$shape-${if (fitMode) "fit" else "fill"}") { image ->
                        fun red(x: Int, y: Int): Boolean {
                            val pixel = image.getPixel(x, y)
                            return Color.red(pixel) > 160 && Color.green(pixel) < 70 && Color.blue(pixel) < 70
                        }
                        val contained = (left + inset until right - inset step 8).all { x ->
                            !red(x, top - inset) && !red(x, bottom + inset)
                        } && (top + inset until bottom - inset step 8).all { y ->
                            !red(left - inset, y) && !red(right + inset, y)
                        }
                        val edgeIsRed = if (shape == "landscape") red(centerX, top + inset) else red(left + inset, centerY)
                        red(centerX, centerY) && contained && edgeIsRed == !fitMode
                    }
                    val workers = Thread.getAllStackTraces().keys.filter { it !in before && it.name == "alarm-video" }
                    assertEquals(1, workers.size)
                    if (!fitMode) compose.runOnIdle { assertFalse(decoderFailed.value) }
                }
                val worker = Thread.getAllStackTraces().keys.single { it !in before && it.name == "alarm-video" }
                repeat(3) { compose.onNodeWithText("Уместить видео целиком").performClick() }
                assertSame(worker, Thread.getAllStackTraces().keys.single { it !in before && it.name == "alarm-video" })
                compose.onNodeWithText("Убрать видео").performScrollTo().assertIsDisplayed()
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                compose.runOnIdle { assertNull("The removal action must close the preview", uri.value) }
                worker.join(5000)
                assertFalse("The decoder worker for $shape must stop after removal", worker.isAlive)
                compose.onNodeWithText("Закрыть предпросмотр").performScrollTo().assertIsDisplayed()
            }
        } finally { clips.values.forEach { resolver.delete(it, null, null) } }
    }
}
