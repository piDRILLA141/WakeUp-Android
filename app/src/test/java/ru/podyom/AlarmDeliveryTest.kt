package ru.podyom

import android.app.AlarmManager
import android.app.NotificationManager
import android.os.Looper
import android.os.UserManager
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import ru.podyom.alarm.AlarmEngine
import ru.podyom.alarm.AlarmNotifications
import ru.podyom.core.*
import ru.podyom.data.*
import ru.podyom.ui.MainViewModel
import java.time.ZoneOffset
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = App::class)
class AlarmDeliveryTest {
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val dao get() = app.runtime.dao()
    private var now = System.currentTimeMillis()
    private fun coordinator() = AlarmEngine(app, clock = { now }, elapsed = { now }, zoneId = { ZoneOffset.UTC })
    private val system get() = shadowOf(app.getSystemService(AlarmManager::class.java))

    @After fun close() {
        app.runtime.close()
        app.privateDb.close()
    }

    @Before fun setup() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
    }

    @Test fun twoOrdinaryAlarmsAtTheSameTimeKeepBothInstancesThroughRestore() = runBlocking {
        val engine = coordinator()
        for (id in listOf("first", "second")) {
            engine.save(AlarmPlan(id), PrivateAlarm(title = id), now + 10_000)
        }
        val scheduled = engine.snapshot()
        val intents = system.scheduledAlarms.map { shadowOf(it.operation).savedIntent }
        assertEquals(2, intents.map { it.data }.distinct().size)
        now += 10_000
        for (run in scheduled) repeat(2) { engine.event(run.id, run.version) }
        coordinator().restore(recoverSound = false)
        assertEquals(setOf("first", "second"), engine.snapshot().filter { it.sounding }.map { it.plan.id }.toSet())
        val selected = RingingPriority.next(engine.snapshot())!!
        engine.update(selected.id) { r, t -> WakeMachine.cancel(r, t, true) }
        assertEquals(scheduled.single { it.id != selected.id }.id, RingingPriority.next(engine.snapshot())?.id)
        assertEquals(2, dao.runs().size)
    }

    @Test fun redeliveryEvenAcrossRestartDoesNotConsumeTheNextSnoozeOrRecurringDate() = runBlocking {
        val engine = coordinator()
        engine.save(AlarmPlan("daily", days = (1..7).toSet(), snoozeSeconds = 60,
            missions = listOf(MissionSpec(count = 1))), PrivateAlarm(), now + 1000)
        val run = engine.snapshot().single()
        now += 1000
        coroutineScope { repeat(6) { launch(Dispatchers.Default) { engine.event(run.id, run.version) } } }
        engine.update(run.id, WakeMachine::snooze)
        val snooze = dao.run(run.id)!!.model()
        val restarted = coordinator()
        repeat(2) { restarted.restore() }
        assertEquals(2, system.scheduledAlarms.size)
        now = snooze.eventAt
        repeat(2) {
            restarted.event(run.id, run.version)
            restarted.event(run.id, snooze.version)
        }
        restarted.update(run.id, WakeMachine::startMission)
        val token = dao.run(run.id)!!.model().version
        repeat(2) { restarted.update(run.id) { r, t -> WakeMachine.progress(r, token, t) } }
        val waiting = dao.run(run.id)!!.model()
        now = waiting.eventAt
        repeat(2) { restarted.event(run.id, waiting.version) }
        val check = dao.run(run.id)!!.model()
        val results = coroutineScope { (1..4).map { async(Dispatchers.Default) { restarted.confirmWake(check.checkKey) } }.awaitAll() }
        assertEquals(1, results.count { it == CheckConfirmation.ACCEPTED })
        assertEquals(3, results.count { it == CheckConfirmation.ALREADY_CONFIRMED })
        now = check.deadline
        val cold = coordinator()
        cold.restore()
        for (stale in listOf(run, snooze, waiting, check)) cold.event(stale.id, stale.version)
        assertEquals(RunState.COMPLETED, dao.run(run.id)!!.model().state)
        val next = cold.snapshot().single()
        assertEquals(RunState.SCHEDULED, next.state)
        assertNotEquals(run.id, next.id)
        assertEquals(1, system.scheduledAlarms.size)
        val log = app.journal.recent().filter { it.runId == run.id }
        assertEquals(2, log.count { it.event == TechnicalEvent.RING_STARTED })
        assertEquals(1, log.count { it.event == TechnicalEvent.WAKE_CHECK_STARTED })
        assertEquals(1, log.count { it.event == TechnicalEvent.WAKE_CHECK_CONFIRMED })
        now = next.eventAt
        repeat(2) { cold.event(next.id, next.version) }
        assertEquals(next.id, cold.snapshot().single { it.sounding }.id)
        assertEquals(1, cold.snapshot().count { it.state == RunState.SCHEDULED })
    }

    @Test fun checkNotificationYieldsToRingAndReturnsWithoutExtendingTheWindow() = runBlocking {
        val engine = coordinator()
        val pending = AlarmRun(UUID.randomUUID().toString(), AlarmPlan("a"), now - 180_000,
            state = RunState.WAKE_CHECK_ACTIVE, firedAt = now - 180_000,
            eventAt = now + 100_000, deadline = now + 100_000)
        dao.putRun(pending.row())
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        AlarmNotifications.refreshChecks(app, listOf(pending))
        assertNotNull(notifications.getNotification(pending.id, 43))
        engine.save(AlarmPlan("b"), PrivateAlarm(), now + 10_000)
        val other = engine.snapshot().single { it.state == RunState.SCHEDULED }
        now += 10_000
        engine.event(other.id, other.version)
        assertNull(notifications.getNotification(pending.id, 43))
        assertEquals(pending, dao.run(pending.id)!!.model())
        engine.update(other.id, WakeMachine::snooze)
        assertEquals(pending.deadline, notifications.getNotification(pending.id, 43).`when`)
        assertEquals(CheckConfirmation.ACCEPTED, engine.confirmWake(pending.checkKey))
        assertNull(notifications.getNotification(pending.id, 43))
        assertEquals(RunState.SNOOZED, dao.run(other.id)!!.model().state)
    }

    @Test fun twoRapidTapsOnTheTenSecondTestDoNotCreateTwoWakeChecks() {
        val vm = MainViewModel(app)
        val looper = shadowOf(Looper.getMainLooper())
        val scope = vm.viewModelScope.coroutineContext.job
        val existing = scope.children.toSet()
        vm.test(true)
        vm.test(true)
        val commands = scope.children.filterNot { it in existing }.toList()
        runBlocking { withTimeout(5_000) {
            while (commands.any { it.isActive }) { looper.idle(); delay(10) }
        } }
        looper.idle()
        runBlocking {
            val live = app.engine.snapshot()
            assertEquals(1, live.size)
            assertEquals(1, system.scheduledAlarms.size)
        }
    }
}
