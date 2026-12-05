package ru.podyom.core

import java.time.*

object AlarmShortcuts {
    fun later(source: AlarmPlan, newId: String, occurrence: Instant, zone: ZoneId) =
        shifted(source, newId, occurrence, zone, 10)

    private fun shifted(source: AlarmPlan, newId: String, occurrence: Instant, zone: ZoneId, minutes: Int): AlarmPlan {
        require(minutes == 10 || minutes == -10)
        val minute = source.hour * 60 + source.minute + minutes
        val dayShift = Math.floorDiv(minute, 1440)
        val target = occurrence.plusSeconds(minutes * 60L)
        val time = if (source.days.isEmpty()) target.atZone(zone).toLocalTime()
            else LocalTime.of(source.hour, source.minute).plusMinutes(minutes.toLong())
        return source.copy(id = newId, privateKey = newId, hour = time.hour, minute = time.minute,
            days = source.days.map { Math.floorMod(it - 1 + dayShift, 7) + 1 }.toSet(),
            oneShotAt = if (source.days.isEmpty()) target.toEpochMilli() else null,
            skipEpochDays = emptySet(), lastFiredEpochDay = null, automaticSkipDay = null, groupSkipDays = emptyMap())
    }

    fun copyForNext(source: AlarmPlan, newId: String, now: Instant, zone: ZoneId, scheduledAt: Long?, minutes: Int = 10): AlarmPlan {
        val base = scheduledAt ?: source.oneShotAt
        val occurrence = base?.let(Instant::ofEpochMilli)
            ?: now.atZone(zone).toLocalDate().atTime(source.hour, source.minute).atZone(zone).toInstant()
        val copy = shifted(source, newId, occurrence, zone, minutes)
        if (copy.days.isNotEmpty() || base != null && requireNotNull(copy.oneShotAt) > now.toEpochMilli()) return copy
        val next = Schedule.next(copy.copy(oneShotAt = null), now, zone)
        return copy.copy(oneShotAt = next.toEpochMilli())
    }
    fun quick(id: String, now: Instant, zone: ZoneId): AlarmPlan {
        val at = now.plusSeconds(1200)
        val local = at.atZone(zone)
        return AlarmPlan(id, hour=local.hour, minute=local.minute, missions=emptyList(), wakeCheck=false,
            snoozeLimit=0, quick=true, oneShotAt=at.toEpochMilli())
    }
}
