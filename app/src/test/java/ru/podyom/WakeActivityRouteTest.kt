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
import ru.podyom.data.model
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
                val expected = if (day) android.graphics.Color.rgb(234, 245, 252) else android.graphics.Color.rgb(13, 25, 40)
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
                Missions.wakeCheckMath(second.seed + second.cycle + second.checkIndex).answer.toString())
            compose.onNodeWithText("ДА, Я ПРОСНУЛСЯ").performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Ответ для подтверждения").fetchSemanticsNodes().isEmpty() }
            waitForText("ДА, Я ПРОСНУЛСЯ")
            compose.onAllNodesWithText("ДА, Я ПРОСНУЛСЯ").assertCountEquals(1)
            compose.onAllNodes(isDialog()).assertCountEquals(0)
            compose.onNodeWithText("Пробуждение подтверждено").assertDoesNotExist()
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
            waitForText("Начать задание")
            compose.onNodeWithText("Открыть повторный звонок").assertDoesNotExist()
            compose.onNodeWithText("Пробуждение подтверждено").assertDoesNotExist()
            captureThemes(activity.get().window.decorView, "ringing")
            compose.onNodeWithText("Начать задание").performClick()
            waitForText("Заменить математикой")
            captureThemes(activity.get().window.decorView, "photo-task-fallback")
            compose.onNodeWithText("Заменить математикой").performScrollTo().performClick()
            waitForText("Проверить")
            captureThemes(activity.get().window.decorView, "ringing-task")
        }
        runBlocking { app.engine.update(first.id) { run, now -> WakeMachine.cancel(run, now) } }
        oldCheckIntentHostsTheCurrentCheck(app)
        openingOriginalRingPreservesMissionCompletionAndDeadline(app)
    }
    private fun oldCheckIntentHostsTheCurrentCheck(app: App) {
        val now = System.currentTimeMillis()
        val original = storedCheck(app, now + 60_000)
        val previous = original.copy(plan = original.plan.copy(checkCount = 2))
        runBlocking { app.runtime.dao().putRun(previous.row()) }
        val oldIntent = pendingIntent(app, previous)
        assertEquals(previous, runBlocking { app.engine.snapshot().first { it.id == previous.id } })
        val nextCheck = previous.copy(checkIndex = 1, version = previous.version + 2,
            deadline = now + 95_000, eventAt = now + 95_000)
        Robolectric.buildActivity(RingingActivity::class.java, oldIntent).setup().use { activity ->
            waitForText("ДА, Я ПРОСНУЛСЯ")
            activity.pause().stop()
            runBlocking { app.runtime.dao().putRun(nextCheck.row()) }
            activity.restart().resume().visible()
            activity.recreate()
            activity.newIntent(oldIntent)
            activity.newIntent(oldIntent)
            waitForText("ДА, Я ПРОСНУЛСЯ")
            compose.onAllNodesWithText("ДА, Я ПРОСНУЛСЯ").assertCountEquals(1)
            assertEquals(nextCheck, runBlocking { app.engine.snapshot().single { it.id == nextCheck.id } })
            compose.onNodeWithText("ДА, Я ПРОСНУЛСЯ").performClick()
            waitForText("Пробуждение подтверждено")
            activity.newIntent(oldIntent)
            compose.onNodeWithText("ДА, Я ПРОСНУЛСЯ").assertDoesNotExist()
            compose.onNodeWithText("Начать задание").assertDoesNotExist()
            assertEquals(RunState.COMPLETED, runBlocking { app.runtime.dao().run(previous.id)!!.model().state })
        }
    }

    private fun openingOriginalRingPreservesMissionCompletionAndDeadline(app: App) {
        val now = System.currentTimeMillis()
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        var clock = now
        var monotonic = android.os.SystemClock.elapsedRealtime()
        val engine = ru.podyom.alarm.AlarmEngine(app, clock = { clock }, elapsed = { monotonic })
        val plan = AlarmPlan("recents-alarm", missions = listOf(MissionSpec(MissionKind.MATH, 1)))
        val ring = AlarmRun("recents-run", plan, now, state = RunState.RINGING, firedAt = now)
        runBlocking { app.runtime.dao().putRun(ring.row()) }
        val intent = Intent(app, RingingActivity::class.java).putExtra("runId", ring.id)
        fun current() = runBlocking { app.runtime.dao().run(ring.id)!!.model() }
        assertEquals(ring, current())
        Robolectric.buildActivity(RingingActivity::class.java, intent).setup().use { activity ->
            waitForText("Начать задание")
            compose.onNodeWithText("Начать задание").performClick()
            waitForText("Проверить")
            val mission = current()
            compose.onNodeWithText("Ответ").performTextReplacement(
                Missions.math(Missions.challengeSeed(mission), mission.mission.difficulty).answer.toString())
            compose.onNodeWithText("Проверить").performScrollTo().performClick()
            waitForText("Проверка впереди")
            val waiting = current()
            activity.pause().stop()
            activity.restart().resume().visible()
            waitForText("Проверка впереди")
            assertEquals(waiting, current())
            activity.pause().stop()
            clock = waiting.eventAt
            monotonic = waiting.eventElapsed
            runBlocking { engine.event(ring.id, waiting.version) }
            val active = current()
            activity.restart().resume().visible()
            activity.newIntent(intent)
            waitForText("ДА, Я ПРОСНУЛСЯ")
            assertEquals(waiting.eventAt + plan.confirmSeconds * 1000L, active.deadline)
            assertEquals(active, current())
            activity.pause().stop()
            clock = active.deadline
            monotonic = active.eventElapsed
            runBlocking {
                engine.event(ring.id, active.version)
                engine.event(ring.id, active.version)
                assertEquals(CheckConfirmation.EXPIRED, engine.confirmWake(active.checkKey))
            }
            activity.restart().resume().visible()
            waitForText("Начать задание")
            assertEquals(RunState.RE_RINGING, current().state)
            assertEquals(1, current().cycle)
            assertEquals(1, current().missedChecks)
        }
    }

}
