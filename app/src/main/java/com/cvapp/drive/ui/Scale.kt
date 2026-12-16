package com.cvapp.drive.ui

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * A chart's scale in round numbers: the marks a person would draw (0, 25, 50, 75), never
 * 1573 of 3146. Two to four steps that hold everything from the lowest to the highest.
 */
class Scale(val lo: Double, val hi: Double, val step: Double) {
    val marks: List<Double> get() = (0..Math.round((hi - lo) / step).toInt()).map { lo + it * step }
    /** As many decimals as the step needs. */
    val decimals: Int get() = (0..3).first { d -> d == 3 || abs(step * 10.0.pow(d) - Math.rint(step * 10.0.pow(d))) < 1e-6 }

    companion object {
        /** [finest] is the smallest step worth a mark: a hundredth for volts, one for miles an hour. */
        fun of(min: Double, max: Double, fromZero: Boolean, finest: Double): Scale {
            val lo = if (fromZero && min >= 0) 0.0 else min
            val span = max(max - lo, finest * 2)
            val rough = span / 4
            val power = 10.0.pow(floor(log10(rough)))
            for (k in listOf(1.0, 2.0, 2.5, 5.0, 10.0, 20.0)) {
                val step = max(k * power, finest)
                val a = floor(lo / step + 1e-9) * step
                val b = max(ceil(max / step - 1e-9) * step, a + step * 2)
                if (Math.round((b - a) / step) <= 4) return Scale(a, b, step)
            }
            return Scale(lo, lo + span, span / 2)
        }
    }
}
