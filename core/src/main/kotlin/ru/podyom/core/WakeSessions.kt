package ru.podyom.core

import java.time.Instant
import java.time.ZoneId

object WakeSessions {
    const val WINDOW_MS = 90 * 60 * 1000L

    fun inWindow(first: Long, second: Long, zone: ZoneId): Boolean =
        second >= first && second - first <= WINDOW_MS &&
            Instant.ofEpochMilli(first).atZone(zone).toLocalDate() ==
            Instant.ofEpochMilli(second).atZone(zone).toLocalDate()

    fun replaces(older: AlarmRun, newer: AlarmRun, zone: ZoneId, ungrouped: Boolean): Boolean {
        // Two alarms in the same minute are peers. A UUID is never evidence of a later alarm.
        if (Math.floorDiv(older.scheduledAt, 60_000L) >= Math.floorDiv(newer.scheduledAt, 60_000L) ||
            older.id == newer.id ||
            older.plan.quick || newer.plan.quick || older.plan.independent || newer.plan.independent ||
            older.plan.groupId != newer.plan.groupId || older.snoozes > 0 || older.state == RunState.SNOOZED ||
            newer.snoozes > 0 || newer.cycle > 0 || newer.state == RunState.SNOOZED ||
            !inWindow(older.scheduledAt, newer.scheduledAt, zone)) return false
        // An already earned step, prefix or stage is never discarded on handoff.
        if (older.cycle > 0 || older.progress > 0 || older.missionIndex > 0 ||
            older.hasPartialProgress || (older.duck?.bestPrefix ?: 0) > 0 || older.plan.checkMode != WakeCheckMode.NORMAL) return false
        if (older.state in setOf(RunState.WAITING_WAKE_CHECK, RunState.WAKE_CHECK_ACTIVE)) {
            // Only a genuinely equivalent ordinary group check may be consolidated.
            return older.plan.groupId != null && newer.plan.wakeCheck && newer.plan.checkMode == WakeCheckMode.NORMAL &&
                older.plan.checkCount == 1 && newer.plan.checkCount == 1 &&
                older.plan.wakeDelaySeconds == newer.plan.wakeDelaySeconds &&
                older.plan.confirmSeconds == newer.plan.confirmSeconds
        }
        return if (older.plan.groupId != null) !older.terminal
        else ungrouped && older.cycle == 0 && older.state in setOf(RunState.SCHEDULED, RunState.RINGING, RunState.MISSION_RUNNING)
    }
}
