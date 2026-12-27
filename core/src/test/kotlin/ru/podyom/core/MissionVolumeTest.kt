package ru.podyom.core

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MissionVolumeTest {
    private val boot = 8
    private fun start(kind: MissionKind = MissionKind.MATH, level: Int = 1): AlarmRun {
        val spec = MissionSpec(kind, count = if (kind == MissionKind.PHOTO) 1 else 3, difficulty = level)
        val pending = AlarmRun("a", AlarmPlan("a", missions = listOf(spec, MissionSpec())), 0)
        val ring = WakeMachine.due(pending, 0, 0)
        return MissionVolume.transition(ring, WakeMachine.startMission(ring, 0), 0, boot)
    }

    private fun factor(r: AlarmRun, ms: Long) = MissionVolume.factor(r, ms, boot)
    private fun progress(r: AlarmRun, ms: Long) =
        MissionVolume.transition(r, WakeMachine.progress(r, r.version, ms), ms, boot)

    @Test fun partialEvidenceIsNormalizedAndCannotComeFromMathOrTheCamera() {
        val phrase = PrivateAlarm(phrase = "Утро ёлка")
        val text = MissionSpec(MissionKind.TEXT)
        assertEquals(6, Missions.correctPrefix(text, 0, phrase, "Утро е\u0308т"))
        assertEquals(2, Missions.correctPrefix(text, 0, phrase, "Уткро"))
        assertEquals(0, Missions.correctPrefix(text, 0, null, "Утро"))
        for (kind in MissionKind.entries - setOf(MissionKind.TEXT, MissionKind.MEMORY)) {
            assertEquals(0, Missions.correctPrefix(MissionSpec(kind), 0, phrase, "1234"))
        }
        val spec = MissionSpec(MissionKind.MEMORY, grid = 4)
        val seed = (0..1000).first { Missions.memory(it, 4, 4).first() == 10 }
        assertEquals(0, Missions.correctPrefix(spec, seed, null, "1"))
        assertEquals(1, Missions.correctPrefix(spec, seed, null, "10,18"))
    }

    @Test fun exactCurveAndUserLimit() {
        val r = start()
        for ((ms, gain) in listOf(0L to .25f, 10_000L to .25f, 15_000L to .5f,
            20_000L to .75f, 25_000L to 1f, 3_600_000L to 1f)) assertEquals(gain, factor(r, ms))
        var previous = 0f
        for (ms in 0L..30_000L step 50) {
            val value = factor(r, ms)
            assertTrue(value in .25f..1f && value >= previous)
            if (previous != 0f) assertTrue(value - previous < .003f)
            previous = value
            val volume = AlarmEscalation.playerVolume(r, ms, value)
            assertEquals(r.plan.volume * (ms / 20_000f).coerceIn(.05f, 1f) * value, volume, .0001f)
        }
    }

    @Test fun wrongAnswersDoNotRestartButProgressFadesDown() {
        val r = start()
        assertFalse(Missions.answerMatches(r.mission, Missions.challengeSeed(r), null, "999"))
        assertEquals(r, MissionVolume.transition(r, r, 30_000, boot))
        assertEquals(r, MissionVolume.prefix(r, 2, 30_000, boot))
        val solved = progress(r, 30_000)
        assertEquals(1f, factor(solved, 30_000))
        assertEquals(.625f, factor(solved, 30_400))
        assertEquals(.25f, factor(solved, 30_800))
        assertEquals(.25f, factor(solved, 40_000))
        assertEquals(1f, factor(solved, 55_000))
        assertEquals(.25f, factor(start(level = 2), 15_000))
        assertEquals(.25f, factor(start(level = 3), 20_000))
    }

    @Test fun freshStageButNotCameraRetryOrFallbackGetsGrace() {
        for (kind in listOf(MissionKind.QR, MissionKind.PHOTO)) {
            val r = start(kind)
            assertEquals(.25f, factor(r, 45_000))
            assertEquals(.625f, factor(r, 52_500))
            assertEquals(1f, factor(r, 60_000))
            val fallback = MissionVolume.transition(r, WakeMachine.fallback(r, 62_000), 62_000, boot)
            assertEquals(1f, factor(fallback, 62_001))
            assertEquals(.25f, factor(progress(fallback, 64_000), 65_000))
        }
        val next = progress(start(MissionKind.PHOTO), 65_000)
        assertEquals(1, next.missionIndex)
        assertEquals(.25f, factor(next, 66_000))
        assertEquals(1f, factor(next, 90_000))
    }

    @Test fun memoryAndTextRequireANewBestPrefixPerRound() {
        val memory = start(MissionKind.MEMORY)
        assertEquals(.25f, factor(memory, 13_800))
        for (r in listOf(memory, start(MissionKind.TEXT))) {
            val best = MissionVolume.prefix(r, 2, 30_000, boot)
            assertEquals(.25f, factor(best, 31_000))
            for (length in listOf(0, 1, 2, 1, 2)) assertSame(best, MissionVolume.prefix(best, length, 55_000, boot))
            assertEquals(1f, factor(best, 55_000))
            val corrected = MissionVolume.prefix(best, 3, 60_000, boot)
            assertEquals(.25f, factor(corrected, 61_000))
            assertEquals(0, progress(corrected, 65_000).duck!!.bestPrefix)
        }
    }

    @Test fun acceptedMovementsUseTheSameClock() {
        for (kind in listOf(MissionKind.SHAKE, MissionKind.STEPS)) {
            val r = start(kind)
            assertEquals(1f, factor(r, 25_000))
            assertEquals(.25f, factor(progress(r, 25_000), 26_000))
        }
    }

    @Test fun restoredAnchorBelongsToOneBootRingAndStage() {
        val r = start()
        val restored = Json.decodeFromString<AlarmRun>(Json.encodeToString(r))
        assertEquals(.75f, factor(restored.copy(updatedAt = -1234), 20_000))
        assertEquals(1f, MissionVolume.factor(restored, 1, boot + 1))
        for (other in listOf(r.copy(id = "b"), r.copy(cycle = 1), r.copy(snoozes = 1),
            r.copy(missionIndex = 1), r.copy(duck = null), r.copy(duck = r.duck!!.copy(anchor = 9999)))) {
            assertEquals(1f, factor(other, 1))
        }
        assertNull(MissionVolume.transition(r, WakeMachine.snooze(r, 30), 30, boot).duck)
    }

    @Test fun leavingIsLatchedUntilProgressAndSwitchesAreIndependent() {
        val r = start()
        val left = MissionVolume.leave(r, 1_000, boot)
        assertEquals(.625f, factor(left, 1_600))
        assertEquals(1f, factor(left, 2_200))
        assertEquals(1f, factor(MissionVolume.leave(left, 2_500, boot), 2_600))
        assertEquals(.25f, factor(progress(left, 3_000), 4_000))
        assertEquals(1f, factor(r.copy(plan = r.plan.copy(duckDuringMission = false)), 100))
        assertEquals(.25f, factor(r.copy(plan = r.plan.copy(restoreVolumeOnIdle = false)), 88_000))
    }
}
