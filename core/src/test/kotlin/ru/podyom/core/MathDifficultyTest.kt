package ru.podyom.core

import org.junit.Assert.*
import org.junit.Test

class MathDifficultyTest {
    private val operands = Regex("\\d+")

    @Test fun difficultySeparatesMentalWorkAndCapsLongArithmetic() {
        val mediumOperations = mutableSetOf<String>()
        val hardOperations = mutableSetOf<String>()
        for (seed in -500..500) {
            val easy = Missions.math(seed, 1)
            assertFalse(easy.text.contains('×') || easy.text.contains('÷'))
            assertTrue(numbers(easy).all { it in 2..9 })
            assertTrue(easy.answer in 0..18)

            val medium = Missions.math(seed, 2)
            val operation = medium.text.split(' ')[1]
            mediumOperations += operation
            val (a, b) = numbers(medium)
            assertTrue(medium.text, when (operation) {
                "+", "−" -> a in 11..90 && b in 11..45 && medium.answer in 11..90
                "×" -> a in 2..9 && b in 2..9 && medium.answer == a * b
                "÷" -> a in 4..81 && b in 2..9 && medium.answer in 2..9 && medium.answer * b == a
                else -> false
            })

            val hard = Missions.math(seed, 3)
            assertTrue(hard.text, hard.text.matches(Regex("\\(\\d+ [−+] \\d+\\) × \\d+")))
            val (first, second, factor) = numbers(hard)
            assertTrue(first in 12..30 && second in 3..9 && factor in 2..5)
            hardOperations += hard.text.split(' ')[1]
        }
        assertEquals(setOf("+", "−", "×", "÷"), mediumOperations)
        assertEquals(setOf("+", "−"), hardOperations)
    }

    private fun numbers(challenge: MathChallenge) = operands.findAll(challenge.text).map { it.value.toInt() }.toList()
}
