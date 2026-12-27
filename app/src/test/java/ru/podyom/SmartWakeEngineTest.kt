package ru.podyom

import android.app.AlarmManager
import android.os.UserManager
import kotlinx.coroutines.runBlocking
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
import ru.podyom.core.*
import ru.podyom.data.model
import ru.podyom.data.row
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = App::class)
class SmartWakeEngineTest {
    private val app get() = RuntimeEnvironment.getApplication() as App
    private var now = 1_800_000_000_000L
    private var tick = 2_000_000L
    private fun coordinator() = AlarmEngine(app, { now }, { tick }, { ZoneOffset.UTC })
    private val engine = coordinator()
    private fun advance(ms: Long) { now += ms; tick += ms }
    private suspend fun stored(id: String) = app.runtime.dao().run(id)!!.model()

    @Before fun init() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
    }
    @After fun close() { app.runtime.close(); app.privateDb.close() }

    @Test fun hiddenStrictCheckSurvivesItsDeadlineStaleActionsAndClockRebase() = runBlocking {
        val check = AlarmRun("check", AlarmPlan("old", strictCheck = true), now - 600_000,
            state = RunState.WAKE_CHECK_ACTIVE, firedAt = now - 600_000, eventAt = now + 100_000, deadline = now + 100_000)
        app.runtime.dao().putRun(check.row())
        engine.save(AlarmPlan("new", independent = true), PrivateAlarm(), now + 10_000)
        val b = engine.snapshot().single { it.state == RunState.SCHEDULED }
        advance(10_000)
        engine.event(b.id, b.version)
        engine.update(b.id, WakeMachine::startMission)
        val answer = Missions.wakeCheckMath(check.seed).answer.toString()
        assertEquals(CheckConfirmation.CHANGED, engine.confirmWake(check.checkKey, answer))
        advance(90_000)
        engine.event(check.id, check.version)
        assertEquals(30_000L, stored(check.id).heldCheckMillis)
        val fresh = coordinator()
        now -= 3_600_000L
        fresh.restore(recalculate = true, recoverSound = false)
        assertEquals(b.id, RingingPriority.next(fresh.snapshot())?.id)
        fresh.update(b.id, WakeMachine::snooze)
        val visible = stored(check.id)
        assertEquals(now + 30_000, visible.deadline)
        assertEquals(0, visible.missedChecks)
        assertEquals(CheckConfirmation.CHANGED, fresh.confirmWake(check.checkKey, answer, check.version))
        assertEquals(CheckConfirmation.WRONG_ANSWER, fresh.confirmWake(check.checkKey))
        assertEquals(CheckConfirmation.ACCEPTED, fresh.confirmWake(check.checkKey, answer))
        fresh.event(check.id, visible.version)
        assertEquals(RunState.COMPLETED, stored(check.id).state)
        assertEquals(1, shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.size)
    }

    @Test fun noBroadcastUntilOtherMissionEndsStillRestoresTheHiddenCheck() = runBlocking {
        val pending = AlarmRun("old", AlarmPlan("old"), now - 600_000, state = RunState.WAITING_WAKE_CHECK,
            firedAt = now - 600_000, eventAt = now + 10_000)
        app.runtime.dao().putRun(pending.row())
        engine.save(AlarmPlan("new", independent = true), PrivateAlarm(), now + 10_000)
        val second = engine.snapshot().single { it.state == RunState.SCHEDULED }
        advance(10_000)
        engine.event(second.id, second.version)
        advance(180_000)
        engine.update(second.id, WakeMachine::snooze)
        engine.event(pending.id, pending.version)
        val check = stored(pending.id)
        assertEquals(now + 100_000, check.deadline)
        advance(100_000)
        repeat(3) { engine.event(check.id, check.version) }
        assertEquals(1, stored(check.id).missedChecks)
        assertEquals(RunState.RE_RINGING, stored(check.id).state)
    }
}
