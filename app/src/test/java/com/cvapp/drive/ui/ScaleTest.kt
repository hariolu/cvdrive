package com.cvapp.drive.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ScaleTest {
    private fun marks(min: Double, max: Double, fromZero: Boolean = false, finest: Double = 1.0) =
        Scale.of(min, max, fromZero, finest).let { s -> s.marks.map { "%.${s.decimals}f".format(it) } }

    @Test
    fun roundMarks() {
        assertEquals(listOf("0", "20", "40", "60", "80"), marks(0.0, 70.0, true))
        assertEquals(listOf("0", "1000", "2000", "3000"), marks(0.0, 2913.0, true))
        assertEquals(listOf("20", "40", "60", "80", "100"), marks(38.0, 84.0))
        assertEquals(listOf("50", "100", "150", "200"), marks(50.0, 198.0))
        assertEquals(listOf("8", "10", "12", "14", "16"), marks(9.76, 14.48, finest = 0.01))
        // A reading that hardly moves: the marks stay apart and no finer than it is read.
        assertEquals(listOf("84", "85", "86"), marks(84.0, 84.0))
    }

    @Test
    fun everythingIsInside() {
        val dice = Random(7)
        repeat(5000) {
            val a = dice.nextDouble(-500.0, 500.0)
            val b = a + Math.pow(10.0, dice.nextDouble(-3.0, 4.0))
            val s = Scale.of(a, b, dice.nextBoolean(), listOf(1.0, 0.1, 0.01, 0.001).random(dice))
            assertTrue("$a..$b in ${s.lo}..${s.hi}", s.lo <= a + 1e-6 && s.hi >= b - 1e-6)
            assertTrue("$a..$b has ${s.marks.size} marks", s.marks.size in 3..5)
        }
    }
}
