package ru.podyom

import android.app.NotificationManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.podyom.alarm.AlarmNotifications
import ru.podyom.core.*
import ru.podyom.data.TechnicalEvent
import ru.podyom.data.model
import ru.podyom.data.row
import ru.podyom.ringing.RingingActivity
import ru.podyom.wakecheck.CheckRoute
import java.util.UUID

/** Exercises the real AlarmManager -> receiver -> service -> already visible Activity path. */
@RunWith(AndroidJUnit4::class)
class RingingHandoffDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as App
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val confirm = "ДА, Я ПРОСНУЛСЯ"
    private val begin = "Начать задание"

    private fun waitFor(text: String) {
        compose.waitUntil(120_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
    }

    @Test fun exactDeliveryTakesOverAShownCheckAndItsOldNotificationCannotTakeItBack() {
        val now = System.currentTimeMillis()
        val previous = AlarmRun(UUID.randomUUID().toString(), AlarmPlan("device-check", confirmSeconds = 600),
            now - 180_000, state = RunState.WAKE_CHECK_ACTIVE, firedAt = now - 180_000,
            deadline = now + 600_000, eventAt = now + 600_000)
        val plan = AlarmPlan(UUID.randomUUID().toString(), missions = listOf(MissionSpec(count = 1)),
            wakeCheck = false, vibrate = false, volume = 0.05f)
        val intent = CheckRoute(previous.checkKey, previous.version, "notification").intent(app)
        runBlocking { app.runtime.dao().putRun(previous.row()) }
        try {
            ActivityScenario.launch<RingingActivity>(intent).use { scenario ->
                waitFor(confirm)
                lateinit var initial: RingingActivity
                scenario.onActivity { initial = it }
                runBlocking {
                    app.scheduler.schedule(previous)
                    app.engine.refreshPresentation()
                }
                val stale = notifications.activeNotifications.firstOrNull { it.tag == previous.id && it.id == 43 }
                    ?.notification?.contentIntent ?: AlarmNotifications.wakeActivity(app, previous)
                runBlocking {
                    app.engine.save(plan, PrivateAlarm(title = "Второй звонок"), System.currentTimeMillis() + 5_000)
                }
                waitFor(begin)
                scenario.onActivity { assertSame(initial, it) }
                compose.onAllNodesWithText(confirm).assertCountEquals(0)
                compose.onAllNodes(isDialog()).assertCountEquals(0)
                compose.onNodeWithText(begin).performScrollTo().performClick()
                waitFor("Проверить")
                compose.onNodeWithText("Ответ").performScrollTo().performTextReplacement("4363")
                stale.send()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { assertSame(initial, it) }
                compose.onNodeWithText("Проверить").assertExists()
                compose.onAllNodesWithText(confirm).assertCountEquals(0)
                scenario.recreate()
                scenario.onActivity { assertNotSame(initial, it) }
                waitFor("Проверить")
                compose.onNode(hasSetTextAction()).assertTextContains("4363")
                val mission = runBlocking { app.engine.snapshot().single { it.plan.id == plan.id } }
                assertEquals(RunState.MISSION_RUNNING, mission.state)
                val answer = Missions.math(Missions.challengeSeed(mission), mission.mission.difficulty).answer
                compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(answer.toString())
                compose.onNodeWithText("Проверить").performScrollTo().performClick()
                waitFor(confirm)
                compose.onAllNodes(isDialog()).assertCountEquals(0)
                compose.onNodeWithText(confirm).performScrollTo().performClick()
                waitFor("Пробуждение подтверждено")
                runBlocking {
                    val log = app.journal.recent()
                    assertEquals(1, log.count { it.event == TechnicalEvent.RING_STARTED && it.runId == mission.id })
                    assertEquals(1, log.count { it.event == TechnicalEvent.WAKE_CHECK_CONFIRMED && it.runId == previous.id })
                    for (id in listOf(previous.id, mission.id)) {
                        assertEquals(RunState.COMPLETED, app.runtime.dao().run(id)!!.model().state)
                    }
                }
            }
        } finally {
            runBlocking {
                app.engine.delete(plan.id)
                app.engine.update(previous.id) { current, time -> WakeMachine.cancel(current, time) }
            }
        }
    }
}
