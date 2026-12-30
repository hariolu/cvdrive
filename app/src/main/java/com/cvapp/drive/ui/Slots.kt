package com.cvapp.drive.ui

/*
 * Readings in their order, on the Drive tab (the first two are the dials, the rest the
 * tiles) and in the night view. A reading is shown once: put where another one is, the
 * two change places.
 */
object Slots {
    const val DIALS = 2
    const val MOST = 24
    /** The night view's: as many as stay large figures. */
    const val NIGHT_MOST = 6

    fun swap(slots: List<String>, a: Int, b: Int): List<String> {
        if (a == b || a !in slots.indices || b !in slots.indices) return slots
        return slots.toMutableList().apply { this[a] = slots[b]; this[b] = slots[a] }
    }

    /** [name] at [index], or at the end when [index] is null; if it was shown elsewhere, the two change places. */
    fun put(slots: List<String>, index: Int?, name: String, most: Int = MOST): List<String> {
        val out = slots.toMutableList()
        val was = out.indexOf(name)
        if (index == null || index !in out.indices) {
            if (was < 0 && out.size < most) out += name
            return out
        }
        val old = out[index]
        out[index] = name
        if (was >= 0 && was != index) out[was] = old
        return out
    }

    /** One taken off; the first [fixed] stay (the Drive tab's dials), and so does the last one left. */
    fun remove(slots: List<String>, index: Int, fixed: Int = DIALS): List<String> =
        if (index < fixed || index !in slots.indices || slots.size <= 1) slots else slots.filterIndexed { i, _ -> i != index }
}
