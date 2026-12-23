package com.cvapp.drive

/*
 * When to try the dongle, when to wait for it, and when to let go.
 *
 * Android's word on the dongle is a wake-up, not the truth. It says "gone" whenever
 * the link breaks, near or far, and if it hears the dongle within ten seconds of that
 * it takes it for never having left and says nothing more (DevicePresenceProcessor,
 * "The association is already present"). A five-minute stop at a shop is exactly that:
 * on 2026-12-22 three drives in a row went unrecorded with the dongle in reach.
 *
 * So once the link has been up, the app looks for the dongle itself for [LOOK_MS] after
 * every loss, whatever Android says. Looking is Android's background connection: the
 * radio waits for the dongle's advertisement by itself, asleep or not, and costs next
 * to nothing. In between, and first of all, a direct try, which is quicker.
 */
class Reach(private val clock: () -> Long) {
    /** One try: straight away for [ms], or armed in the background until the dongle is heard. */
    data class Attempt(val background: Boolean, val ms: Long)

    @Volatile private var until = 0L
    @Volatile private var byHand = false
    @Volatile private var linked = false
    /** The link was up since the service started: from then on "gone" may be only a broken link. */
    @Volatile private var known = false
    @Volatile private var eagerFrom = 0L
    @Volatile private var directNext = true
    private var flaps = 0

    val wanted: Boolean get() = linked || byHand || clock() < until

    /** Stopped from the screen: then nothing but Android's own watch or a hand starts it again. */
    @Volatile var stoppedByHand = false
        private set

    private fun look() {
        val now = clock()
        stoppedByHand = false
        until = now + LOOK_MS
        eagerFrom = now
        directNext = true
    }

    /** Android hears the dongle. */
    fun heard() = look()

    /** Android says it is out of reach, or only that the link broke. Believed only before the first link. */
    fun gone() {
        if (!known) until = 0L
    }

    /** Started from the screen: until stopped there. */
    fun asked() {
        byHand = true
        look()
    }

    /** The service was cut short, by an update or by the system: go on where it was. */
    fun resumed() {
        known = true
        look()
    }

    /** Stopped from the screen: the link too, though it takes a moment to close. */
    fun stopped() {
        byHand = false
        linked = false
        stoppedByHand = true
        until = 0L
    }

    fun linked() {
        linked = true
        known = true
    }

    /** The link broke after [ms]; [useful] if the ECU had answered over it. */
    fun lost(ms: Long, useful: Boolean) {
        linked = false
        flaps = if (useful || ms >= STEADY_MS) 0 else flaps + 1
        look()
    }

    /** The link was let go on purpose. */
    fun dropped() {
        linked = false
    }

    /** What to do next. A quarter of an hour in turns, then nearly all of it in the background. */
    fun next(): Attempt {
        val direct = directNext
        directNext = !direct
        return when {
            direct -> Attempt(false, DIRECT_MS)
            clock() - eagerFrom < EAGER_MS -> Attempt(true, EAGER_WAIT_MS)
            else -> Attempt(true, WAIT_MS)
        }
    }

    /** The breath before the next try: longer when links come up and die at the edge of reach. */
    fun pause(): Long = if (flaps == 0) PAUSE_MS else minOf(PAUSE_MS shl minOf(flaps, 5), PAUSE_MOST_MS)

    companion object {
        /** A shop, a dinner, a fill-up. After a day at work Android has long seen the dongle go, and wakes the app. */
        const val LOOK_MS = 3 * 60 * 60_000L
        const val EAGER_MS = 15 * 60_000L
        const val DIRECT_MS = 20_000L
        const val EAGER_WAIT_MS = 40_000L
        /** Not for ever: a waiting connection does not survive Bluetooth going off and on. */
        const val WAIT_MS = 10 * 60_000L
        const val STEADY_MS = 60_000L
        const val PAUSE_MS = 2_000L
        const val PAUSE_MOST_MS = 30_000L
    }
}
