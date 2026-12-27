package ru.podyom.core

import java.time.ZoneId
import kotlinx.serialization.Serializable

enum class WakeCheckMode { NORMAL, SMART, STRICT }

val AlarmPlan.checkMode: WakeCheckMode get() = when {
    strictCheck -> WakeCheckMode.STRICT // Legacy strict always wins, including mixed imports.
    smartCheck -> WakeCheckMode.SMART
    else -> WakeCheckMode.NORMAL
}

@Serializable
data class MissionSpan(val boot: Int, val start: Long, val end: Long? = null, val fallback: Boolean = false)

@Serializable
data class WakeProof(val boot: Int, val at: Long, val source: String)

/** No passive signals. One complete, deliberate sequence can vouch for one earlier first check. */
object SmartWake {
    const val FRESH_MS = 120_000L

    fun track(previous: AlarmRun?, next: AlarmRun, tick: Long, boot: Int): AlarmRun {
        if (previous == null) return next
        if (next.state == RunState.MISSION_RUNNING && previous.state != next.state)
            return next.copy(missionSpan = MissionSpan(boot, tick), proof = null)
        if (previous.state == RunState.MISSION_RUNNING) {
            val span = previous.missionSpan ?: return next
            if (next.fallbackMath && !span.fallback) return next.copy(missionSpan = span.copy(fallback = true))
            if (next.state == RunState.COMPLETED || next.state == RunState.WAITING_WAKE_CHECK)
                return next.copy(missionSpan = span.copy(end = tick))
        }
        return next
    }

    private fun eligible(r: AlarmRun) = r.plan.wakeCheck && r.plan.checkMode == WakeCheckMode.SMART &&
        CheckQueue.isCheck(r) && !r.plan.independent && !r.plan.quick &&
        r.checkIndex == 0 && r.cycle == 0 && r.snoozes == 0

    private fun deliberate(s: MissionSpec) = when (s.kind) {
        MissionKind.MATH -> s.count >= 3 || s.difficulty == 3
        MissionKind.MEMORY -> s.length >= 4
        MissionKind.QR, MissionKind.PHOTO -> true
        MissionKind.STEPS -> s.count >= 15
        // A short phrase, an accelerometer burst or a single step is too weak on its own.
        MissionKind.TEXT, MissionKind.SHAKE -> false
    }

    fun evidence(earlier: AlarmRun, completed: AlarmRun, boot: Int, zone: ZoneId, linkUngrouped: Boolean): WakeProof? {
        val previous = earlier.missionSpan ?: return null
        val span = completed.missionSpan ?: return null
        val stopped = previous.end ?: return null
        val finished = span.end ?: return null
        if (!eligible(earlier) || earlier.id == completed.id || earlier.plan.id == completed.plan.id ||
            boot < 0 || previous.boot != boot || span.boot != boot || span.fallback ||
            span.start <= stopped || finished - span.start < 5_000L ||
            finished - stopped !in 30_000L..WakeSessions.WINDOW_MS ||
            completed.state !in setOf(RunState.COMPLETED, RunState.WAITING_WAKE_CHECK) ||
            completed.emergency || completed.plan.quick || completed.plan.independent || completed.cycle != 0 ||
            completed.snoozes != 0 || completed.plan.missions.none(::deliberate) ||
            earlier.plan.groupId != completed.plan.groupId || (earlier.plan.groupId == null && !linkUngrouped) ||
            Math.floorDiv(earlier.scheduledAt, 60_000L) >= Math.floorDiv(completed.scheduledAt, 60_000L) ||
            !WakeSessions.inWindow(earlier.scheduledAt, completed.scheduledAt, zone)) return null
        if (earlier.state == RunState.WAITING_WAKE_CHECK && earlier.eventElapsed - finished > FRESH_MS) return null
        return WakeProof(boot, finished, completed.id)
    }

    fun canAccept(r: AlarmRun, tick: Long, boot: Int): Boolean {
        val proof = r.proof ?: return false
        if (!eligible(r) || proof.boot != boot || proof.source == r.id || tick - proof.at !in 0L..FRESH_MS)
            return false
        return when (r.state) {
            RunState.WAITING_WAKE_CHECK -> r.eventElapsed > 0 && tick >= r.eventElapsed &&
                tick - r.eventElapsed < r.plan.confirmSeconds * 1_000L
            RunState.WAKE_CHECK_ACTIVE -> r.heldCheckMillis != null || tick < r.eventElapsed
            else -> false
        }
    }
}
