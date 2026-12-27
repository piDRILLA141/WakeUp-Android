package ru.podyom

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.podyom.core.*
import ru.podyom.data.row
import ru.podyom.ringing.AlarmPanel
import ru.podyom.ringing.RingingActivity
import ru.podyom.ui.AlarmVideoSurface
import ru.podyom.ui.MainActivity
import ru.podyom.ui.PodyomTheme
import ru.podyom.ui.SetSystemBarAppearance
import ru.podyom.wakecheck.CheckRoute
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class DawnScreenVisualTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as App

    private data class WindowGeometry(val left: Int, val top: Int, val safeTop: Int, val safeBottom: Int, val density: Float) {
        fun x(local: Float) = left + local.roundToInt()
        fun y(local: Float) = top + local.roundToInt()
    }

    private fun <T : ComponentActivity> geometry(scenario: ActivityScenario<T>, light: Boolean): WindowGeometry {
        lateinit var result: WindowGeometry
        scenario.onActivity { activity ->
            val decor: View = activity.window.decorView
            val decorScreen = IntArray(2)
            val decorWindow = IntArray(2)
            decor.getLocationOnScreen(decorScreen)
            decor.getLocationInWindow(decorWindow)
            val insets = requireNotNull(ViewCompat.getRootWindowInsets(decor)).getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val controller = WindowCompat.getInsetsController(activity.window, decor)
            assertEquals("Status bar icons must follow the app theme", light, controller.isAppearanceLightStatusBars)
            assertEquals(light, controller.isAppearanceLightNavigationBars)
            assertTrue("The screenshot must exercise a real status-bar inset", insets.top > 0)
            result = WindowGeometry(decorScreen[0] - decorWindow[0], decorScreen[1] - decorWindow[1],
                decorScreen[1] + insets.top, decorScreen[1] + decor.height - insets.bottom, decor.resources.displayMetrics.density)
        }
        return result
    }

    private fun closeColor(actual: Int, expected: Int, tolerance: Int = 6): Boolean =
        abs(Color.red(actual) - Color.red(expected)) <= tolerance &&
            abs(Color.green(actual) - Color.green(expected)) <= tolerance &&
            abs(Color.blue(actual) - Color.blue(expected)) <= tolerance

    private fun screenshot(name: String, matches: (Bitmap) -> Boolean) {
        val destination = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let(::File) ?: app.filesDir
        val folder = File(destination, "dawn-visual").apply { mkdirs() }
        // The app sets insets appearance immediately. System UI renders the icon transition afterward.
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
        val end = SystemClock.elapsedRealtime() + 10_000L
        do {
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            if (bitmap != null) {
                try {
                    val valid = matches(bitmap)
                    if (valid || SystemClock.elapsedRealtime() >= end) {
                        val suffix = if (valid) "" else "-mismatch"
                        File(folder, "$name$suffix.png").outputStream().use {
                            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                        if (valid) return
                    }
                } finally { bitmap.recycle() }
            }
            SystemClock.sleep(120)
        } while (SystemClock.elapsedRealtime() < end)
        fail("Visual reference regions differ on $name")
    }

    private fun waitFor(node: SemanticsNodeInteraction): Rect {
        compose.waitUntil(15_000) { runCatching { node.fetchSemanticsNode(); true }.getOrDefault(false) }
        return node.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
    }

    @Test fun homeRingingAndWakeCheckMatchVisualReferenceRegionsInBothThemes() {
        val nextAt = System.currentTimeMillis() + 21_600_000L
        val time = Instant.ofEpochMilli(nextAt).atZone(ZoneId.systemDefault())
        val plan = AlarmPlan("visual-home", hour = time.hour, minute = time.minute, oneShotAt = nextAt)
        runBlocking {
            app.settings.seen()
            app.settings.markWakeSessionsSeen()
            app.settings.clock24(true)
            app.engine.save(plan, PrivateAlarm(title = "Новое утро"))
        }
        try {
            for (light in listOf(false, true)) {
                val theme = if (light) "light" else "dark"
                runBlocking { app.settings.light(light) }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    val art = waitFor(compose.onNodeWithTag("home-landscape"))
                    val countdown = waitFor(compose.onNodeWithTag("next-alarm-countdown"))
                    compose.onNodeWithTag("next-alarm-countdown").assertTextContains("Через", substring = true)
                    val geom = geometry(scenario, light)
                    assertTrue(geom.y(countdown.top) >= geom.safeTop)
                    assertTrue(countdown.bottom <= art.top)
                    assertEquals(64f, art.height / geom.density, 1f)
                    val sky = if (light) Color.rgb(214, 232, 223) else Color.rgb(39, 61, 67)
                    val sun = if (light) Color.rgb(255, 230, 167) else Color.rgb(228, 204, 158)
                    screenshot("home-$theme") { bitmap ->
                        val seamX = geom.x(art.left + art.width * .32f)
                        val sunX = geom.x(art.left + art.width * .72f)
                        val sunY = geom.y(art.top + art.height * .32f)
                        closeColor(bitmap.getPixel(seamX, geom.y(art.top) - 2), sky) &&
                            closeColor(bitmap.getPixel(seamX, geom.y(art.top) + 2), sky) &&
                            closeColor(bitmap.getPixel(sunX, sunY), sun)
                    }
                    val dateText = "Следующий звонок ·"
                    compose.onNodeWithTag("home-content").performScrollToNode(hasText(dateText, substring = true))
                    val date = waitFor(compose.onNodeWithText(dateText, substring = true, useUnmergedTree = true))
                    val create = waitFor(compose.onNodeWithContentDescription("Создать будильник"))
                    assertTrue("The date must wrap before the floating add button", date.right <= create.left)
                }
                checkAlarmScreen(light, theme, check = false)
                checkAlarmScreen(light, theme, check = true)
            }
        } finally {
            runBlocking { app.engine.delete(plan.id) }
        }
    }

    private fun checkAlarmScreen(light: Boolean, theme: String, check: Boolean) {
        val now = System.currentTimeMillis()
        val state = if (check) RunState.WAKE_CHECK_ACTIVE else RunState.RINGING
        val run = AlarmRun(UUID.randomUUID().toString(), AlarmPlan("visual-ringing", independent = true),
            now, state = state, eventAt = now + 100_000L, deadline = now + 100_000L, firedAt = now)
        runBlocking { app.runtime.dao().putRun(run.row()) }
        val intent = if (check) CheckRoute(run.checkKey, run.version, "list").intent(app)
            else Intent(app, RingingActivity::class.java).putExtra("runId", run.id)
        try {
            ActivityScenario.launch<RingingActivity>(intent).use { scenario ->
                val label = waitFor(compose.onNodeWithTag("ringing-brand"))
                val button = compose.onNodeWithText(if (check) "ДА, Я ПРОСНУЛСЯ" else "Начать задание")
                val action = waitFor(button)
                if (!check) compose.onNodeWithText("1 задание для бодрого старта").assertExists()
                val geom = geometry(scenario, light)
                val panel = waitFor(compose.onNodeWithTag("alarm-panel"))
                val labelOffset = (label.top - panel.top) / geom.density
                assertTrue("Unexpected header position: $labelOffset dp", labelOffset in 17f..36f)
                assertTrue(action.top > label.bottom)
                assertEquals("Primary action must fit completely on screen", button.fetchSemanticsNode().size.height.toFloat(),
                    action.height, geom.density)
                assertPanelInsets(panel, geom, balanced = !check)
                val screen = if (check) "wake-check" else "ringing"
                screenshot("$screen-$theme") { bitmap ->
                    val background = screenColor(light)
                    val unmarkedTop = closeColor(bitmap.getPixel(geom.x(panel.center.x), geom.safeTop + 4), background)
                    unmarkedTop && roundedCorners(bitmap, panel, geom, light, topOnly = check) { x, y ->
                        closeColor(bitmap.getPixel(x, y), background)
                    }
                }
                if (check) compose.onNodeWithText("Аварийное завершение").performScrollTo().assertIsDisplayed()
            }
        } finally {
            runBlocking { app.engine.update(run.id) { current, time -> WakeMachine.cancel(current, time) } }
        }
    }

    private fun screenColor(light: Boolean) = if (light) Color.rgb(234, 245, 252) else Color.rgb(13, 25, 40)

    private fun assertPanelInsets(panel: Rect, geom: WindowGeometry, balanced: Boolean, minSpare: Float = 0f) {
        val safeHeight = (geom.safeBottom - geom.safeTop) / geom.density
        val spare = (safeHeight - panel.height / geom.density - 32f).coerceAtLeast(0f)
        assertTrue("Fixture free space was $spare dp, expected at least $minSpare dp", spare >= minSpare)
        val expectedGap = 16f + if (balanced) spare * .375f else 0f
        assertEquals("Visible space between safe top and panel", expectedGap,
            (geom.y(panel.top) - geom.safeTop) / geom.density, 1f)
        assertTrue("Panel extends below navigation inset", geom.y(panel.bottom) <= geom.safeBottom)
    }

    private fun roundedCorners(
        bitmap: Bitmap,
        panel: Rect,
        geom: WindowGeometry,
        light: Boolean,
        topOnly: Boolean = false,
        outsideColor: (Int, Int) -> Boolean,
    ): Boolean {
        val surface = if (light) Color.WHITE else Color.rgb(27, 48, 66)
        fun checkCorner(x: Float, y: Float, inwardX: Int, inwardY: Int): Boolean {
            val outside = 4 * geom.density
            val inside = 12 * geom.density
            return outsideColor(geom.x(x + inwardX * outside), geom.y(y + inwardY * outside)) &&
                closeColor(bitmap.getPixel(geom.x(x + inwardX * inside), geom.y(y + inwardY * inside)), surface)
        }
        val roundedTop = checkCorner(panel.left, panel.top, 1, 1) && checkCorner(panel.right, panel.top, -1, 1)
        return roundedTop && (topOnly || (checkCorner(panel.left, panel.bottom, 1, -1) &&
            checkCorner(panel.right, panel.bottom, -1, -1)))
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private val navigationPrefix = "com.android.internal.systemui.navbar."

    private fun navigationOverlay(): String? = shell("cmd overlay list --user 0")
        .lineSequence().map(String::trim).firstOrNull { it.startsWith("[x] $navigationPrefix") }
        ?.substringAfter("[x] ")

    private fun enableNavigation(overlay: String) {
        val output = shell("cmd overlay enable-exclusive --category --user 0 $overlay")
        assertEquals(output, overlay, navigationOverlay())
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
    }

    private fun landscapeClip(): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "podyom-letterbox.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        }
        val uri = requireNotNull(app.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        instrumentation.context.assets.open("media/landscape.mp4").use { input ->
            requireNotNull(app.contentResolver.openOutputStream(uri)).use { output -> input.copyTo(output) }
        }
        return uri
    }

    @Test fun alarmPanelCornersStayVisibleInFitAndFillWithBothNavigationModes() {
        val original = navigationOverlay() ?: navigationPrefix +
            if (shell("settings get secure navigation_mode") == "2") "gestural" else "threebutton"
        val clip = landscapeClip()
        try {
            for ((mode, suffix) in listOf("gestures" to "gestural", "three-buttons" to "threebutton")) {
                enableNavigation(navigationPrefix + suffix)
                for (light in listOf(false, true)) {
                    for ((scale, fitVideo) in listOf("fit" to true, "fill" to false)) {
                        checkVideoPanel(clip, mode, scale, fitVideo, light)
                    }
                }
            }
        } finally {
            app.contentResolver.delete(clip, null, null)
            enableNavigation(original)
        }
    }

    private fun checkVideoPanel(clip: Uri, mode: String, scale: String, fitVideo: Boolean, light: Boolean) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val pressed = mutableStateOf(false)
            scenario.onActivity { activity ->
                activity.enableEdgeToEdge()
                activity.setContent {
                    SetSystemBarAppearance(activity.window, light)
                    PodyomTheme(light) {
                        AlarmPanel(scrollKey = null, balanceVertically = true, video = { modifier ->
                            AlarmVideoSurface(clip, fitVideo, modifier) { error("Video fixture is unavailable") }
                        }) {
                            Text("ПОДЪЁМ")
                            Text("06:00", style = androidx.compose.material3.MaterialTheme.typography.displayLarge)
                            Text("Новое утро")
                            Button(onClick = { pressed.value = true }) { Text("Начать задание") }
                        }
                    }
                }
            }
            val button = compose.onNodeWithText("Начать задание")
            waitFor(button)
            val theme = if (light) "light" else "dark"
            screenshot("ringing-$mode-$scale-$theme") { bitmap ->
                // The system can finish the navigation-mode change during screenshot's idle wait.
                // Measure the actual frame instead of sampling with the previous bar's insets.
                val geom = geometry(scenario, light)
                val panel = waitFor(compose.onNodeWithTag("alarm-panel"))
                assertPanelInsets(panel, geom, balanced = true, minSpare = 40f)
                fun red(x: Int, y: Int) = closeColor(bitmap.getPixel(x, y), Color.RED, tolerance = 20)
                val side = geom.x(panel.left / 2)
                val videoVisible = red(side, (geom.safeTop + geom.safeBottom) / 2)
                val top = bitmap.getPixel(side, geom.y(panel.top) + (4 * geom.density).roundToInt())
                val correctMode = closeColor(top, if (fitVideo) screenColor(light) else Color.RED, tolerance = 20)
                val rounded = roundedCorners(bitmap, panel, geom, light) { x, y ->
                    closeColor(bitmap.getPixel(x, y), bitmap.getPixel(side, y))
                }
                videoVisible && correctMode && rounded
            }
            button.performClick()
            compose.runOnIdle { assertTrue(pressed.value) }
        }
    }
}
