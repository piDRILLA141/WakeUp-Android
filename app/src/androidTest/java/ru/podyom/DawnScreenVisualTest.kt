package ru.podyom

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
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
import ru.podyom.ringing.RingingActivity
import ru.podyom.ui.MainActivity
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

    private data class WindowGeometry(val left: Int, val top: Int, val safeTop: Int, val density: Float) {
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
            val top = requireNotNull(ViewCompat.getRootWindowInsets(decor)).getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            val controller = WindowCompat.getInsetsController(activity.window, decor)
            assertEquals("Status bar icons must follow the app theme", light, controller.isAppearanceLightStatusBars)
            assertEquals(light, controller.isAppearanceLightNavigationBars)
            assertTrue("The screenshot must exercise a real status-bar inset", top > 0)
            result = WindowGeometry(decorScreen[0] - decorWindow[0], decorScreen[1] - decorWindow[1],
                decorScreen[1] + top, decor.resources.displayMetrics.density)
        }
        return result
    }

    private fun closeColor(actual: Int, expected: Int, tolerance: Int = 6): Boolean =
        abs(Color.red(actual) - Color.red(expected)) <= tolerance &&
            abs(Color.green(actual) - Color.green(expected)) <= tolerance &&
            abs(Color.blue(actual) - Color.blue(expected)) <= tolerance

    private fun screenshot(name: String, matches: (Bitmap) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10_000L
        do {
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            if (bitmap != null) {
                try {
                    if (matches(bitmap)) {
                        val destination = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
                            ?.let(::File) ?: app.filesDir
                        val folder = File(destination, "dawn-visual").apply { mkdirs() }
                        File(folder, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                        return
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
                val geom = geometry(scenario, light)
                val labelTop = geom.y(label.top)
                val labelOffset = (labelTop - geom.safeTop) / geom.density
                assertTrue("Unexpected header position: $labelOffset dp", labelOffset in 33f..52f)
                assertTrue(action.top > label.bottom)
                assertEquals("Primary action must fit completely on screen", button.fetchSemanticsNode().size.height.toFloat(),
                    action.height, geom.density)
                val surface = if (light) Color.WHITE else Color.rgb(27, 48, 66)
                screenshot("${if (check) "wake-check" else "ringing"}-$theme") { bitmap ->
                    // Leave the clock and brand (including large-font layouts) outside the color comparison.
                    val step = geom.density.roundToInt().coerceAtLeast(1)
                    val safeTop = geom.safeTop + 2 * step
                    val brandX = geom.x(label.left)
                    val endOfPlainBackground = geom.safeTop + (20 * geom.density).roundToInt()
                    (safeTop until endOfPlainBackground step step).all { y ->
                        (brandX until (bitmap.width - brandX) step (4 * step)).all { x ->
                            closeColor(bitmap.getPixel(x, y), surface)
                        }
                    }
                }
            }
        } finally {
            runBlocking { app.engine.update(run.id) { current, time -> WakeMachine.cancel(current, time) } }
        }
    }
}
