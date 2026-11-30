package lilburg.sim

import java.util.PriorityQueue

/**
 * Discrete-event scheduler. Time is simulated milliseconds and only moves forward
 * when [advanceTo] is called, so the same simulation can be driven headless at full
 * speed or frame-by-frame (in slow motion) by the visualizer.
 */
class Scheduler {
    var now: Double = 0.0
        private set

    private var seq = 0L
    private val queue = PriorityQueue<Timer>()

    inner class Timer internal constructor(
        val time: Double,
        private val order: Long,
        internal val action: () -> Unit,
    ) : Comparable<Timer> {
        var cancelled = false
            private set

        fun cancel() {
            cancelled = true
        }

        override fun compareTo(other: Timer): Int =
            if (time != other.time) time.compareTo(other.time) else order.compareTo(other.order)
    }

    fun schedule(delayMs: Double, action: () -> Unit): Timer {
        val t = Timer(now + delayMs.coerceAtLeast(0.0), seq++, action)
        queue.add(t)
        return t
    }

    /** Runs every event due at or before [time], then sets the clock to [time]. */
    fun advanceTo(time: Double) {
        while (true) {
            val head = queue.peek() ?: break
            if (head.time > time) break
            queue.poll()
            if (head.cancelled) continue
            now = head.time
            head.action()
        }
        if (time > now) now = time
    }

    val pending: Int get() = queue.size
}
