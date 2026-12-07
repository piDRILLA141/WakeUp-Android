package ru.podyom.ui

import ru.podyom.core.AlarmRun
import ru.podyom.core.RunState

private const val MINUTE_MS = 60_000L

internal fun nextAlarmForSummary(runs: List<AlarmRun>, failed: Set<String>, now: Long): AlarmRun? =
    runs.asSequence().filter {
        (it.state == RunState.SCHEDULED || it.state == RunState.SNOOZED) && it.eventAt > now && it.id !in failed
    }.minByOrNull { it.eventAt }

internal fun timeUntilAlarm(remaining: Long): String {
    if (remaining < MINUTE_MS) return "Меньше минуты"
    val minutes = (remaining - 1) / MINUTE_MS + 1
    val hours = minutes / 60
    return when {
        hours == 0L -> "Через $minutes мин"
        minutes % 60 == 0L -> "Через $hours ч"
        else -> "Через $hours ч ${minutes % 60} мин"
    }
}

internal fun nextSummaryTick(now: Long, eventAt: Long?): Long {
    val clockTick = MINUTE_MS - Math.floorMod(now, MINUTE_MS)
    val remaining = eventAt?.minus(now)?.takeIf { it > 0 } ?: return clockTick
    val countdownTick = when {
        remaining < MINUTE_MS -> remaining
        remaining == MINUTE_MS -> 1L
        else -> (remaining - 1) % MINUTE_MS + 1
    }
    return minOf(clockTick, countdownTick)
}
