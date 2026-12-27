package ru.podyom.core

import org.junit.Assert.*
import org.junit.Test

class WakeRouteTest {
    private val run = AlarmRun("wake", AlarmPlan("alarm"), 1_000, state = RunState.WAKE_CHECK_ACTIVE,
        eventAt = 3_000, deadline = 3_000)

    @Test fun notificationAndHistoryYieldToTheSameRingAsAudioThenResumeTheCurrentCheck() {
        val old = RingingTarget(run.id, run.checkKey)
        val first = WakeMachine.due(AlarmRun("one", AlarmPlan("one"), 1_200), 0, 1_200)
        val second = WakeMachine.due(AlarmRun("two", AlarmPlan("two"), 1_400), 0, 1_400)
        val task = WakeMachine.startMission(second, 1_500)
        val runs = listOf(first, run, task)
        for (target in listOf(old, RingingTarget("missing"), RingingTarget(first.id))) {
            assertEquals(RingingTarget(task.id), target.resolve(runs, 2_000))
            assertNull(nextActiveCheck(runs, 2_000))
        }
        assertEquals(RingingTarget(first.id), old.resolve(listOf(first, run), 2_000))
        assertEquals(old, RingingTarget(first.id).resolve(listOf(run), 2_000))
        assertEquals(RingingTarget(first.id), RingingTarget(first.id).resolve(listOf(run), 3_000))
        val again = WakeMachine.due(run, run.version, 3_000)
        assertEquals(RingingTarget(run.id), old.resolve(listOf(again), 3_000))
    }

    @Test fun ringIdentitySurvivesProgressButChangesWithSnoozeAndANewWakeCycle() {
        val first = WakeMachine.due(AlarmRun("one", AlarmPlan("one"), 1_000), 0, 1_000)
        val task = WakeMachine.startMission(first, 2_000)
        assertEquals(first.ringKey, task.ringKey)
        val snooze = WakeMachine.snooze(task, 3_000)
        val later = WakeMachine.due(snooze, snooze.version, snooze.eventAt)
        assertNotEquals(first.ringKey, later.ringKey)
        assertNotEquals(run.ringKey, WakeMachine.due(run, run.version, run.deadline).ringKey)
    }

    @Test fun routeWaitsForRoomAndSeparatesMissingCancelledAndExpired() {
        val key = run.checkKey
        assertEquals(CheckPage.LOADING, checkPage(key, null, 2_000))
        assertEquals(CheckPage.MISSING, checkPage(key, emptyList(), 2_000))
        assertEquals(CheckPage.ACTIVE, checkPage(key, listOf(run), 2_999))
        assertEquals(CheckPage.EXPIRED, checkPage(key, listOf(run), 3_000))
        assertEquals(CheckPage.CANCELLED, checkPage(key, listOf(run.copy(state = RunState.CANCELLED)), 2_000))
        assertEquals(CheckPage.RE_RING, checkPage(key, listOf(run.copy(state = RunState.RE_RINGING, cycle = 1)), 3_001))
    }

    @Test fun oldRouteNeverSelectsAnotherRunsActiveCheckOrItsNewCycle() {
        val other = run.copy(id = "earlier", deadline = 2_500)
        val newerCycle = run.copy(cycle = 1)
        assertEquals(other, nextActiveCheck(listOf(run, other), 2_000))
        assertEquals(CheckPage.ACTIVE, checkPage(run.checkKey, listOf(other, run), 2_000))
        assertEquals(CheckPage.EXPIRED, checkPage(run.checkKey, listOf(newerCycle), 2_000))
        assertEquals(CheckPage.ACTIVE, checkPage(run.checkKey, listOf(run.copy(version = 4)), 2_000))
    }

    @Test fun intermediateConfirmationDoesNotFinishTheNextCheck() {
        val next = run.copy(state = RunState.WAITING_WAKE_CHECK, checkIndex = 1)
        assertEquals(CheckPage.CONFIRMED, checkPage(run.checkKey, listOf(next), 2_000))
        assertEquals(CheckPage.CHANGED, checkPage(next.checkKey, listOf(next), 2_000))
    }

    @Test fun staleRingBecomesMissedWithoutCreditingMission() {
        val ringing = run.copy(state = RunState.MISSION_RUNNING, ringingSince = 2_000, progress = 1)
        val cutoff = WakeMachine.ringExpiresAt(ringing)
        assertEquals(ringing, WakeMachine.expireRing(ringing, cutoff - 1))
        val missed = WakeMachine.expireRing(ringing, cutoff)
        assertTrue(missed.terminal)
        assertEquals(RunState.MISSED, missed.state)
        assertEquals(1, missed.progress)
        assertEquals(run, WakeMachine.expireRing(run, cutoff))
    }
}
