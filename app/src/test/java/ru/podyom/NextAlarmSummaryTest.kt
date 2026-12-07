package ru.podyom

import org.junit.Assert.*
import org.junit.Test
import ru.podyom.core.AlarmPlan
import ru.podyom.core.AlarmRun
import ru.podyom.core.AlarmShortcuts
import ru.podyom.core.RunState
import ru.podyom.ui.nextAlarmForSummary
import ru.podyom.ui.nextSummaryTick
import ru.podyom.ui.timeUntilAlarm
import java.time.Instant
import java.time.ZoneOffset

class NextAlarmSummaryTest {
    @Test fun resolvesOneShotWeeklyQuickAndSnoozedOccurrencesFromTheirEventTimes() {
        val now = Instant.parse("2026-12-07T00:00:00Z")
        val midnight = now.toEpochMilli()
        val oneShot = AlarmRun("one", AlarmPlan("once", hour = 6), midnight + 21_600_000L)
        val weekly = AlarmRun("weekly", AlarmPlan("weekly", hour = 5, days = setOf(1)), midnight + 18_000_000L)
        val quickPlan = AlarmShortcuts.quick("quick", now, ZoneOffset.UTC)
        val quick = AlarmRun("quick", quickPlan, requireNotNull(quickPlan.oneShotAt))
        val snoozed = oneShot.copy(id = "snoozed", scheduledAt = midnight - 500_000L,
            eventAt = midnight + 300_000L, state = RunState.SNOOZED)
        val wakeCheck = oneShot.copy(id = "check", eventAt = midnight + 2_000L, state = RunState.WAKE_CHECK_ACTIVE)
        val failed = oneShot.copy(id = "failed", eventAt = midnight + 1_000L)
        val candidates = listOf(oneShot, weekly, quick, snoozed, wakeCheck, failed)
        val faults = setOf(failed.id)

        assertEquals(snoozed, nextAlarmForSummary(candidates, faults, midnight))
        assertEquals(quick, nextAlarmForSummary(candidates, faults, snoozed.eventAt))
        assertEquals(weekly, nextAlarmForSummary(candidates, faults, quick.eventAt))
        assertEquals(oneShot, nextAlarmForSummary(candidates, faults, weekly.eventAt))
        assertNull(nextAlarmForSummary(candidates, faults, oneShot.eventAt))
        assertEquals("Через 6 ч", timeUntilAlarm(oneShot.eventAt - midnight))
    }

    @Test fun relativeMinutesTickAtTheActualEventBoundaryAndReachUnderAMinute() {
        assertEquals("Через 6 ч", timeUntilAlarm(21_599_999L))
        assertEquals("Через 1 ч 5 мин", timeUntilAlarm(3_900_000L))
        assertEquals("Через 20 мин", timeUntilAlarm(1_200_000L))
        assertEquals("Через 1 мин", timeUntilAlarm(60_000L))
        assertEquals("Меньше минуты", timeUntilAlarm(59_999L))
        val now = 15_000L
        assertEquals(1_000L, nextSummaryTick(now, now + 61_000L))
        assertEquals(1L, nextSummaryTick(now, now + 60_000L))
        assertEquals(4_000L, nextSummaryTick(now, now + 4_000L))
        assertEquals(45_000L, nextSummaryTick(now, null))
    }
}
