package ru.podyom.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class TrialContractsTest {
    private val zone = ZoneOffset.UTC
    private val at = Instant.parse("2026-03-01T06:00:00Z").toEpochMilli()
    private val check = AlarmRun("a", AlarmPlan("a"), at, state = RunState.WAKE_CHECK_ACTIVE,
        eventAt = at + 700_000, deadline = at + 700_000, firedAt = at)
    private fun ring(id: String, delta: Long): AlarmRun {
        val scheduled = AlarmRun(id, AlarmPlan(id), at + delta)
        return WakeMachine.due(scheduled, 0, scheduled.eventAt)
    }

    @Test fun deliveryOrderDoesNotChangeTheOnlyVisibleAction() {
        val first = ring("b", 600_000)
        val second = ring("c", 600_000)
        val third = ring("d", 610_000)
        for (runs in listOf(listOf(first, check, second), listOf(second, first, check))) {
            val target = RingingTarget(check.id, check.checkKey)
            assertEquals(first, RingingPriority.next(runs))
            assertEquals(first.id, target.resolve(runs, at + 600_000).runId)
            assertNull(nextActiveCheck(runs, at + 600_000))
            assertEquals(third.id, target.resolve(runs + third, at + 610_000).runId)
        }
    }

    @Test fun replacementAndEmergencyCannotProduceAStreak() {
        val today = LocalDate.of(2026, 3, 1)
        val history = listOf(WakeMachine.supersede(check, at + 600_000),
            WakeMachine.cancel(ring("b", 600_000), at + 601_000, emergency = true),
            check.copy(state = RunState.MISSED, disposition = "backup"))
        assertEquals(0, Statistics.streak(history, today, zone))
        assertEquals(1, Statistics.streak(history + WakeMachine.confirm(check, at + 660_000, false), today, zone))
    }

    @Test fun snoozeAndRecurrenceDoNotLetOldKeysClaimNewEpisodes() {
        val snoozed = WakeMachine.snooze(ring("b", 300_000), at + 300_000)
        val resumed = WakeMachine.due(snoozed, snoozed.version, snoozed.eventAt)
        assertFalse(WakeSessions.replaces(resumed, ring("c", 700_000), zone, true))
        assertEquals(resumed, WakeMachine.due(resumed, snoozed.version, snoozed.eventAt))
        val repeated = WakeMachine.due(check, check.version, check.deadline)
        assertFalse(check.checkKey.matches(repeated))
        assertEquals(repeated, WakeMachine.due(repeated, check.version, check.deadline))
    }
}
