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

    @Test fun removingTheGroupThatOwnsTheLastRingReleasesAnUnrelatedHeldCheck() = runBlocking {
        val group = engine.createGroup("Утро")
        val pending = AlarmRun("old", AlarmPlan("old", independent = true), now - 600_000,
            state = RunState.WAITING_WAKE_CHECK, firedAt = now - 600_000, eventAt = now + 10_000)
        app.runtime.dao().putRun(pending.row())
        engine.save(AlarmPlan("new", groupId = group.id), PrivateAlarm(), now + 10_000)
        val ring = engine.snapshot().single { it.state == RunState.SCHEDULED }
        advance(10_000)
        engine.event(ring.id, ring.version)
        assertEquals(100_000L, stored(pending.id).heldCheckMillis)
        advance(180_000)
        engine.removeGroup(group.id, deleteAlarms = true)
        val visible = stored(pending.id)
        assertNull(visible.heldCheckMillis)
        assertEquals(now + 100_000, visible.deadline)
        assertEquals(visible, nextActiveCheck(engine.snapshot(), now))
        assertEquals(1, shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.size)
    }

    private suspend fun finish(id: String) {
        engine.update(id, WakeMachine::startMission)
        repeat(3) {
            advance(2_000)
            engine.update(id) { r, t -> WakeMachine.progress(r, r.version, t) }
        }
    }

    @Test fun smartProofSurvivesProcessRestartUntilTheScheduledCheckAndDoesNotConfirmTheNextOne() = runBlocking {
        val group = engine.createGroup("Утро")
        val plan = AlarmPlan("first", groupId = group.id, checkCount = 2, smartCheck = true)
        engine.save(plan, PrivateAlarm(), now + 1_000)
        engine.save(AlarmPlan("second", groupId = group.id), PrivateAlarm(), now + 91_000)
        val (first, second) = engine.snapshot().sortedBy { it.scheduledAt }
        advance(1_000)
        engine.event(first.id, 0)
        finish(first.id)
        val armed = stored(first.id)
        advance(84_000)
        engine.event(second.id, 0)
        assertNull(stored(first.id).proof)
        finish(second.id)
        val withProof = stored(first.id)
        assertEquals(second.id, withProof.proof?.source)
        assertEquals(armed.eventAt, withProof.eventAt)
        assertEquals(0, withProof.automaticChecks)
        val fresh = coordinator()
        fresh.restore(recoverSound = false)
        advance(armed.eventAt - now)
        repeat(2) { fresh.event(armed.id, armed.version) }
        val followUp = stored(first.id)
        assertEquals(1, followUp.automaticChecks)
        assertEquals(1, followUp.checkIndex)
        assertNull(followUp.proof)
        assertEquals(RunState.WAITING_WAKE_CHECK, followUp.state)
        assertEquals(RunState.WAITING_WAKE_CHECK, stored(second.id).state)
        assertEquals(0, Statistics.streak(listOf(followUp), java.time.LocalDate.now(), ZoneOffset.UTC))
    }

    @Test fun activeSmartCheckIsConfirmedOnlyByFinishingTheLaterSequence() = runBlocking {
        engine.save(AlarmPlan("a", smartCheck = true, wakeDelaySeconds = 60), PrivateAlarm(), now + 1_000)
        engine.save(AlarmPlan("b", wakeCheck = false), PrivateAlarm(), now + 90_000)
        val (a, b) = engine.snapshot().sortedBy { it.scheduledAt }
        advance(1_000)
        engine.event(a.id, 0)
        finish(a.id)
        advance(60_000)
        engine.event(a.id, stored(a.id).version)
        advance(23_000)
        engine.event(b.id, 0)
        assertEquals(RunState.WAKE_CHECK_ACTIVE, stored(a.id).state)
        finish(b.id)
        assertEquals(RunState.COMPLETED, stored(a.id).state)
        assertEquals(1, stored(a.id).automaticChecks)
        assertTrue(engine.snapshot().isEmpty())
        assertNull(app.scheduler.nextSystemAlarm())
    }

    @Test fun activityExitAndRestorationDoNotResetThePrefixOrChangeTheAnswerVersion() = runBlocking {
        val spec = MissionSpec(MissionKind.TEXT, count = 2)
        engine.save(AlarmPlan("text", missions = listOf(spec)), PrivateAlarm(), now + 1_000)
        val alarm = engine.snapshot().single()
        advance(1_000)
        engine.event(alarm.id, 0)
        engine.update(alarm.id, WakeMachine::startMission)
        val start = stored(alarm.id)
        advance(25_000)
        engine.recordPrefix(start, 5)
        advance(1_000)
        engine.leaveMissions()
        advance(2_000)
        val fresh = coordinator()
        fresh.restore(recalculate = true, recoverSound = false)
        fresh.recordPrefix(start, 4)
        val restored = stored(alarm.id)
        assertEquals(5, restored.duck!!.bestPrefix)
        assertEquals(1f, MissionVolume.factor(restored, tick, fresh.currentBoot))
        assertEquals(start.version, restored.version)
        fresh.recordPrefix(start, 6)
        advance(1_000)
        assertEquals(.25f, MissionVolume.factor(stored(alarm.id), tick, fresh.currentBoot))
        fresh.update(alarm.id) { r, t -> WakeMachine.progress(r, start.version, t) }
        fresh.recordPrefix(start, 10)
        assertEquals(0, stored(alarm.id).duck!!.bestPrefix)
    }
}
