package ru.podyom.core

import kotlinx.serialization.Serializable

/** Only validated progress is persisted. No input, sensor stream or media in Direct Boot. */
@Serializable
data class MissionDuck(
    val ring: RingKey,
    val stage: Int,
    val boot: Int,
    val anchor: Long,
    val grace: Long,
    val from: Float = .25f,
    val bestPrefix: Int = 0,
    val leftAt: Long? = null,
    val leftFrom: Float = 1f,
)

object MissionVolume {
    const val RESTORE_MS = 15_000L
    const val LEAVE_MS = 1_200L
    const val QUIET = .25f
    private const val FADE_MS = 800L

    fun demoMillis(spec: MissionSpec) = 400L + spec.length * 850L

    private fun grace(spec: MissionSpec) = when (spec.kind) {
        MissionKind.QR, MissionKind.PHOTO -> 45_000L
        MissionKind.MATH -> 10_000L + (spec.difficulty - 1) * 5_000L
        MissionKind.MEMORY -> 10_000L + demoMillis(spec)
        else -> 10_000L
    }

    private fun adaptive(r: AlarmRun) = r.state == RunState.MISSION_RUNNING &&
        r.plan.duckDuringMission && r.plan.restoreVolumeOnIdle

    fun valid(r: AlarmRun, now: Long, boot: Int): MissionDuck? = r.duck?.takeIf {
        adaptive(r) && it.ring == r.ringKey && it.stage == r.missionIndex && boot >= 0 &&
            boot == it.boot && it.anchor in 0..now && it.grace in 10_000L..45_000L &&
            it.from in QUIET..1f && it.leftFrom in QUIET..1f &&
            (it.leftAt == null || it.leftAt in it.anchor..now)
    }

    private fun interpolate(start: Float, end: Float, elapsed: Long, duration: Long) =
        start + (end - start) * (elapsed.toFloat() / duration).coerceIn(0f, 1f)

    fun factor(r: AlarmRun, now: Long, boot: Int): Float {
        if (r.state != RunState.MISSION_RUNNING || !r.plan.duckDuringMission) return 1f
        if (!r.plan.restoreVolumeOnIdle) return QUIET
        val d = valid(r, now, boot) ?: return 1f
        if (d.leftAt != null) return interpolate(d.leftFrom, 1f, now - d.leftAt, LEAVE_MS)
        val age = now - d.anchor
        return if (age < FADE_MS) interpolate(d.from, QUIET, age, FADE_MS)
        else interpolate(QUIET, 1f, age - d.grace, RESTORE_MS)
    }

    /** Called with an accepted state transition. Replays, rebasing and fallback retain the anchor. */
    fun transition(previous: AlarmRun?, next: AlarmRun, now: Long, boot: Int): AlarmRun {
        if (!adaptive(next)) return if (next.duck == null) next else next.copy(duck = null)
        if (previous == null || next == previous) return next
        val first = previous.state != RunState.MISSION_RUNNING || previous.ringKey != next.ringKey
        val newStage = previous.missionIndex != next.missionIndex
        if (!first && !newStage && next.progress <= previous.progress) return next
        val from = if (first) QUIET else factor(previous, now, boot)
        return next.copy(duck = MissionDuck(next.ringKey, next.missionIndex, boot, now, grace(next.mission), from))
    }

    /** Numeric metadata changes do not consume the version of the challenge being answered. */
    fun prefix(r: AlarmRun, length: Int, now: Long, boot: Int): AlarmRun {
        if (r.state != RunState.MISSION_RUNNING || r.mission.kind !in setOf(MissionKind.TEXT, MissionKind.MEMORY) ||
            length <= (r.duck?.bestPrefix ?: 0)) return r
        if (!adaptive(r)) return if (r.hasPartialProgress) r else r.copy(hasPartialProgress = true)
        return r.copy(hasPartialProgress = true, duck = MissionDuck(r.ringKey, r.missionIndex, boot, now, 10_000L,
            from = factor(r, now, boot), bestPrefix = length))
    }

    fun leave(r: AlarmRun, now: Long, boot: Int): AlarmRun {
        val d = valid(r, now, boot) ?: return r
        if (d.leftAt != null) return r
        return r.copy(duck = d.copy(leftAt = now, leftFrom = factor(r, now, boot)))
    }
}
