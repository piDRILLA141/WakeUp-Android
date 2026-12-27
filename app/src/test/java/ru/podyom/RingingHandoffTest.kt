package ru.podyom

import android.app.KeyguardManager
import android.app.NotificationManager
import android.os.UserManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.*
import android.os.Looper
import org.junit.After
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
import org.robolectric.shadows.ShadowAlarmManager
import ru.podyom.alarm.AlarmNotifications
import ru.podyom.core.*
import ru.podyom.data.model
import ru.podyom.data.row
import ru.podyom.ringing.RingingActivity
import ru.podyom.ringing.RingingViewModel

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = App::class, qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RingingHandoffTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val checkButton = "ДА, Я ПРОСНУЛСЯ"
    private val startButton = "Начать задание"

    @After fun close() {
        runBlocking {
            // The coordinator may still be reconciling on the paused Robolectric main looper.
            val cleanup = async(Dispatchers.IO) {
                app.engine.delete("b")
                app.engine.update("first") { current, now -> WakeMachine.cancel(current, now) }
            }
            withTimeout(10_000) {
                while (!cleanup.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(5)
                }
            }
            cleanup.await()
        }
        app.runtime.close()
        app.privateDb.close()
    }

    private fun waitFor(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun check(): AlarmRun {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        val now = System.currentTimeMillis()
        val check = AlarmRun("first", AlarmPlan("a"), now - 180_000,
            state = RunState.WAKE_CHECK_ACTIVE, firedAt = now - 180_000,
            eventAt = now + 120_000, deadline = now + 120_000)
        runBlocking { app.runtime.dao().putRun(check.row()) }
        AlarmNotifications.refreshChecks(app, listOf(check))
        return check
    }

    private fun ring(): AlarmRun = runBlocking {
        app.engine.save(AlarmPlan("b", missions = listOf(MissionSpec(count = 1)), wakeCheck = false),
            PrivateAlarm(title = "Второй звонок"), System.currentTimeMillis() - 500)
        val scheduled = app.engine.snapshot().single { it.state == RunState.SCHEDULED }
        app.engine.event(scheduled.id, scheduled.version)
        app.runtime.dao().run(scheduled.id)!!.model()
    }

    @Test fun activeCheckYieldsToNewRingAndReturnsOnceInTheSameActivity() {
        val previous = check()
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        val stale = shadowOf(manager.getNotification(previous.id, 43).contentIntent).savedIntent
        Robolectric.buildActivity(RingingActivity::class.java, stale).setup().use { activity ->
            val original = activity.get()
            assertSame(app, ViewModelProvider(original)[RingingViewModel::class.java].getApplication<App>())
            waitFor(checkButton)
            val active = ring()
            waitFor(startButton)
            assertSame(original, activity.get())
            compose.onNodeWithText(checkButton).assertDoesNotExist()
            assertNull(manager.getNotification(previous.id, 43))
            compose.onNodeWithText(startButton).performClick()
            waitFor("Проверить")
            val originalDuck = runBlocking { app.runtime.dao().run(active.id)!!.model().duck }
            assertNotNull(originalDuck)
            compose.onNodeWithText("Ответ").performTextReplacement("4363")
            activity.newIntent(stale)
            activity.newIntent(stale)
            waitFor("Проверить")
            compose.onNodeWithText(checkButton).assertDoesNotExist()
            activity.recreate()
            waitFor("Проверить")
            val task = runBlocking { app.runtime.dao().run(active.id)!!.model() }
            compose.onNode(hasSetTextAction()).assertTextContains("4363")
            assertEquals(originalDuck, task.duck)
            val answer = Missions.math(Missions.challengeSeed(task), task.mission.difficulty).answer.toString()
            compose.onNode(hasSetTextAction()).performTextReplacement(answer)
            compose.onNodeWithText("Проверить").performScrollTo().performClick()
            waitFor(checkButton)
            compose.onNodeWithText("Проверить").assertDoesNotExist()
            compose.onAllNodesWithText(checkButton).assertCountEquals(1)
            compose.onAllNodes(isDialog()).assertCountEquals(0)
            assertEquals(previous.deadline, runBlocking { app.runtime.dao().run(previous.id)!!.model().deadline })
            compose.onNodeWithText(checkButton).performClick()
            // The busy button also loses its label, before Room has committed the answer.
            waitFor("Пробуждение подтверждено")
            val vm = ViewModelProvider(activity.get())[RingingViewModel::class.java]
            // The final screen comes from Room. The command still reconciles notifications
            // and resumes on Dispatchers.Main, which Robolectric pauses between UI actions.
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idle()
                vm.confirming.value == null
            }
            assertEquals(previous.checkKey, vm.message.value?.check)
            compose.onAllNodesWithText(checkButton).assertCountEquals(0)
            for (id in listOf(previous.id, active.id)) {
                assertEquals(RunState.COMPLETED, runBlocking { app.runtime.dao().run(id)!!.model().state })
            }
        }
    }

    @Test fun lockScreenRingNeverHasAModalCheckOnTop() {
        val check = check()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        val active = ring()
        val notification = AlarmNotifications.ringing(app, active, announce = true)
        val fullScreen = shadowOf(notification.fullScreenIntent).savedIntent
        Robolectric.buildActivity(RingingActivity::class.java, fullScreen).setup().use { activity ->
            waitFor(startButton)
            compose.onAllNodesWithText(checkButton).assertCountEquals(0)
            compose.onAllNodes(isDialog()).assertCountEquals(0)
            activity.pause().stop()
            activity.restart().resume().visible()
            activity.newIntent(shadowOf(AlarmNotifications.wakeActivity(app, check, fullScreen = true)).savedIntent)
            waitFor(startButton)
            compose.onAllNodesWithText(checkButton).assertCountEquals(0)
        }
    }
}
