package ru.podyom.core

import kotlinx.serialization.Serializable

@Serializable enum class MissionKind(val title: String) {
    MATH("Математика"), MEMORY("Память"), TEXT("Набор текста"), SHAKE("Встряхивание"), STEPS("Шаги"), QR("QR / штрихкод"), PHOTO("Фотография")
}
@Serializable data class MissionSpec(
    val kind: MissionKind = MissionKind.MATH,
    val count: Int = 3,
    val difficulty: Int = 1,
    val grid: Int = 3,
    val length: Int = 4,
) {
    fun validate() {
        require(count in 1..50 && difficulty in 1..3 && grid in 2..4 && length in 2..12)
        if (kind == MissionKind.MATH) require(count <= 20)
        if (kind == MissionKind.PHOTO) require(count == 1)
    }
}
/** Contains no labels, user text, codes or media URIs. Safe minimal Direct Boot payload. */
@Serializable data class AlarmPlan(
    val id: String,
    val privateKey: String = id,
    val hour: Int = 7,
    val minute: Int = 0,
    val days: Set<Int> = emptySet(),
    val enabled: Boolean = true,
    val missions: List<MissionSpec> = listOf(MissionSpec()),
    val wakeCheck: Boolean = true,
    val wakeDelaySeconds: Int = 180,
    val confirmSeconds: Int = 100,
    val checkCount: Int = 1,
    val laterCheckSeconds: Int = 600,
    val strictCheck: Boolean = false,
    val snoozeSeconds: Int = 300,
    val snoozeLimit: Int = 2,
    val vibrate: Boolean = true,
    val volume: Float = 0.8f,
    val rampSeconds: Int = 20,
    val escalationSeconds: Int? = null,
    val escalationSoundId: String = "signal",
    val duckDuringMission: Boolean = true,
    val quick: Boolean = false,
    val oneShotAt: Long? = null,
    val skipEpochDays: Set<Long> = emptySet(),
    val lastFiredEpochDay: Long? = null,
    val automaticSkipDay: Long? = null,
    val groupSkipDays: Map<Long, String> = emptyMap(),
    val independent: Boolean = false,
    val groupId: String? = null,
    val restoreVolumeOnIdle: Boolean = true,
    val smartCheck: Boolean = false,
) {
    fun validate() {
        require(id.isNotBlank() && privateKey.isNotBlank())
        require(hour in 0..23 && minute in 0..59 && days.all { it in 1..7 })
        require(if(quick) missions.isEmpty() && !wakeCheck else missions.size in 1..5); missions.forEach { it.validate() }
        require(wakeDelaySeconds in 5..86400 && confirmSeconds in 5..600)
        require(checkCount in 1..3 && laterCheckSeconds in 5..86400)
        require(snoozeSeconds in 10..3600 && snoozeLimit in 0..10)
        require(oneShotAt == null || oneShotAt > 0)
        require(skipEpochDays.all { it in -365243219162L..365241780471L })
        require(!quick || days.isEmpty())
        require(escalationSeconds == null || escalationSeconds in AlarmEscalation.intervals)
        require(escalationSoundId.length in 1..50)
        require(volume in 0.05f..1f && rampSeconds in 0..120)
    }
}
@Serializable
data class AlarmGroup(val id: String, val enabled: Boolean = true, val cancelBackups: Boolean = false)

@Serializable data class PrivateAlarm(
    val title: String = "Новое утро",
    val soundUri: String = "",
    val melodyId: String = "dawn",
    val phrase: String = "Я проснулся и начинаю новый день",
    val qr: String = "",
    val photoId: String? = null,
    val commonSound: Boolean = false,
    val commonVideo: Boolean = false,
    val videoUri: String = "",
    val fitVideo: Boolean = false,
)
@Serializable enum class RunState {
    SCHEDULED, RINGING, MISSION_RUNNING, WAITING_WAKE_CHECK, WAKE_CHECK_ACTIVE,
    RE_RINGING, SNOOZED, COMPLETED, CANCELLED, MISSED
}
@Serializable data class AlarmRun(
    val id: String,
    val plan: AlarmPlan,
    val scheduledAt: Long,
    val state: RunState = RunState.SCHEDULED,
    val eventAt: Long = scheduledAt,
    val deadline: Long = 0,
    val missionFinishedAt: Long = 0,
    val firedAt: Long = 0,
    val cycle: Int = 0,
    val snoozes: Int = 0,
    val checkIndex: Int = 0,
    val missionIndex: Int = 0,
    val progress: Int = 0,
    val seed: Int = id.hashCode(),
    val version: Int = 0,
    val updatedAt: Long = scheduledAt,
    val emergency: Boolean = false,
    val missedChecks: Int = 0,
    val fallbackMath: Boolean = false,
    val eventElapsed: Long = 0,
    val bootCount: Int = -1,
    val ringingSince: Long? = null,
    val ringDeadlineElapsed: Long? = null,
    val disposition: String? = null,
    val cancelledBackups: Int = 0,
    val duck: MissionDuck? = null,
    val hasPartialProgress: Boolean = false,
    val heldCheckMillis: Long? = null,
    val checkResumed: Boolean = false,
    val missionSpan: MissionSpan? = null,
    val proof: WakeProof? = null,
    val automaticChecks: Int = 0,
) {
    val terminal get() = state == RunState.COMPLETED || state == RunState.CANCELLED || state == RunState.MISSED
    val sounding get() = state in setOf(RunState.RINGING, RunState.MISSION_RUNNING, RunState.RE_RINGING)
    val needsEvent get() = heldCheckMillis == null && state in setOf(RunState.SCHEDULED, RunState.SNOOZED, RunState.WAITING_WAKE_CHECK, RunState.WAKE_CHECK_ACTIVE)
    val mission get() = if (fallbackMath) MissionSpec(count = 3) else plan.missions[missionIndex.coerceAtMost(plan.missions.lastIndex)]
}
