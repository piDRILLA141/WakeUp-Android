package ru.podyom

import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.podyom.alarm.AlarmNotifications
import ru.podyom.core.*
import ru.podyom.data.row
import ru.podyom.ringing.RingingActivity
import ru.podyom.wakecheck.CheckRoute
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = App::class, qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WakeActivityRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun storedCheck(app: App, deadline: Long, cycle: Int = 0, strict: Boolean = false): AlarmRun {
        val run = AlarmRun(UUID.randomUUID().toString(), AlarmPlan(UUID.randomUUID().toString(), strictCheck = strict),
            deadline - 100_000, state = RunState.WAKE_CHECK_ACTIVE, cycle = cycle, deadline = deadline, eventAt = deadline)
        runBlocking { app.runtime.dao().putRun(run.row()) }
        return run
    }

    private fun pendingIntent(app: App, run: AlarmRun): Intent {
        AlarmNotifications.refreshChecks(app, listOf(run))
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        return shadowOf(manager.getNotification(run.id, 43).contentIntent).savedIntent
    }

    private fun waitForText(text: String) {
        try {
            compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Expected: $text. Visible UI: ${compose.onRoot().printToString()}", error)
        }
    }

    @Test fun tappingNotificationOpensItsCheckAfterRecreationAndUsesTheNextIntent() {
        val app = RuntimeEnvironment.getApplication() as App
        shadowOf(app.getSystemService(android.os.UserManager::class.java)).setUserUnlocked(true)
        fun captureThemes(view: android.view.View, name: String) {
            for (day in listOf(false, true)) {
                runBlocking { app.settings.light(day) }
                val expected = if (day) android.graphics.Color.WHITE else android.graphics.Color.rgb(27, 48, 66)
                compose.waitUntil(8_000) {
                    compose.runOnIdle {
                        val sample = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
                        try {
                            val canvas = android.graphics.Canvas(sample)
                            canvas.translate(-2f, -view.height / 2f)
                            view.draw(canvas)
                            sample.getPixel(0, 0) == expected
                        } finally { sample.recycle() }
                    }
                }
                compose.runOnIdle { saveScreenshot(view, if (day) "$name-light" else name) }
            }
        }
        val first = storedCheck(app, System.currentTimeMillis() + 120_000)
        val second = storedCheck(app, System.currentTimeMillis() + 150_000, strict = true)
        val firstIntent = pendingIntent(app, first)
        assertEquals(first.checkKey, CheckRoute.from(firstIntent)?.key)
        assertEquals(first.deadline, runBlocking { app.engine.snapshot().first { it.id == first.id }.deadline })
        Robolectric.buildActivity(RingingActivity::class.java, firstIntent).setup().use { activity ->
            waitForText("ДА, Я ПРОСНУЛСЯ")
            captureThemes(activity.get().window.decorView, "wake-check-activity")
            activity.recreate()
            waitForText("ДА, Я ПРОСНУЛСЯ")
            val secondIntent = pendingIntent(app, second)
            activity.newIntent(secondIntent)
            waitForText("Ответ для подтверждения")
            activity.recreate()
            waitForText("Ответ для подтверждения")
            compose.onNodeWithText("Ответ для подтверждения").performTextReplacement(
                Missions.math(second.seed + second.cycle + second.checkIndex, 1).answer.toString())
            compose.onNodeWithText("ДА, Я ПРОСНУЛСЯ").performClick()
            waitForText("Пробуждение подтверждено")
            val persisted = runBlocking { app.engine.snapshot() }
            assertEquals(RunState.WAKE_CHECK_ACTIVE, persisted.first { it.id == first.id }.state)
            assertFalse(persisted.any { it.id == second.id })

            val due = first.copy(deadline = System.currentTimeMillis() - 30_000)
            runBlocking { app.runtime.dao().putRun(due.row()) }
            activity.newIntent(firstIntent)
            waitForText("Время подтверждения истекло")
            compose.onNodeWithText("ДА, Я ПРОСНУЛСЯ").assertDoesNotExist()

            val missing = due.copy(id = UUID.randomUUID().toString())
            val missingIntent = CheckRoute(missing.checkKey, missing.version, "notification").intent(app)
            activity.newIntent(missingIntent)
            waitForText("Проверка не найдена")

            // The same Activity can switch from an expired check to its running alarm.
            val ringing = first.copy(state = RunState.RE_RINGING, cycle = first.cycle + 1,
                plan = first.plan.copy(missions = listOf(MissionSpec(MissionKind.PHOTO, 1))), firedAt = System.currentTimeMillis())
            runBlocking { app.runtime.dao().putRun(ringing.row()) }
            activity.newIntent(firstIntent)
            waitForText("Открыть повторный звонок")
            compose.onNodeWithText("Открыть повторный звонок").performClick()
            waitForText("Начать задание")
            captureThemes(activity.get().window.decorView, "ringing")
            compose.onNodeWithText("Начать задание").performClick()
            waitForText("Заменить математикой")
            captureThemes(activity.get().window.decorView, "photo-task-fallback")
            compose.onNodeWithText("Заменить математикой").performScrollTo().performClick()
            waitForText("Проверить")
            captureThemes(activity.get().window.decorView, "ringing-task")
        }
    }
}
