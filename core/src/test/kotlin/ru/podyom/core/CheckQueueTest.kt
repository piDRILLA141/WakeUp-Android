package ru.podyom.core

import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class CheckQueueTest {
    private val a = AlarmRun("a", AlarmPlan("a", groupId = "g"), 0, state = RunState.WAKE_CHECK_ACTIVE,
        deadline = 700_000, eventAt = 700_000, firedAt = 1)
    private val b = AlarmRun("b", AlarmPlan("b", groupId = "g"), 600_000, state = RunState.RINGING)

    @Test fun shortInterruptionKeepsUsableDeadlineButHiddenExpiryIsNotAMiss() {
        assertTrue(CheckQueue.changes(listOf(a), 610_000, 600_000, true).isEmpty())
        val held = CheckQueue.changes(listOf(a), 700_000, 600_000, true).single()
        assertFalse(held.needsEvent)
        assertEquals(0, held.missedChecks)
        assertEquals(held, WakeMachine.due(held, held.version, 900_000))
        assertEquals(held, WakeMachine.confirm(held, 701_000, true))
        assertNull(nextActiveCheck(listOf(held), 701_000))
        val restored = Json.decodeFromString<AlarmRun>(Json.encodeToString(held))
        val active = CheckQueue.changes(listOf(restored), 800_000, 600_000, false).single()
        assertEquals(830_000, active.deadline)
        assertEquals(a.checkKey, active.checkKey)
        assertTrue(active.needsEvent)
        assertEquals(active, WakeMachine.due(active, a.version, 900_000))
        val paused = CheckQueue.changes(listOf(active), 818_000, 818_000, true).single()
        assertEquals(12_000L, paused.heldCheckMillis)
        val again = CheckQueue.changes(listOf(paused), 940_000, null, false).single()
        assertEquals(952_000L, again.deadline)
        val missed = WakeMachine.due(again, again.version, again.deadline)
        assertEquals(RunState.RE_RINGING, missed.state)
        assertEquals(1, missed.missedChecks)
        assertFalse(missed.checkResumed)
    }

    @Test fun delayedBroadcastAndThreeChecksAreSerializedEvenAfterRestart() {
        val waiting = a.copy(state = RunState.WAITING_WAKE_CHECK, eventAt = 600_000, deadline = 0)
        val all = listOf(waiting, waiting.copy(id = "c"), waiting.copy(id = "d"))
        val held = CheckQueue.changes(all, 800_000, 600_000, true)
        assertEquals(3, held.size)
        assertTrue(held.all { it.heldCheckMillis == 100_000L })
        val first = CheckQueue.changes(held, 805_000, 600_000, false).single()
        assertEquals("a", first.id)
        assertEquals(905_000L, first.deadline)
        assertTrue(CheckQueue.changes(held.drop(1) + first, 810_000, null, false).isEmpty())
        assertEquals("c", CheckQueue.changes(held.drop(1), 815_000, null, false).single().id)
        assertTrue(CheckQueue.changes(listOf(waiting), 810_000, 710_000, true).isEmpty())
    }

    @Test fun strictMultiStageDifferentSchedulesAndPartialWorkSurviveReplacement() {
        for (r in listOf(a.copy(plan = a.plan.copy(strictCheck = true)),
            a.copy(plan = a.plan.copy(checkCount = 2)), a.copy(plan = a.plan.copy(confirmSeconds = 120)),
            a.copy(state = RunState.MISSION_RUNNING, progress = 1),
            a.copy(state = RunState.MISSION_RUNNING, missionIndex = 1),
            a.copy(state = RunState.RE_RINGING, cycle = 1))) {
            assertFalse(WakeSessions.replaces(r, b, ZoneOffset.UTC, true))
        }
        assertFalse(WakeSessions.replaces(a, b.copy(plan = b.plan.copy(wakeCheck = false)), ZoneOffset.UTC, true))
    }

    @Test fun rollingClockBackDoesNotPutANewerRingBehindTheOldOne() {
        val old = b.copy(bootCount = 1, ringingSince = 600_000, ringDeadlineElapsed = 4_200_000)
        val later = old.copy(id = "later", ringingSince = 120_000, ringDeadlineElapsed = 4_260_000)
        assertEquals(later, RingingPriority.next(listOf(old, later)))
        assertEquals(old, RingingPriority.next(listOf(old, later.copy(bootCount = 2))))
        assertFalse(WakeSessions.replaces(a, b.copy(snoozes = 1), ZoneOffset.UTC, true))
    }

    @Test fun turningOffDuckingCannotDiscardAnEarnedPrefix() {
        val text = a.copy(state = RunState.MISSION_RUNNING,
            plan = a.plan.copy(duckDuringMission = false, missions = listOf(MissionSpec(MissionKind.TEXT))))
        val partial = MissionVolume.prefix(text, 3, 10_000, 1)
        assertTrue(partial.hasPartialProgress)
        assertNull(partial.duck)
        assertFalse(WakeSessions.replaces(partial, b, ZoneOffset.UTC, true))
    }
}
