package ru.podyom.core

import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SmartWakeTest {
    private val zone = ZoneOffset.UTC
    private val plan = AlarmPlan("a", smartCheck = true, checkCount = 2)
    private val a = AlarmRun("a", plan, 60_000, state = RunState.WAITING_WAKE_CHECK,
        eventAt = 300_000, eventElapsed = 300_000, missionSpan = MissionSpan(1, 60_000, 120_000))
    private val b = AlarmRun("b", AlarmPlan("b"), 240_000, state = RunState.WAITING_WAKE_CHECK,
        missionSpan = MissionSpan(1, 240_000, 260_000))
    private fun proof(first: AlarmRun = a, later: AlarmRun = b) = SmartWake.evidence(first, later, 1, zone, true)

    @Test fun onlyFreshCompletedSequenceCanConfirmOnceAtConfiguredTime() {
        val backed = a.copy(proof = requireNotNull(proof()))
        assertFalse(SmartWake.canAccept(backed, 260_000, 1))
        assertFalse(SmartWake.canAccept(backed, 300_000, 2))
        assertFalse(SmartWake.canAccept(backed, 380_001, 1))
        val next = WakeMachine.acceptProof(backed, 300_000, 300_000, 1)
        assertEquals(1, next.automaticChecks)
        assertEquals(1, next.checkIndex)
        assertEquals(900_000L, next.eventAt)
        assertNull(next.proof)
        assertNull(proof(next))
        assertEquals(next, WakeMachine.acceptProof(next, 900_000, 900_000, 1))
    }

    @Test fun noWeakOrUnrelatedSignalCanVouchForAWakeCheck() {
        for (weak in listOf(b.copy(state = RunState.MISSION_RUNNING), b.copy(state = RunState.CANCELLED),
            b.copy(emergency = true), b.copy(cycle = 1), b.copy(snoozes = 1),
            b.copy(missionSpan = null), b.copy(missionSpan = MissionSpan(1, 240_000, 241_000)),
            b.copy(missionSpan = MissionSpan(1, 80_000, 260_000)),
            b.copy(missionSpan = MissionSpan(1, 240_000, 260_000, fallback = true)),
            b.copy(missionSpan = MissionSpan(0, 240_000, 260_000)),
            b.copy(plan = b.plan.copy(independent = true)), b.copy(plan = b.plan.copy(quick = true)),
            b.copy(plan = b.plan.copy(groupId = "other")), b.copy(scheduledAt = 65_000),
            b.copy(scheduledAt = 6_000_000), b.copy(plan = b.plan.copy(missions = listOf(MissionSpec(count = 1)))))) {
            assertNull(proof(later = weak))
        }
        assertNull(SmartWake.evidence(a, b, 1, zone, false))
        for (kind in listOf(MissionKind.SHAKE, MissionKind.STEPS, MissionKind.TEXT))
            assertNull(proof(later = b.copy(plan = b.plan.copy(missions = listOf(MissionSpec(kind, count = 1))))))
        for (first in listOf(a.copy(plan = plan.copy(strictCheck = true)), a.copy(plan = plan.copy(smartCheck = false)),
            a.copy(plan = plan.copy(independent = true)), a.copy(snoozes = 1), a.copy(eventElapsed = 500_000))) {
            assertNull(proof(first))
        }
    }

    @Test fun legacyPlansImportSafelyAndStrictWins() {
        val old = Json.decodeFromString<AlarmPlan>("""{"id":"old","strictCheck":true}""")
        assertTrue(old.restoreVolumeOnIdle)
        assertEquals(WakeCheckMode.STRICT, old.checkMode)
        assertEquals(WakeCheckMode.STRICT, old.copy(smartCheck = true).checkMode)
        val plain = Json.decodeFromString<AlarmPlan>("""{"id":"old"}""")
        assertEquals(WakeCheckMode.NORMAL, plain.checkMode)
        val custom = plan.copy(restoreVolumeOnIdle = false)
        assertEquals(custom, Json.decodeFromString<AlarmPlan>(Json.encodeToString(custom)))
    }
}
