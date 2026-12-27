package ru.podyom.core

import java.text.Normalizer
import kotlin.math.sqrt
import kotlin.random.Random

data class MathChallenge(val text: String, val answer: Int)
object Missions {
    fun answerMatches(spec: MissionSpec, seed: Int, profile: PrivateAlarm?, value: String): Boolean =
        when (spec.kind) {
            MissionKind.MATH -> value.toIntOrNull() == math(seed, spec.difficulty).answer
            MissionKind.TEXT -> profile != null && textMatches(profile.phrase, value)
            MissionKind.QR -> profile != null && qrMatches(profile.qr, value)
            MissionKind.MEMORY -> value == memory(seed, spec.grid, spec.length).joinToString(",")
            MissionKind.PHOTO, MissionKind.SHAKE, MissionKind.STEPS -> false
        }

    fun math(seed: Int, difficulty: Int): MathChallenge {
        val random = Random(seed)
        return when (difficulty) {
            1 -> {
                val a = random.nextInt(2, 10)
                val b = random.nextInt(2, 10)
                if (random.nextBoolean()) MathChallenge("$a + $b", a + b)
                else MathChallenge("${maxOf(a, b)} − ${minOf(a, b)}", kotlin.math.abs(a - b))
            }
            2 -> when (val operation = random.nextInt(4)) {
                2, 3 -> timesTable(random, divide = operation == 3)
                else -> {
                    val a = random.nextInt(11, 46)
                    val b = random.nextInt(11, 46)
                    if (operation == 0) MathChallenge("$a + $b", a + b)
                    else MathChallenge("${a + b} − $b", a)
                }
            }
            else -> {
                val a = random.nextInt(12, 31)
                val b = random.nextInt(3, 10)
                val factor = random.nextInt(2, 6)
                if (random.nextBoolean()) MathChallenge("($a + $b) × $factor", (a + b) * factor)
                else MathChallenge("($a − $b) × $factor", (a - b) * factor)
            }
        }
    }

    private fun timesTable(random: Random, divide: Boolean): MathChallenge {
        val a = random.nextInt(2, 10)
        val b = random.nextInt(2, 10)
        return if (divide) MathChallenge("${a * b} ÷ $b", a) else MathChallenge("$a × $b", a * b)
    }

    /** Keep the existing question for an armed or active Wake Up Check across upgrades. */
    fun wakeCheckMath(seed: Int): MathChallenge {
        val random = Random(seed)
        val a = random.nextInt(1, 11)
        val b = random.nextInt(1, 11)
        return when (random.nextInt(4)) {
            0 -> MathChallenge("$a + $b", a + b)
            1 -> MathChallenge("${a + b} − $b", a)
            2 -> MathChallenge("$a × $b", a * b)
            else -> MathChallenge("${a * b} ÷ $b", a)
        }
    }

    fun challengeSeed(r: AlarmRun) = r.seed + r.cycle * 100003 + r.missionIndex * 1009 + r.progress * 31
    fun memory(seed: Int, grid: Int, length: Int) = Random(seed).let { rng -> List(length) { rng.nextInt(grid * grid) } }
    private fun normalized(text: String) = Normalizer.normalize(text.trim(), Normalizer.Form.NFC)
    fun textMatches(expected: String, actual: String): Boolean = normalized(expected) == normalized(actual)

    /** Memory compares whole cells, so e.g. cell 1 is not a prefix of cell 10. */
    fun correctPrefix(spec: MissionSpec, seed: Int, profile: PrivateAlarm?, input: String): Int =
        when (spec.kind) {
            MissionKind.TEXT -> if (profile == null) 0 else
                normalized(profile.phrase).commonPrefixWith(normalized(input)).length
            MissionKind.MEMORY -> {
                val expected = memory(seed, spec.grid, spec.length)
                val entries = input.split(',')
                expected.indices.takeWhile { entries.getOrNull(it) == expected[it].toString() }.size
            }
            else -> 0
        }
    fun qrMatches(expected: String, actual: String) = expected.isNotEmpty() && expected == actual
    fun available(kind: MissionKind, hasSensor: Boolean) = kind !in setOf(MissionKind.SHAKE, MissionKind.STEPS) || hasSensor
}
/** Hysteresis + refractory interval: one gentle motion cannot produce many counts. */
class ShakeDetector {
    private var armed = true
    private var last = -1000L
    fun sample(x: Float, y: Float, z: Float, millis: Long): Boolean {
        val g = sqrt(x*x+y*y+z*z) / 9.80665f
        if (g < 1.25f) armed = true
        if (g > 1.8f && armed && millis - last >= 650) { armed = false; last = millis; return true }
        return false
    }
}
class StepCounter {
    private var baseline: Int? = null
    fun sample(total: Int): Int {
        val previous = baseline
        baseline = total
        return if (previous == null || total < previous) 0 else (total - previous).coerceAtMost(20)
    }
}
