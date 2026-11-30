package lilburg.sim

data class Outcome(val code: Int, val reason: String) {
    val ok: Boolean get() = code < 400

    companion object {
        val OK = Outcome(200, "OK")
        val DEGRADED = Outcome(203, "Degraded")

        /** Served, but not everything they ordered: the kitchen ran late and the pass shipped what was ready. */
        val PARTIAL = Outcome(206, "Partial order")

        /** A cache lookup that found nothing: answered fine, just empty-handed. */
        val MISS = Outcome(200, "Miss")
        fun error() = Outcome(500, "Internal error")
        fun queueFull() = Outcome(503, "Queue full")
        fun refused() = Outcome(503, "Conn refused")
        fun circuitOpen() = Outcome(503, "Circuit open")

        /** The caller's bulkhead for that station was full: it failed fast rather than tie up another thread. */
        fun bulkheadFull() = Outcome(503, "Bulkhead full")
        fun timeout() = Outcome(504, "Timeout")
        fun deadline() = Outcome(504, "Deadline exceeded")

        /** Refused before starting: less of the deadline left than the work usually takes (deadline propagation). */
        const val TOO_LATE = "Deadline too short"
        fun tooLate() = Outcome(504, TOO_LATE)
        fun crashed() = Outcome(502, "Pod crashed")
        fun rateLimited() = Outcome(429, "Rate limited")
    }
}

enum class JobState { QUEUED, PROCESSING, BLOCKED, DONE }

/** One call being served by one service (a "ticket" in the kitchen). */
class Job internal constructor(
    val id: Long,
    val request: Request,
    val service: Service,
    val call: Call,
    /** The job (on the calling service) that made this call; null for the customer's own call. */
    val parent: Job?,
    val attempt: Int,
    val createdAt: Double,
    /** A published event: nobody waits for the result. */
    val async: Boolean = false,
    /** Set when this job is the delivery of a message from a durable stream. */
    val message: StreamMessage? = null,
) {
    var state: JobState = JobState.QUEUED
        internal set
    var pod: Pod? = null
        internal set
    var outcome: Outcome? = null
        internal set
    var startedAt: Double = Double.NaN
        internal set
    var finishedAt: Double = Double.NaN
        internal set

    /** The caller stopped waiting (timeout). Any work still done for this job is wasted. */
    var abandoned: Boolean = false

    /** Its downstream calls are done and the work has begun (a [ServiceSpec.fetchesFirst] station). */
    internal var fetched: Boolean = false
        internal set
    internal var workTimer: Scheduler.Timer? = null
    internal var onDone: ((Outcome) -> Unit)? = null
}

enum class PodState { STARTING, READY, DRAINING, CRASHED, GONE }

/** A floor-crew server. Free when [pod] is null; otherwise working as that pod, wherever it is. */
class CrewMember internal constructor(val id: Int) {
    var pod: Pod? = null
        internal set

    /** When they were last sent somewhere. */
    var since: Double = 0.0
        internal set

    val assignment: Service? get() = pod?.service
}

class Pod internal constructor(val id: Int, val service: Service) {
    /** Set when this pod is a floor-crew server filling in here, not one of the station's own. */
    var crew: CrewMember? = null
        internal set
    var state: PodState = PodState.STARTING
        internal set
    internal val activeJobs = ArrayList<Job>()
    val jobs: List<Job> get() = activeJobs
    var stateSince: Double = 0.0
        internal set

    /** Worker slots taken by a connection-pool leak; only a restart gives them back. */
    var leaked: Int = 0
        internal set

    /** Calls this pod is waiting on right now, by the station called (counted for [Call.bulkhead]). */
    internal val callsOut = HashMap<String, Int>()

    /** How many of this pod's threads are waiting on [service] (counted only for bulkheaded calls). */
    fun waitingOn(service: String): Int = callsOut[service] ?: 0

    /** Stop-the-world GC: no job on this pod makes progress until then. */
    var frozenUntil: Double = 0.0
        internal set
    var restarts: Int = 0
        internal set
    var restartAt: Double = Double.NaN
        internal set
    var lastCrash: String? = null
        internal set
    internal var oomAt: Double = Double.MAX_VALUE

    /** When the pod last ran out of work (serverless instances are removed after a while). */
    var idleSince: Double = 0.0
        internal set

    val processing: Int get() = activeJobs.count { it.state == JobState.PROCESSING }
    val blocked: Int get() = activeJobs.count { it.state == JobState.BLOCKED }
    val hasFreeSlot: Boolean get() = state == PodState.READY && activeJobs.size + leaked < service.spec.workersPerPod
    fun frozen(now: Double) = frozenUntil > now
}

/**
 * Realistic failure modes, each with a burger-joint translation. Any of them can hit any service.
 */
enum class Incident(val label: String, val technical: String, val joke: String) {
    CRASHLOOP(
        "Crashloop", "Memory leak → OOMKilled → CrashLoopBackOff",
        "Cooks snack on the stock until they pass out. Then again.",
    ),
    CERT_EXPIRED(
        "Cert expired", "TLS certificate expired: every handshake fails fast (525)",
        "The health certificate on the wall expired at midnight.",
    ),
    POOL_LEAK(
        "Pool leak", "Connection pool leak: worker slots are never returned",
        "Somebody keeps pocketing the spatulas.",
    ),
    GC_PAUSE(
        "GC pauses", "Stop-the-world garbage collection freezes pods",
        "Cooks freeze mid-flip to reorganise their thoughts.",
    ),
    THROTTLED(
        "Throttled", "CPU throttled by a noisy neighbour: latency ×5",
        "The food truck next door is borrowing our stove.",
    ),
    BAD_DEPLOY(
        "Bad deploy", "Bad deploy v2.0: 60% internal errors (500)",
        "Recipe v2.0 shipped Friday 5pm, no canary. Ketchup is mayo now.",
    ),
    DNS(
        "DNS failure", "DNS resolution fails: calls never arrive, callers time out",
        "The phone number changed and nobody told us. It's always DNS.",
    ),
    DISK_FULL(
        "Disk full", "No space left on device: half the writes fail (507)",
        "40 GB of 'debug: patty flipped' filled the dumpster.",
    ),
    POWER_OUTAGE(
        "Power out", "Zone outage: all pods down, connections refused",
        "Someone plugged the milkshake machine into the server rack.",
    ),
}

enum class RequestPhase {
    /** Past the door, still on the way to the counter: the ingress hasn't seen the request yet. */
    WALKING_IN,
    IN_LINE,
    ORDERING,
    WAITING,

    /** Got 202 and an order number: the kitchen is working on it asynchronously. */
    IN_KITCHEN,
    DONE,
}

/** A customer: one end-to-end request through the ingress. [enteredAt] is when they came through the door. */
class Request internal constructor(val id: Long, val endpoint: Endpoint, val enteredAt: Double, val look: Int) {
    /**
     * When the customer reaches the counter, i.e. the request hits the ingress (see [SimConfig.walkInMs]). Set as
     * they come in, so while [walkingIn] it is still ahead. Latency and patience count from here.
     */
    var arrivedAt: Double = enteredAt
        internal set

    /** Still walking from the door to the counter. */
    var walkingIn: Boolean = false
        internal set

    var rootJob: Job? = null
        internal set
    var outcome: Outcome? = null
        internal set
    var finishedAt: Double = Double.NaN
        internal set
    var retries: Int = 0
        internal set
    var degraded: Boolean = false
        internal set
    var cacheHits: Int = 0
        internal set

    /** The counter answered 202 Accepted: the rest of the order happens asynchronously. */
    var acceptedAt: Double = Double.NaN
        internal set
    val accepted: Boolean get() = !acceptedAt.isNaN()

    /** The asynchronous part of the order (its stream messages), once it has been started. */
    var trail: OrderTrail? = null
        internal set
    internal val whenServed = ArrayList<() -> Unit>()

    val latencyMs: Double get() = finishedAt - arrivedAt

    val phase: RequestPhase
        get() {
            if (outcome != null) return RequestPhase.DONE
            if (walkingIn) return RequestPhase.WALKING_IN
            if (accepted) return RequestPhase.IN_KITCHEN
            return when (rootJob?.state) {
                null, JobState.QUEUED -> RequestPhase.IN_LINE
                JobState.PROCESSING -> RequestPhase.ORDERING
                JobState.BLOCKED, JobState.DONE -> RequestPhase.WAITING
            }
        }
}

enum class BreakerState { CLOSED, OPEN, HALF_OPEN }

/** Count-based circuit breaker in the style of Resilience4j. */
class CircuitBreaker(
    private val windowSize: Int = 20,
    private val minimumCalls: Int = 10,
    private val failureThreshold: Double = 0.5,
    private val openMs: Double = 5_000.0,
    private val halfOpenProbes: Int = 3,
    private val onTransition: (BreakerState) -> Unit = {},
) {
    var state: BreakerState = BreakerState.CLOSED
        private set
    private val window = BooleanArray(windowSize)
    private var filled = 0
    private var cursor = 0
    private var failures = 0
    private var openedAt = 0.0
    private var probesIssued = 0
    private var probeSuccesses = 0

    val failureRate: Double get() = if (filled == 0) 0.0 else failures.toDouble() / filled

    fun allow(now: Double): Boolean = when (state) {
        BreakerState.CLOSED -> true
        BreakerState.OPEN -> if (now - openedAt >= openMs) {
            transition(BreakerState.HALF_OPEN)
            probesIssued = 1
            true
        } else {
            false
        }
        BreakerState.HALF_OPEN -> if (probesIssued < halfOpenProbes) {
            probesIssued++
            true
        } else {
            false
        }
    }

    fun record(success: Boolean, now: Double) {
        when (state) {
            BreakerState.CLOSED -> {
                if (filled == windowSize) {
                    if (!window[cursor]) failures--
                } else {
                    filled++
                }
                window[cursor] = success
                if (!success) failures++
                cursor = (cursor + 1) % windowSize
                if (filled >= minimumCalls && failureRate >= failureThreshold) trip(now)
            }
            BreakerState.HALF_OPEN -> if (!success) {
                trip(now)
            } else if (++probeSuccesses >= halfOpenProbes) {
                resetWindow()
                transition(BreakerState.CLOSED)
            }
            BreakerState.OPEN -> Unit // late answers from before the trip
        }
    }

    fun reset() {
        resetWindow()
        if (state != BreakerState.CLOSED) transition(BreakerState.CLOSED)
    }

    private fun trip(now: Double) {
        openedAt = now
        probesIssued = 0
        probeSuccesses = 0
        transition(BreakerState.OPEN)
    }

    private fun resetWindow() {
        filled = 0
        cursor = 0
        failures = 0
        probesIssued = 0
        probeSuccesses = 0
    }

    private fun transition(to: BreakerState) {
        state = to
        onTransition(to)
    }
}

class TokenBucket(var ratePerSec: Double, var burst: Double) {
    private var tokens = burst
    private var last = 0.0

    fun tryAcquire(now: Double): Boolean {
        tokens = (tokens + (now - last) / 1000.0 * ratePerSec).coerceAtMost(burst)
        last = now
        if (tokens >= 1.0) {
            tokens -= 1.0
            return true
        }
        return false
    }
}

data class StatsSnapshot(
    val count: Int,
    val perSecond: Double,
    val errorRate: Double,
    val p50: Double,
    val p95: Double,
    val p99: Double,
) {
    companion object {
        val EMPTY = StatsSnapshot(0, 0.0, 0.0, 0.0, 0.0, 0.0)
    }
}

/** Outcomes over a sliding time window, for rates and latency percentiles. */
class RollingStats(private val windowMs: Double) {
    private val times = ArrayDeque<Double>()
    private val latencies = ArrayDeque<Double>()
    private val oks = ArrayDeque<Boolean>()
    private var failures = 0
    private var cacheAt = -1.0
    private var cached = StatsSnapshot.EMPTY

    fun record(now: Double, ok: Boolean, latencyMs: Double) {
        times.addLast(now)
        latencies.addLast(latencyMs)
        oks.addLast(ok)
        if (!ok) failures++
        cacheAt = -1.0
    }

    private fun prune(now: Double) {
        while (times.isNotEmpty() && times.first() < now - windowMs) {
            times.removeFirst()
            latencies.removeFirst()
            if (!oks.removeFirst()) failures--
        }
    }

    fun snapshot(now: Double): StatsSnapshot {
        if (now == cacheAt) return cached
        prune(now)
        val n = times.size
        cached = if (n == 0) {
            StatsSnapshot.EMPTY
        } else {
            val sorted = latencies.toDoubleArray().also { it.sort() }
            fun pct(p: Double) = sorted[((n - 1) * p).toInt()]
            val span = windowMs.coerceAtMost(now).coerceAtLeast(1.0)
            StatsSnapshot(n, n * 1000.0 / span, failures.toDouble() / n, pct(0.50), pct(0.95), pct(0.99))
        }
        cacheAt = now
        return cached
    }
}

/**
 * Error budget as arcade "lives". Every failure costs one point; every success earns back
 * just enough that running exactly at the SLO is break-even.
 */
class ErrorBudget(private val slo: Double, val maxPoints: Double = 100.0) {
    var points = maxPoints
        private set
    var exhausted = false
        private set

    fun success() {
        points = (points + (1 - slo) / slo).coerceAtMost(maxPoints)
    }

    fun failure() {
        points = (points - 1.0).coerceAtLeast(0.0)
        if (points <= 0.0) exhausted = true
    }

    val fraction: Double get() = points / maxPoints
}

// =============================================================================================
// Durable streams (asynchronous, at-least-once)
// =============================================================================================

enum class MessageKind {
    /** One dish of an order. */
    LEG,

    /** The whole order, once every dish is done: pack it. */
    JOIN,

    /** Compensation: give the customer their money back. */
    REFUND,
}

enum class MessageState { PENDING, IN_FLIGHT, ACKED, DEAD }

/** One message on a durable stream, about one customer's order. */
class StreamMessage internal constructor(
    val id: Long,
    val stream: Stream,
    val request: Request,
    val kind: MessageKind,
    val publishedAt: Double,
    /** Who published it (null: the broker/aggregator itself). */
    val publisher: Service?,
    val leg: Leg? = null,
    /** The instance of [publisher] that published it, if known. */
    val publisherPod: Pod? = null,
) {
    var state: MessageState = MessageState.PENDING
        internal set

    /** Deliveries so far (1 = first try). */
    var deliveries: Int = 0
        internal set

    /** The delivery the broker is waiting on an ack for. */
    var current: Job? = null
        internal set
    internal val jobs = ArrayList<Job>()

    /** Every delivery of this message (older ones may still be cooking: duplicates). */
    val deliveryJobs: List<Job> get() = jobs
    var settledAt: Double = Double.NaN
        internal set
    var deadReason: String? = null
        internal set
    internal var ackTimer: Scheduler.Timer? = null

    /** The order went out without this dish (see [OrderTrail.missing]): nobody is waiting for it any more. */
    var cancelled: Boolean = false
        internal set

    /** Times an operator put it back on the stream from the dead-letter queue. */
    var redrives: Int = 0
        internal set

    /** Why it was dead-lettered the last time, kept after a redrive. */
    var lastDeadReason: String? = null
        internal set

    /** The customer is gone, or got their order without this: anything done for it now is wasted (refunds still matter). */
    val stale: Boolean get() = kind != MessageKind.REFUND && (cancelled || request.outcome?.ok == false)
}

class Stream internal constructor(val spec: StreamSpec, val consumer: Service) {
    val name: String get() = spec.name
    internal val backlog = ArrayDeque<StreamMessage>()

    /** Messages waiting for a consumer (the consumer lag). */
    val pending: List<StreamMessage> get() = backlog
    internal val inFlightMsgs = LinkedHashSet<StreamMessage>()
    val inFlight: Collection<StreamMessage> get() = inFlightMsgs

    /** Messages waiting to be delivered again after a failure. */
    internal val retrying = LinkedHashSet<StreamMessage>()
    val awaitingRedelivery: Collection<StreamMessage> get() = retrying

    val lag: Int get() = backlog.size + retrying.size
    var published = 0L
        internal set
    var acked = 0L
        internal set
    var rejected = 0L
        internal set
    var redelivered = 0L
        internal set
    var ackTimeouts = 0L
        internal set

    /** Deliveries that did the work again after another delivery already had (wasted, maybe harmful). */
    var duplicates = 0L
        internal set

    /** Of those, how many an idempotent consumer recognised and threw away without side effects. */
    var deduped = 0L
        internal set
    var deadLettered = 0L
        internal set

    /** Dropped unprocessed because the customer was already gone (deadline propagation). */
    var droppedStale = 0L
        internal set
    internal val dead = ArrayDeque<StreamMessage>()

    /** The dead-letter queue: what is in it now (most recent last). [deadLettered] counts every one ever. */
    val deadLetters: List<StreamMessage> get() = dead

    /** Messages an operator put back on the stream from the dead-letter queue. */
    var redriven = 0L
        internal set
}

/** The asynchronous part of one customer's order: its dishes, then packing, then maybe a refund. */
class OrderTrail internal constructor(
    val request: Request,
    val order: AsyncOrder,
    val startedAt: Double,
    /** The service that took the order and published it (it also publishes any refund). */
    val owner: Service,
    /** The instance of [owner] that took the order. */
    val ownerPod: Pod? = null,
) {
    internal val msgs = ArrayList<StreamMessage>()
    val messages: List<StreamMessage> get() = msgs
    var legsLeft: Int = order.legs.size
        internal set
    var degraded = false
        internal set
    var failed = false
        internal set

    /** The stream that was full and refused the order, if one did. */
    var refusedBy: Stream? = null
        internal set
    var joined = false
        internal set
    var compensated = false
        internal set

    /** The customer has waited long enough: the pass ships what is ready instead of waiting for every dish. */
    var overdue = false
        internal set

    /** The dishes the order went to the pass without (dead-lettered, or still cooking when it was overdue). */
    var missing: List<Leg> = emptyList()
        internal set

    /** Short of a dish that wasn't optional: the customer gets what was ready (206) and a refund for the rest. */
    val partial: Boolean get() = missing.any { !it.optional }
}
