package lilburg.sim

import java.util.Random
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.pow

enum class Severity { INFO, GOOD, WARN, BAD }

data class LogEntry(val timeMs: Double, val severity: Severity, val message: String)

enum class PodChange { ADDED, READY, DRAINING, CRASHED, RESTARTING, REMOVED }

/** Everything the visualizer may want to animate. All methods are optional. */
interface SimListener {
    /** A customer came through the door; with [SimConfig.walkInMs] they reach the counter only at [Request.arrivedAt]. */
    fun onRequestArrived(request: Request) {}
    fun onRequestFinished(request: Request) {}
    /** [job] was sent from [from] (null = the customer) to its service, accepted or not. */
    fun onCall(from: Service?, job: Job) {}
    /** [job] finished on its service; the result travels back to the caller. */
    fun onCallReturned(job: Job, outcome: Outcome) {}

    /** [request] will publish an event to [service] at [atMs] (e.g. the customer eats in, then leaves the table). */
    fun onPublishScheduled(request: Request, service: Service, atMs: Double) {}
    /** A caller gave up waiting on [job]. */
    fun onTimeout(job: Job) {}

    /** An asynchronous order got its 202: the customer takes a number and waits for the food. */
    fun onAccepted(request: Request) {}

    /** [message] went onto its stream. */
    fun onStreamPublished(message: StreamMessage) {}

    /** The broker will deliver [message] again: [reason] says why (no ack in time, or the work failed). */
    fun onRedelivery(message: StreamMessage, reason: String) {}

    /** [message] was processed and acknowledged; [job] did the work (null: dropped unprocessed). */
    fun onMessageAcked(message: StreamMessage, job: Job?) {}

    /** [job] did [message]'s work again after another delivery already had; [deduped]: without side effects. */
    fun onDuplicate(message: StreamMessage, job: Job, deduped: Boolean) {}

    /** [message] failed too often and went to the dead-letter queue. */
    fun onDeadLetter(message: StreamMessage) {}

    /** An operator put a dead letter back on its stream (see [Simulation.redrive]). */
    fun onRedrive(message: StreamMessage) {}
    /** [caller]'s call to [to] failed fast: its pod's bulkhead for [to] is full. */
    fun onBulkheadFull(caller: Job, to: Service) {}

    /** [caller]'s call to [to] failed fast: the breaker on [to] is open. */
    fun onShortCircuit(from: Service?, to: Service, caller: Job?) {}
    fun onPodChange(service: Service, pod: Pod, change: PodChange) {}
    fun onBreaker(service: Service, state: BreakerState) {}
    fun onIncident(service: Service, incident: Incident?) {}

    /** A cook's batch went into [cache]: [kept] fitted, [binned] did not (the cache was full, or unreachable). */
    fun onCacheStocked(cache: Service, cook: Job, kept: Int, binned: Int) {}

    /** [count] went past their time to live in [cache] and were thrown out. */
    fun onCacheExpired(cache: Service, count: Int) {}

    /** A cache instance went down and took [count] of the stock with it (it's all in memory). */
    fun onCacheLost(cache: Service, count: Int) {}
    fun onLog(entry: LogEntry) {}
}

/** Knobs that can be flipped while the simulation runs. */
class SimConfig(
    /**
     * Customers per second. A gentle lunchtime: room to breathe before you break things. Up to 10 the joint copes;
     * past it, things break.
     */
    var baseRps: Double = 2.0,
    var retriesEnabled: Boolean = true,
    var circuitBreakersEnabled: Boolean = true,
    var autoscalingEnabled: Boolean = true,
    var rateLimiterEnabled: Boolean = false,
    var rateLimitRps: Double = 25.0,
    var rateLimitBurst: Double = 15.0,
    var deadlinePropagation: Boolean = false,
    var chaosMonkey: Boolean = false,
    /** Floor-crew servers jump in at congested stations (otherwise they only do chores). */
    var crewHelps: Boolean = true,
    /** Stream consumers remember what they already did, so a duplicate delivery has no side effects. */
    var idempotentConsumers: Boolean = false,
    /**
     * Bulkheads: each pod gives each station it calls only so many threads ([Call.bulkhead]), so one slow station
     * can't tie up every thread and starve the calls to the others. Off by default: a slow espresso machine can take
     * the whole order desk down with it.
     */
    var bulkheadsEnabled: Boolean = false,
    /**
     * How long a customer takes from the door to the counter. The bouncer (rate limiter) checks them at the door;
     * the request reaches the ingress, and the kitchen hears of it, only once they are at the counter. The
     * visualizer sets this to match its walking animation; 0 (the default): straight in.
     */
    var walkInMs: Double = 0.0,
    /**
     * The pass's completion rule for asynchronous orders. On: once the customer has used up [PARTIAL_AT] of their
     * patience (or a dish has dead-lettered), it ships whatever dishes are ready (206, and a refund for the rest)
     * instead of waiting for every one. Off: it waits for all of them, and a dead-lettered dish fails the order.
     */
    var partialOrders: Boolean = true,
)

/** How much of a customer's patience the pass waits for a complete order (with [SimConfig.partialOrders]). */
const val PARTIAL_AT = 0.75

/** The window the per-hour revenue and costs are averaged over: the last simulated minute. */
const val AVERAGE_WINDOW_MS = 60_000.0

/** Incidents that keep calls from reaching a service at all: nothing can be put in a cache that's behind one. */
private val UNREACHABLE = setOf(Incident.POWER_OUTAGE, Incident.CERT_EXPIRED, Incident.DNS)

class Service internal constructor(val spec: ServiceSpec, sim: Simulation) {
    val name: String get() = spec.name
    internal val podList = ArrayList<Pod>()
    val pods: List<Pod> get() = podList
    internal val waiting = ArrayDeque<Job>()
    val queue: List<Job> get() = waiting
    var incident: Incident? = null
        internal set
    internal var incidentTimer: Scheduler.Timer? = null
    val stats = RollingStats(10_000.0)
    val breaker = CircuitBreaker(onTransition = { sim.breakerChanged(this, it) })
    internal var lastScaleAt = -1e18
    internal val loadSamples = ArrayDeque<Double>()

    /** The autoscaler's load, smoothed over about ten seconds: what a scale-down goes by (see [Simulation.autoscale]). */
    internal var calmLoad = Double.NaN

    /** Smoothed share of capacity actually computing (not blocked on downstream calls). */
    var cpuUtil = 0.0
        internal set

    /** Smoothed share of worker slots occupied (computing or blocked). */
    var threadUtil = 0.0
        internal set

    var callsServed = 0L
        internal set
    var callsFailed = 0L
        internal set
    var wastedCalls = 0L
        internal set

    /** Calls that never arrived (DNS failure). */
    var lostCalls = 0L
        internal set

    /** Dollars spent on this station so far (pods, instances or per-call fees; see [Pricing]). */
    var cost = 0.0
        internal set

    /** What it costs right now, per hour. For a third-party API: its calls over the last 10 s, at that rate. */
    var costPerHour = 0.0
        internal set

    /** Calls to a third-party API (each one billed, retries included). */
    var billedCalls = 0L
        internal set

    /** Calls refused at the start because too little of the caller's deadline was left (deadline propagation). */
    var shedCalls = 0L
        internal set

    /** Calls this station failed fast because its own bulkhead for the station called was full. */
    var bulkheadRejections = 0L
        internal set

    /** Of [shedCalls], how many would probably have made it in time had they been started (a what-if roll). */
    var shedInVain = 0L
        internal set

    /** How long its own work has been taking lately (a moving average): what it expects the next call to take. */
    var workEstimateMs = spec.latency.medianMs
        internal set

    /** A cache's stock ([ServiceSpec.cache]): when each one was put in, oldest first. */
    internal val stockedAt = ArrayDeque<Double>()
    val stock: Int get() = stockedAt.size

    /** When the oldest one in stock was put in, or null with nothing in stock. */
    val oldestStockedAt: Double? get() = stockedAt.firstOrNull()

    var cacheHits = 0L
        internal set
    var cacheMisses = 0L
        internal set

    /** Stock thrown out: past its time to live, or with no room for it (or no cache to put it in). */
    var expired = 0L
        internal set
    var binned = 0L
        internal set

    /** Stock gone with a crashed cache instance. */
    var lost = 0L
        internal set

    val readyPods: Int get() = podList.count { it.state == PodState.READY }

    /** Floor-crew servers here right now (helping, or on chore duty). */
    val crewHere: Int get() = podList.count { it.crew != null && it.state != PodState.GONE && it.state != PodState.DRAINING }
    val activePods: Int get() = podList.count { it.state != PodState.DRAINING && it.state != PodState.GONE }
    /** Usable worker slots: ready pods, minus anything lost to a pool leak. */
    val capacity: Int get() = podList.sumOf { if (it.state == PodState.READY) spec.workersPerPod - it.leaked else 0 }
    val inFlight: Int get() = podList.sumOf { it.activeJobs.size }

    internal fun freePod(): Pod? = podList.filter { it.hasFreeSlot }.minByOrNull { it.activeJobs.size }
}

class Simulation(val topology: Topology, val config: SimConfig = SimConfig(), seed: Long = 42L) {
    val scheduler = Scheduler()
    private val rng = Random(seed)
    val now: Double get() = scheduler.now

    val services: List<Service> = topology.services.map { Service(it, this) }
    private val byName = services.associateBy { it.name }
    fun service(name: String): Service = byName.getValue(name)
    val ingress: Service = service(topology.ingress)

    /** The floor crew (empty if the topology has none). */
    val crew: List<CrewMember> = (1..(topology.crew?.size ?: 0)).map { CrewMember(it) }

    /** The durable streams, and which ones each service consumes. */
    val streams: List<Stream> = topology.streams.map { Stream(it, service(it.consumer)) }
    private val streamByName = streams.associateBy { it.name }
    fun stream(name: String): Stream = streamByName.getValue(name)
    private val consumes: Map<Service, List<Stream>> = streams.groupBy { it.consumer }
    fun streamsOf(svc: Service): List<Stream> = consumes[svc] ?: emptyList()
    private var nextMessageId = 1L

    /** Orders answered with 202 and finished asynchronously. */
    var acceptedOrders = 0L
        private set
    var refundsIssued = 0L
        private set

    /** Orders that went out short of a dish (206). */
    var partialOrdersServed = 0L
        private set

    /** Refunds that ended up in the dead-letter queue: customers out of pocket. */
    var refundsLost = 0L
        private set

    /** Refunds paid twice because a non-idempotent consumer processed a duplicate. */
    var doubleRefunds = 0L
        private set

    /** Lost refunds that were paid after all, once redriven from the dead-letter queue. */
    var refundsRecovered = 0L
        private set

    private val listeners = ArrayList<SimListener>()
    fun addListener(l: SimListener) {
        listeners += l
    }

    private var nextJobId = 1L
    private var nextRequestId = 1L
    private var nextPodId = 1

    // --- headline numbers ---------------------------------------------------------------
    val requestStats = RollingStats(10_000.0)
    /** Per menu item (endpoint) outcomes over the last 10 s. */
    val endpointStats: Map<Endpoint, RollingStats> = topology.endpoints.associateWith { RollingStats(10_000.0) }
    var totalRetries = 0L
        private set
    var totalTimeouts = 0L
        private set
    val budget = ErrorBudget(topology.sloTarget)
    var totalRequests = 0L
        private set
    var succeeded = 0L
        private set
    var failed = 0L
        private set
    /** Cents paid by served customers ([Pricing.pays]). */
    var sales = 0L
        private set

    /** Cents given back as vouchers to angry customers ([Pricing.voucher]). */
    var vouchers = 0L
        private set

    /** Net revenue in points (a point is a cent): sales minus vouchers, before the bill. */
    val earned: Long get() = sales - vouchers

    /** Dollars spent so far: pods, serverless instances, the floor crew and third-party fees (see [Pricing]). */
    var bill = 0.0
        private set

    /** What the whole joint costs right now, per hour: the pods, instances and crew there are now, the calls being paid for. */
    var billPerHour = 0.0
        private set

    /** Dollars taken so far: [earned] points, a point being a cent. */
    val revenue: Double get() = earned / 100.0

    /** Revenue minus the bill so far, in dollars ([score] counts the same in cents). */
    val profit: Double get() = revenue - bill

    /** Revenue per hour, averaged over the last [AVERAGE_WINDOW_MS] (or since the start, if that is sooner). */
    var revenuePerHour = 0.0
        private set

    /** The bill per hour, averaged over the same window as [revenuePerHour]; [billPerHour] is the rate right now. */
    var costsPerHour = 0.0
        private set

    /** [revenuePerHour] minus [costsPerHour]. */
    val profitPerHour: Double get() = revenuePerHour - costsPerHour

    /** The till's readings (time, points earned, bill) at each bill run, back to the start of the averaging window. */
    private class Till(val at: Double, val earned: Long, val bill: Double)
    private val tills = ArrayDeque<Till>().apply { add(Till(0.0, 0, 0.0)) }

    /** Dollars paid to the floor crew so far. */
    var crewCost = 0.0
        private set

    /** The score: net revenue, minus the bill, in cents. */
    val score: Long get() = earned - (bill * 100).toLong()
    val failuresByCode = sortedMapOf<Int, Long>()
    private val inFlight = LinkedHashMap<Long, Request>()
    val activeRequests: Collection<Request> get() = inFlight.values
    val log = ArrayDeque<LogEntry>()

    private val rateLimiter = TokenBucket(config.rateLimitRps, config.rateLimitBurst)

    /** For what-if rolls only, so they don't change what actually happens. */
    private val whatIf = Random(seed xor 0x5DEECE66DL)
    private var billedUntil = 0.0
    private var spikeUntil = -1.0
    private var spikeMultiplier = 1.0
    private var nextChaosAt = 20_000.0
    private val totalWeight = topology.endpoints.sumOf { it.weight }

    val currentRps: Double get() = config.baseRps * (if (now < spikeUntil) spikeMultiplier else 1.0)
    val spikeActive: Boolean get() = now < spikeUntil

    init {
        for (svc in services) repeat(svc.spec.pods) { addPod(svc, coldStart = false) }
        scheduleArrival()
        every(250.0) { sampleUtilization() }
        every(250.0) { payTheBills() }
        every(250.0) { services.forEach(::throwOutStale) }
        every(1_000.0) { autoscale() }
        every(1_000.0) { chaosMonkey() }
        every(250.0) { incidentTick() }
        every(500.0) { scaleServerlessToZero() }
        if (crew.isNotEmpty()) every(500.0) { dispatchCrew() }
        if (streams.isNotEmpty()) every(200.0) { consumes.keys.forEach(::pull) }
    }

    /** Advance simulated time by [ms]. */
    fun advance(ms: Double) = scheduler.advanceTo(now + ms)

    private fun every(periodMs: Double, action: () -> Unit) {
        scheduler.schedule(periodMs) {
            action()
            every(periodMs, action)
        }
    }

    // ===================================================================================
    // Traffic
    // ===================================================================================

    private fun scheduleArrival() {
        val rate = currentRps
        if (rate <= 0.0) {
            scheduler.schedule(100.0) { scheduleArrival() }
            return
        }
        // Poisson arrivals, re-evaluated at least every 250 ms so rate changes take effect quickly.
        val gap = -ln(1.0 - rng.nextDouble()) / rate * 1000.0
        if (gap > 250.0) {
            scheduler.schedule(250.0) { scheduleArrival() }
            return
        }
        scheduler.schedule(gap) {
            arrive()
            scheduleArrival()
        }
    }

    private fun pickEndpoint(): Endpoint {
        var r = rng.nextDouble() * totalWeight
        for (e in topology.endpoints) {
            r -= e.weight
            if (r <= 0) return e
        }
        return topology.endpoints.last()
    }

    /** A customer comes through the door. */
    private fun arrive() {
        val req = Request(nextRequestId++, pickEndpoint(), now, rng.nextInt(1 shl 16))
        val walk = config.walkInMs.coerceAtLeast(0.0)
        req.arrivedAt = now + walk
        req.walkingIn = walk > 0.0
        totalRequests++
        inFlight[req.id] = req
        listeners.forEach { it.onRequestArrived(req) }
        rateLimiter.ratePerSec = config.rateLimitRps
        rateLimiter.burst = config.rateLimitBurst
        if (config.rateLimiterEnabled && !rateLimiter.tryAcquire(now)) {
            // turned away at the door: never got to the counter
            req.arrivedAt = now
            req.walkingIn = false
            finishRequest(req, Outcome.rateLimited())
            return
        }
        if (walk > 0.0) scheduler.schedule(walk) { reachCounter(req) } else reachCounter(req)
    }

    /** The customer is at the counter: the request reaches the ingress (straight to a cashier, or into the line). */
    private fun reachCounter(req: Request) {
        req.walkingIn = false
        req.arrivedAt = now
        if (req.outcome != null) return
        if (req.endpoint.asyncOrder != null) {
            // An async order: the customer waits for the food, not just for the counter's answer.
            scheduler.schedule(req.endpoint.patienceMs) {
                if (req.outcome == null) {
                    totalTimeouts++
                    finishRequest(req, Outcome(504, "Gave up waiting"))
                }
            }
        }
        invoke(req.endpoint.root, req, null, 0) { o ->
            if (o.ok && req.trail != null) accept(req) else finishRequest(req, o)
        }
    }

    /** The counter said 202: the order number is handed out and the kitchen takes it from here. */
    private fun accept(req: Request) {
        if (req.outcome != null || req.accepted) return
        req.acceptedAt = now
        acceptedOrders++
        listeners.forEach { it.onAccepted(req) }
        val overdueAt = req.arrivedAt + req.endpoint.patienceMs * PARTIAL_AT
        scheduler.schedule((overdueAt - now).coerceAtLeast(0.0)) { kitchenOverdue(req) }
    }

    /** The customer has waited most of their patience: with [SimConfig.partialOrders], ship what's ready. */
    private fun kitchenOverdue(req: Request) {
        val trail = req.trail ?: return
        if (req.outcome != null || trail.joined || trail.failed) return
        trail.overdue = true
        if (config.partialOrders && trail.msgs.any { it.kind == MessageKind.LEG && it.state == MessageState.ACKED }) {
            join(trail, trail.owner, trail.ownerPod)
        }
    }

    /**
     * Every dish that is coming is in (or the order is overdue): the order goes to the pass. Dishes not ready yet
     * are cancelled: the kitchen can drop them, and the customer is refunded for them once served.
     */
    private fun join(trail: OrderTrail, from: Service?, fromPod: Pod?) {
        trail.joined = true
        val missing = trail.msgs.filter { it.kind == MessageKind.LEG && it.state != MessageState.ACKED }
        for (m in missing) if (m.state != MessageState.DEAD) m.cancelled = true
        trail.missing = missing.mapNotNull { it.leg }
        if (trail.partial) {
            val what = trail.missing.joinToString(", ") { it.stream.substringAfterLast('.') }
            val why = if (missing.all { it.state == MessageState.DEAD }) "it was dead-lettered" else "the kitchen can't make it in time"
            log(Severity.WARN, "ORD-${trail.request.id} goes out without $what: $why")
        }
        enqueue(stream(trail.order.join), trail.request, MessageKind.JOIN, from, trail, fromPod = fromPod)
    }

    private fun finishRequest(req: Request, outcome: Outcome) {
        if (req.outcome != null) return
        req.outcome = if (outcome == Outcome.OK && req.degraded) Outcome.DEGRADED else outcome
        req.finishedAt = now
        inFlight.remove(req.id)
        requestStats.record(now, outcome.ok, req.latencyMs)
        endpointStats[req.endpoint]?.record(now, outcome.ok, req.latencyMs)
        if (outcome.ok) {
            succeeded++
            budget.success()
            sales += topology.pricing.pays(outcome.code, req.degraded, req.latencyMs)
        } else {
            failed++
            budget.failure()
            vouchers += topology.pricing.voucher
            failuresByCode.merge(outcome.code, 1L, Long::plus)
        }
        if (outcome.ok) {
            req.whenServed.forEach { it() }
        } else {
            req.trail?.let { trail ->
                // Whatever the kitchen still does for this order is wasted now; and the customer paid.
                trail.msgs.forEach { m -> m.jobs.forEach { if (it.state != JobState.DONE) it.abandoned = true } }
                compensate(trail)
            }
        }
        req.whenServed.clear()
        listeners.forEach { it.onRequestFinished(req) }
    }

    fun touristBus(multiplier: Double = 4.0, durationMs: Double = 8_000.0) {
        spikeMultiplier = multiplier
        spikeUntil = now + durationMs
        log(Severity.WARN, "Tour bus arrived! Traffic ×${multiplier.toInt()} for ${(durationMs / 1000).toInt()} s")
    }

    // ===================================================================================
    // Call execution
    // ===================================================================================

    private fun runSteps(steps: List<Step>, req: Request, parent: Job, index: Int, done: (Outcome) -> Unit) {
        if (index >= steps.size) return done(Outcome.OK)
        runStep(steps[index], req, parent) { o ->
            if (parent.state == JobState.DONE) return@runStep
            if (!o.ok) done(o) else runSteps(steps, req, parent, index + 1, done)
        }
    }

    private fun runStep(step: Step, req: Request, parent: Job, done: (Outcome) -> Unit) {
        when (step) {
            is Call -> invoke(step, req, parent, 0, done)
            is Parallel -> {
                if (step.branches.isEmpty()) return done(Outcome.OK)
                var remaining = step.branches.size
                var settled = false
                for (branch in step.branches) {
                    if (settled) break
                    runStep(branch, req, parent) { o ->
                        if (settled) return@runStep
                        if (!o.ok) {
                            settled = true
                            done(o)
                        } else if (--remaining == 0) {
                            settled = true
                            done(Outcome.OK)
                        }
                    }
                }
            }
            is AsyncOrder -> startAsyncOrder(step, req, parent, done)
            is Publish -> {
                if (step.whenServed) {
                    req.whenServed += {
                        if (rng.nextDouble() < step.fraction) {
                            val target = service(step.service)
                            listeners.forEach { it.onPublishScheduled(req, target, now + step.delayMs) }
                            scheduler.schedule(step.delayMs) { publish(step, req, parent) }
                        }
                    }
                } else if (rng.nextDouble() < step.fraction) {
                    val target = service(step.service)
                    listeners.forEach { it.onPublishScheduled(req, target, now + step.delayMs) }
                    if (step.delayMs > 0) scheduler.schedule(step.delayMs) { publish(step, req, parent) } else publish(step, req, parent)
                }
                done(Outcome.OK)
            }
            is CacheAside -> {
                // a hit takes one from the stock (see takeFromStock); a miss, or no answer, means cooking one
                val lookup = Call(step.cache, step.timeoutMs)
                invoke(lookup, req, parent, 0) { o ->
                    if (o.ok && o != Outcome.MISS) {
                        req.cacheHits++
                        done(Outcome.OK)
                    } else {
                        runStep(step.onMiss, req, parent, done)
                    }
                }
            }
        }
    }

    /** When each caller -> callee bulkhead last made the log (so a full one says so every few seconds, not every call). */
    private val bulkheadLogged = HashMap<Pair<Service, Service>, Double>()

    private fun bulkheadFull(caller: Job, to: Service, limit: Int) {
        caller.service.bulkheadRejections++
        listeners.forEach { it.onBulkheadFull(caller, to) }
        val key = caller.service to to
        if (now - (bulkheadLogged[key] ?: Double.NEGATIVE_INFINITY) >= 5_000.0) {
            bulkheadLogged[key] = now
            log(Severity.WARN, "Bulkhead full: ${caller.service.name} lets at most $limit threads a pod wait on ${to.name}; failing fast")
        }
    }

    private fun invoke(call: Call, req: Request, parent: Job?, attempt: Int, done: (Outcome) -> Unit) {
        if (parent != null && parent.state == JobState.DONE) return // the calling thread is gone
        val svc = service(call.service)
        val from = parent?.service
        val useBreaker = parent != null && config.circuitBreakersEnabled
        if (useBreaker && !svc.breaker.allow(now)) {
            listeners.forEach { it.onShortCircuit(from, svc, parent) }
            if (call.optional) {
                req.degraded = true
                done(Outcome.OK)
            } else {
                done(Outcome.circuitOpen())
            }
            return
        }

        // the calling pod's bulkhead for this station: full, so don't tie up another thread waiting on it
        val bulkPod = if (config.bulkheadsEnabled && call.bulkhead > 0) parent?.pod else null
        if (bulkPod != null && bulkPod.waitingOn(svc.name) >= call.bulkhead) {
            bulkheadFull(parent!!, svc, call.bulkhead)
            if (call.optional) {
                req.degraded = true
                done(Outcome.OK)
            } else {
                done(Outcome.bulkheadFull())
            }
            return
        }
        bulkPod?.callsOut?.merge(svc.name, 1, Int::plus)

        val job = Job(nextJobId++, req, svc, call, parent, attempt, now)
        if (parent == null) req.rootJob = job
        var settled = false
        var timeoutTimer: Scheduler.Timer? = null

        fun settle(o: Outcome) {
            if (settled) return
            settled = true
            timeoutTimer?.cancel()
            bulkPod?.callsOut?.merge(svc.name, -1, Int::plus)
            if (useBreaker) svc.breaker.record(o.ok, now)
            val canRetry = !o.ok && config.retriesEnabled && attempt < call.retries &&
                (parent == null || parent.state != JobState.DONE)
            when {
                canRetry -> {
                    req.retries++
                    totalRetries++
                    val backoff = 40.0 * 2.0.pow(attempt) * (0.5 + rng.nextDouble())
                    scheduler.schedule(backoff) { invoke(call, req, parent, attempt + 1, done) }
                }
                !o.ok && call.optional -> {
                    req.degraded = true
                    done(Outcome.OK)
                }
                else -> done(o)
            }
        }

        job.onDone = ::settle
        timeoutTimer = scheduler.schedule(call.timeoutMs) {
            if (!settled) {
                job.abandoned = true
                totalTimeouts++
                listeners.forEach { it.onTimeout(job) }
                settle(Outcome.timeout())
            }
        }
        listeners.forEach { it.onCall(from, job) }
        submit(svc, job)
    }

    /** Sends an event: a job nobody waits for. */
    private fun publish(step: Publish, req: Request, parent: Job) {
        val svc = service(step.service)
        val job = Job(nextJobId++, req, svc, Call(step.service, timeoutMs = Double.POSITIVE_INFINITY), parent, 0, now, async = true)
        listeners.forEach { it.onCall(parent.service, job) }
        submit(svc, job)
    }

    private fun submit(svc: Service, job: Job) {
        when (svc.incident) {
            Incident.POWER_OUTAGE -> reject(svc, job, Outcome.refused())
            Incident.CERT_EXPIRED -> reject(svc, job, Outcome(525, "TLS handshake failed"))
            Incident.DNS -> {
                // The call never reaches the service; the caller only finds out when its timeout fires.
                job.state = JobState.DONE
                job.outcome = Outcome(504, "NXDOMAIN")
                job.finishedAt = now
                svc.lostCalls++
            }
            else -> {
                val pod = svc.freePod()
                when {
                    pod != null && tooLate(svc, job) -> shed(svc, job, pod)
                    pod != null -> start(svc, job, pod)
                    svc.waiting.size < svc.spec.queueCapacity -> {
                        svc.waiting.addLast(job)
                        if (svc.spec.serverless) coldStartFor(svc)
                    }
                    else -> reject(svc, job, Outcome.queueFull())
                }
            }
        }
    }

    /** Serverless: one new instance per waiting call, up to the concurrency limit. */
    private fun coldStartFor(svc: Service) {
        val booting = svc.podList.count { it.state == PodState.STARTING }
        val max = svc.spec.autoscale?.maxPods ?: maxOf(1, svc.spec.pods)
        if (booting >= svc.waiting.size || svc.activePods >= max) return
        if (svc.activePods == 0) log(Severity.INFO, "${svc.name}: scaling from zero (cold start)")
        addPod(svc)
    }

    private fun scaleServerlessToZero() {
        for (svc in services) {
            if (!svc.spec.serverless || svc.waiting.isNotEmpty()) continue
            for (pod in svc.podList.toList()) {
                if (pod.state == PodState.READY && pod.activeJobs.isEmpty() && now - pod.idleSince >= svc.spec.idleTimeoutMs) {
                    removePod(svc, pod)
                    if (svc.activePods == 0) log(Severity.INFO, "${svc.name}: scaled to zero")
                }
            }
        }
    }

    /** When the caller (or its caller, and so on) gives up: the deadline that propagates down the chain. */
    fun deadlineOf(job: Job): Double {
        var d = Double.POSITIVE_INFINITY
        var j: Job? = job
        while (j != null) {
            d = minOf(d, j.createdAt + j.call.timeoutMs)
            j = j.parent
        }
        return d
    }

    /**
     * Deadline propagation's price: a station that knows the deadline won't start a call with less time left than
     * its work has been taking lately ([Service.workEstimateMs]). Most of those would miss anyway, which saves the
     * work; but work times vary, and some would have made it.
     */
    private fun tooLate(svc: Service, job: Job): Boolean =
        config.deadlinePropagation && !job.async && job.message == null && job.parent != null &&
            deadlineOf(job) - now < svc.workEstimateMs

    private fun shed(svc: Service, job: Job, pod: Pod) {
        svc.shedCalls++
        // its own work alone, had it started: if even that would have fit, the shedding cost a success (probably)
        if (svc.spec.latency.sample(whatIf) * slowdown(svc, pod) <= deadlineOf(job) - now) svc.shedInVain++
        reject(svc, job, Outcome.tooLate())
    }

    private fun reject(svc: Service, job: Job, outcome: Outcome) {
        job.state = JobState.DONE
        job.outcome = outcome
        job.finishedAt = now
        svc.callsFailed++
        svc.stats.record(now, false, 0.0)
        listeners.forEach { it.onCallReturned(job, outcome) }
        job.onDone?.invoke(outcome)
    }

    private fun start(svc: Service, job: Job, pod: Pod) {
        job.state = JobState.PROCESSING
        job.pod = pod
        job.startedAt = now
        pod.activeJobs += job
        if (svc.spec.external) {
            // somebody else's computer, billed per call
            val fee = topology.pricing.perExternalCall
            svc.billedCalls++
            svc.cost += fee
            bill += fee
        }
        if (svc.spec.fetchesFirst && job.call.then.isNotEmpty()) {
            // the ingredients first, then the cooking
            job.state = JobState.BLOCKED
            runSteps(job.call.then, job.request, job, 0) { o ->
                when {
                    job.state == JobState.DONE -> {} // crashed, or given up on, meanwhile
                    !o.ok -> finishJob(job, o)
                    else -> {
                        job.fetched = true
                        job.state = JobState.PROCESSING
                        work(svc, job, pod)
                    }
                }
            }
            return
        }
        work(svc, job, pod)
    }

    private fun work(svc: Service, job: Job, pod: Pod) {
        val work = svc.spec.latency.sample(rng) * slowdown(svc, pod)
        job.workTimer = scheduler.schedule(work) { completeWork(svc, job) }
    }

    /** How much longer than usual work takes on [pod] right now. */
    private fun slowdown(svc: Service, pod: Pod): Double {
        var multiplier = when (svc.incident) {
            Incident.THROTTLED -> 5.0
            Incident.DISK_FULL -> 1.5 // fsync retries
            Incident.CRASHLOOP -> 1.0 + (now - pod.stateSince) / 2_500.0 // swapping as memory fills up
            else -> 1.0
        }
        if (pod.crew != null && !svc.spec.crewOnly) multiplier *= topology.crew?.helperSlowdown ?: 1.0
        return multiplier
    }

    private fun completeWork(svc: Service, job: Job) {
        val pod = job.pod
        if (pod != null && pod.frozen(now)) {
            // Stop-the-world GC: nothing finishes until the pause is over.
            job.workTimer = scheduler.schedule(pod.frozenUntil - now) { completeWork(svc, job) }
            return
        }
        svc.workEstimateMs = svc.workEstimateMs * 0.9 + (now - job.startedAt) * 0.1
        val errorRate = svc.spec.errorRate + (if (svc.incident == Incident.BAD_DEPLOY) 0.6 else 0.0)
        when {
            svc.incident == Incident.DISK_FULL && rng.nextDouble() < 0.5 -> finishJob(job, Outcome(507, "No space left on device"))
            rng.nextDouble() < errorRate -> finishJob(job, Outcome.error())
            job.call.then.isEmpty() -> finishJob(job, if (svc.spec.cache != null && !takeFromStock(svc)) Outcome.MISS else Outcome.OK)
            job.fetched -> finishJob(job, Outcome.OK)
            config.deadlinePropagation && job.abandoned -> finishJob(job, Outcome.deadline())
            else -> {
                job.state = JobState.BLOCKED
                runSteps(job.call.then, job.request, job, 0) { o -> finishJob(job, o) }
            }
        }
    }

    /** A lookup in [svc]'s stock: takes the oldest one, if there is one. */
    private fun takeFromStock(svc: Service): Boolean {
        throwOutStale(svc)
        if (svc.stockedAt.isEmpty()) {
            svc.cacheMisses++
            return false
        }
        svc.stockedAt.removeFirst()
        svc.cacheHits++
        return true
    }

    /** A cook's batch: the rest of it into the cache, as much as fits. Only a cache that's up can take any. */
    private fun restock(cook: Job, refill: Refill) {
        val cache = service(refill.cache)
        val spec = cache.spec.cache ?: return
        // a caller that gave up doesn't want its own one either: that goes in too
        val batch = refill.count + if (cook.abandoned) 1 else 0
        if (batch <= 0) return
        val reachable = cache.readyPods > 0 && cache.incident !in UNREACHABLE
        throwOutStale(cache)
        val kept = if (reachable) minOf(batch, spec.capacity - cache.stockedAt.size).coerceAtLeast(0) else 0
        repeat(kept) { cache.stockedAt.addLast(now) }
        cache.binned += batch - kept
        listeners.forEach { it.onCacheStocked(cache, cook, kept, batch - kept) }
    }

    private fun throwOutStale(svc: Service) {
        val ttl = svc.spec.cache?.ttlMs ?: return
        var n = 0
        while (svc.stockedAt.isNotEmpty() && now - svc.stockedAt.first() >= ttl) {
            svc.stockedAt.removeFirst()
            n++
        }
        if (n == 0) return
        svc.expired += n
        listeners.forEach { it.onCacheExpired(svc, n) }
    }

    private fun finishJob(job: Job, outcome: Outcome) {
        if (job.state == JobState.DONE) return
        val svc = job.service
        job.state = JobState.DONE
        job.outcome = outcome
        job.finishedAt = now
        job.workTimer?.cancel()
        val pod = job.pod
        pod?.activeJobs?.remove(job)
        if (pod != null && pod.activeJobs.isEmpty()) pod.idleSince = now
        if (pod != null && svc.incident == Incident.POOL_LEAK && pod.state == PodState.READY &&
            pod.leaked < svc.spec.workersPerPod && rng.nextDouble() < 0.2
        ) {
            pod.leaked++
        }
        if (outcome.ok) svc.callsServed++ else svc.callsFailed++
        if (job.abandoned) svc.wastedCalls++
        svc.stats.record(now, outcome.ok, now - job.createdAt)
        if (outcome.ok) job.call.refill?.let { restock(job, it) }
        listeners.forEach { it.onCallReturned(job, outcome) }
        job.onDone?.invoke(outcome)
        if (pod != null) {
            if (pod.state == PodState.DRAINING && pod.activeJobs.isEmpty()) removePod(svc, pod)
            dispatch(svc)
        }
    }

    private fun dispatch(svc: Service) {
        while (svc.waiting.isNotEmpty()) {
            val job = svc.waiting.first()
            if (config.deadlinePropagation && job.abandoned) {
                svc.waiting.removeFirst()
                finishJob(job, Outcome.deadline())
                continue
            }
            val pod = svc.freePod() ?: break
            svc.waiting.removeFirst()
            if (tooLate(svc, job)) shed(svc, job, pod) else start(svc, job, pod)
        }
        // Callers waiting on a synchronous answer go first; then the consumer pulls from its streams.
        if (svc.waiting.isEmpty()) pull(svc)
    }

    // ===================================================================================
    // Durable streams: at-least-once delivery with acks, redelivery and a dead-letter queue
    // ===================================================================================

    private fun startAsyncOrder(step: AsyncOrder, req: Request, parent: Job, done: (Outcome) -> Unit) {
        // Publishing the dishes is all-or-nothing (think transactional outbox): a full stream refuses the order.
        val full = step.legs.map { stream(it.stream) }.firstOrNull { it.backlog.size + it.retrying.size >= it.spec.maxBacklog }
        val trail = OrderTrail(req, step, now, parent.service, parent.pod)
        req.trail = trail
        if (full != null) {
            full.rejected++
            trail.failed = true
            trail.refusedBy = full
            log(Severity.WARN, "Stream ${full.name} is full: ${parent.service.name} can't publish the order")
            if (req.outcome != null) compensate(trail)
            return done(Outcome(503, "Stream full"))
        }
        for (leg in step.legs) enqueue(stream(leg.stream), req, MessageKind.LEG, parent.service, trail, leg, parent.pod)
        // The order-service already took the money: if the customer has already gone, refund at once.
        if (req.outcome?.ok == false) compensate(trail)
        done(Outcome.OK)
    }

    private fun enqueue(
        st: Stream,
        req: Request,
        kind: MessageKind,
        from: Service?,
        trail: OrderTrail?,
        leg: Leg? = null,
        fromPod: Pod? = null,
    ): StreamMessage {
        val msg = StreamMessage(nextMessageId++, st, req, kind, now, from, leg, fromPod)
        trail?.msgs?.add(msg)
        st.published++
        st.backlog.addLast(msg)
        listeners.forEach { it.onStreamPublished(msg) }
        pull(st.consumer)
        return msg
    }

    /** The consumer can't reach the broker (or isn't there at all). */
    private fun cutOff(svc: Service) =
        svc.incident == Incident.POWER_OUTAGE || svc.incident == Incident.DNS || svc.incident == Incident.CERT_EXPIRED

    /** Pull consumer: while [svc] has a free worker, it takes the oldest message from its streams. */
    private fun pull(svc: Service) {
        val mine = consumes[svc] ?: return
        if (cutOff(svc) || svc.waiting.isNotEmpty()) return
        while (true) {
            val st = mine.filter { it.backlog.isNotEmpty() && it.inFlightMsgs.size < it.spec.maxInFlight }
                .minByOrNull { it.backlog.first().publishedAt } ?: return
            val msg = st.backlog.first()
            if (msg.stale && config.deadlinePropagation) {
                // The customer left: the consumer checks the order's deadline and drops it unprocessed.
                st.backlog.removeFirst()
                st.droppedStale++
                ack(msg, null)
                continue
            }
            val pod = svc.freePod() ?: return
            st.backlog.removeFirst()
            deliver(st, msg, pod)
        }
    }

    private fun deliver(st: Stream, msg: StreamMessage, pod: Pod) {
        msg.deliveries++
        if (msg.deliveries > 1) st.redelivered++
        msg.state = MessageState.IN_FLIGHT
        st.inFlightMsgs += msg
        // An idempotent consumer checks and records the message id in the shared store: no store, no ack.
        val store = topology.dedupeStore
        val steps = if (config.idempotentConsumers && store != null) {
            listOf(Call(store.service, store.timeoutMs, store.retries, dedupe = true)) + st.spec.then
        } else {
            st.spec.then
        }
        val job = Job(
            nextJobId++, msg.request, st.consumer, Call(st.consumer.name, Double.POSITIVE_INFINITY, then = steps),
            null, msg.deliveries - 1, now, async = true, message = msg,
        )
        if (msg.stale) job.abandoned = true
        msg.current = job
        msg.jobs += job
        job.onDone = { o -> delivered(msg, job, o) }
        msg.ackTimer = scheduler.schedule(st.spec.ackWaitMs) { ackTimeout(msg, job) }
        listeners.forEach { it.onCall(null, job) }
        start(st.consumer, job, pod)
    }

    /** No ack in time: the broker assumes the consumer died and hands the message out again. */
    private fun ackTimeout(msg: StreamMessage, job: Job) {
        val st = msg.stream
        if (msg.current !== job || msg.state != MessageState.IN_FLIGHT) return
        if (msg.deliveries >= st.spec.maxDeliver) return // out of redeliveries: just keep waiting for this one
        st.ackTimeouts++
        msg.current = null
        st.inFlightMsgs -= msg
        msg.state = MessageState.PENDING
        st.backlog.addFirst(msg)
        listeners.forEach { it.onRedelivery(msg, "No ACK in ${st.spec.ackWaitMs.toLong()}ms") }
        pull(st.consumer) // the slow delivery keeps cooking: if both finish, that's a duplicate
    }

    private fun delivered(msg: StreamMessage, job: Job, o: Outcome) {
        val st = msg.stream
        if (msg.current === job) {
            msg.ackTimer?.cancel()
            msg.current = null
            st.inFlightMsgs -= msg
        }
        when {
            msg.state == MessageState.ACKED || msg.state == MessageState.DEAD -> if (o.ok) duplicate(msg, job)
            o.ok || msg.stale -> ack(msg, job) // first success wins; for a gone customer, the consumer just moves on
            msg.current == null && msg.state == MessageState.IN_FLIGHT -> nack(msg, o)
            else -> Unit // an older delivery failed; a newer one is already on it (or queued)
        }
        pull(st.consumer)
    }

    private fun ack(msg: StreamMessage, job: Job?) {
        val st = msg.stream
        msg.ackTimer?.cancel()
        msg.current = null
        st.inFlightMsgs -= msg
        st.backlog.remove(msg)
        st.retrying.remove(msg)
        msg.state = MessageState.ACKED
        msg.settledAt = now
        st.acked++
        listeners.forEach { it.onMessageAcked(msg, job) }
        if (job != null) settled(msg, ok = true, by = job)
    }

    /** The work failed: deliver again after a pause, or give up and dead-letter it. */
    private fun nack(msg: StreamMessage, o: Outcome) {
        val st = msg.stream
        if (msg.deliveries >= st.spec.maxDeliver) return deadLetter(msg, "${o.code} ${o.reason}")
        msg.state = MessageState.PENDING
        st.retrying += msg
        listeners.forEach { it.onRedelivery(msg, "Failed: ${o.code} ${o.reason}") }
        scheduler.schedule(st.spec.redeliverDelayMs) {
            if (st.retrying.remove(msg) && msg.state == MessageState.PENDING) {
                st.backlog.addFirst(msg)
                pull(st.consumer)
            }
        }
    }

    private fun deadLetter(msg: StreamMessage, reason: String) {
        val st = msg.stream
        msg.state = MessageState.DEAD
        msg.deadReason = reason
        msg.lastDeadReason = reason
        msg.settledAt = now
        st.deadLettered++
        st.dead.addLast(msg)
        if (st.dead.size > 500) st.dead.removeFirst() // retention: the oldest are gone for good
        log(Severity.BAD, "Dead-lettered: ORD-${msg.request.id} on ${st.name} after ${msg.deliveries} tries ($reason)")
        listeners.forEach { it.onDeadLetter(msg) }
        settled(msg, ok = false, by = msg.jobs.lastOrNull())
    }

    private fun duplicate(msg: StreamMessage, job: Job) {
        val st = msg.stream
        st.duplicates++
        val deduped = config.idempotentConsumers
        if (deduped) st.deduped++
        if (!deduped && msg.kind == MessageKind.REFUND) {
            doubleRefunds++
            log(Severity.BAD, "Double refund for ORD-${msg.request.id}: the same refund was processed twice")
        }
        listeners.forEach { it.onDuplicate(msg, job, deduped) }
    }

    /** The business meaning of a message being done (or dead); [by] is the delivery that did the work. */
    private fun settled(msg: StreamMessage, ok: Boolean, by: Job? = null) {
        val req = msg.request
        val trail = req.trail
        when (msg.kind) {
            MessageKind.LEG -> {
                if (trail == null) return
                trail.legsLeft--
                if (msg.cancelled) return // the order already went out without it
                if (!ok) {
                    if (msg.leg?.optional == true) trail.degraded = true
                    else if (!config.partialOrders && !trail.failed) {
                        trail.failed = true
                        finishRequest(req, Outcome(500, "Dead-lettered"))
                    }
                }
                if (trail.failed || trail.joined) return
                val anyReady = trail.msgs.any { it.kind == MessageKind.LEG && it.state == MessageState.ACKED }
                when {
                    // every dish is done (or dead): the whole order, or what there is of it, goes to the pass
                    trail.legsLeft == 0 && anyReady -> join(trail, msg.stream.consumer, by?.pod)
                    trail.legsLeft == 0 -> {
                        trail.failed = true
                        finishRequest(req, Outcome(500, "Dead-lettered"))
                    }
                    // overdue: the first dish that's ready goes out, with anything else already done
                    trail.overdue && config.partialOrders && anyReady -> join(trail, msg.stream.consumer, by?.pod)
                }
            }
            MessageKind.JOIN -> {
                // a bag packed for a customer who already left (or got their answer): nothing more to do
                if (trail == null || req.outcome != null) return
                if (ok && trail.partial) {
                    partialOrdersServed++
                    finishRequest(req, Outcome.PARTIAL)
                    compensate(trail) // the dishes they paid for and didn't get
                } else if (ok) {
                    if (trail.degraded || trail.missing.isNotEmpty()) req.degraded = true
                    finishRequest(req, Outcome.OK)
                } else {
                    trail.failed = true
                    finishRequest(req, Outcome(500, "Dead-lettered"))
                }
            }
            MessageKind.REFUND -> if (!ok) {
                refundsLost++
                log(Severity.BAD, "Refund for ORD-${req.id} is in the dead-letter queue: a customer is out of pocket")
            } else if (msg.redrives > 0) {
                refundsRecovered++
                log(Severity.GOOD, "Refund for ORD-${req.id} paid after a redrive: the customer is made whole")
            }
        }
    }

    // ===================================================================================
    // Dead-letter redrive
    // ===================================================================================

    /** Redrives the dead-letter queues of every stream [svc] consumes; returns how many messages went back. */
    fun redrive(svc: Service): Int = streamsOf(svc).sumOf { redrive(it) }

    /**
     * Puts every message in [st]'s dead-letter queue back on the stream, with a fresh delivery count. A dish for an
     * order still being made rejoins it; a dish or bag for an order that is over (served without it, failed, or the
     * customer left) is now stale: wasted work, or dropped unread with deadline propagation. A lost refund gets
     * another go. Nothing has changed about why they died, so if the cause isn't fixed they die again.
     */
    fun redrive(st: Stream): Int {
        if (st.dead.isEmpty()) return 0
        val msgs = st.dead.toList()
        st.dead.clear()
        for (m in msgs) {
            m.state = MessageState.PENDING
            m.deliveries = 0
            m.deadReason = null
            m.settledAt = Double.NaN
            m.redrives++
            st.redriven++
            val trail = m.request.trail
            when (m.kind) {
                MessageKind.LEG -> if (trail != null) {
                    trail.legsLeft++ // it will be settled again
                    if (trail.joined || trail.failed || m.request.outcome != null) {
                        m.cancelled = true
                    } else if (m.leg?.optional == true) {
                        trail.degraded = trail.msgs.any { it !== m && it.leg?.optional == true && it.state == MessageState.DEAD }
                    }
                }
                MessageKind.REFUND -> refundsLost = (refundsLost - 1).coerceAtLeast(0)
                MessageKind.JOIN -> Unit
            }
            st.backlog.addLast(m)
            listeners.forEach { it.onRedrive(m) }
        }
        log(Severity.INFO, "Redrove ${msgs.size} dead letter${if (msgs.size == 1) "" else "s"} back onto ${st.name}")
        pull(st.consumer)
        return msgs.size
    }

    // ===================================================================================
    // The bill
    // ===================================================================================

    /** Pods while they exist, serverless instances while they boot or work, the crew always; fees are paid per call. */
    private fun payTheBills() {
        val hours = (now - billedUntil) / 3_600_000.0
        billedUntil = now
        val p = topology.pricing
        var rate = 0.0
        for (svc in services) {
            val r = when {
                svc.spec.external -> svc.stats.snapshot(now).perSecond * 3_600.0 * p.perExternalCall
                svc.spec.serverless -> svc.podList.count { it.state == PodState.STARTING || it.activeJobs.isNotEmpty() } * p.serverlessPerHour
                else -> svc.podList.count { it.crew == null && it.state != PodState.GONE } * p.podPerHour * svc.spec.costFactor
            }
            svc.costPerHour = r
            rate += r
            if (!svc.spec.external) {
                svc.cost += r * hours
                bill += r * hours
            }
        }
        val crewRate = crew.size * p.crewPerHour
        crewCost += crewRate * hours
        bill += crewRate * hours
        billPerHour = rate + crewRate
        averageTheTill()
    }

    /** Revenue and costs per hour over the last minute, so the two can be compared like for like. */
    private fun averageTheTill() {
        tills.addLast(Till(now, earned, bill))
        while (tills.size > 2 && tills[1].at <= now - AVERAGE_WINDOW_MS) tills.removeFirst()
        val from = tills.first()
        val hours = (now - from.at) / 3_600_000.0
        if (hours <= 0) return
        revenuePerHour = (earned - from.earned) / 100.0 / hours
        costsPerHour = (bill - from.bill) / hours
    }

    /** Saga compensation: the order failed after the money was taken. */
    private fun compensate(trail: OrderTrail) {
        if (trail.compensated) return
        val name = trail.order.compensate ?: return
        trail.compensated = true
        refundsIssued++
        enqueue(stream(name), trail.request, MessageKind.REFUND, trail.owner, trail, fromPod = trail.ownerPod)
    }

    // ===================================================================================
    // Pods, scaling, incidents
    // ===================================================================================

    private fun addPod(svc: Service, coldStart: Boolean = true, crewMember: CrewMember? = null): Pod {
        val pod = Pod(nextPodId++, svc)
        pod.crew = crewMember
        crewMember?.pod = pod
        pod.stateSince = now
        svc.podList += pod
        if (coldStart) {
            podEvent(svc, pod, PodChange.ADDED)
            bootPod(svc, pod)
        } else {
            pod.state = PodState.READY
            pod.idleSince = now
            podEvent(svc, pod, PodChange.ADDED)
        }
        return pod
    }

    private fun bootPod(svc: Service, pod: Pod) {
        pod.state = PodState.STARTING
        pod.stateSince = now
        val delay = if (pod.crew != null) topology.crew?.switchMs ?: svc.spec.coldStartMs else svc.spec.coldStartMs
        scheduler.schedule(delay) {
            if (pod.state == PodState.STARTING) {
                pod.state = PodState.READY
                pod.stateSince = now
                pod.idleSince = now
                podEvent(svc, pod, PodChange.READY)
                dispatch(svc)
            }
        }
    }

    private fun drainPod(svc: Service, pod: Pod) {
        pod.state = PodState.DRAINING
        pod.stateSince = now
        podEvent(svc, pod, PodChange.DRAINING)
        if (pod.activeJobs.isEmpty()) removePod(svc, pod)
    }

    private fun removePod(svc: Service, pod: Pod) {
        pod.state = PodState.GONE
        svc.podList.remove(pod)
        pod.crew?.let { if (it.pod === pod) it.pod = null } // back on the floor
        podEvent(svc, pod, PodChange.REMOVED)
    }

    // --- the floor crew ------------------------------------------------------------------------

    /** Load over the last second (processing + queued, over capacity). */
    private fun recentLoad(svc: Service): Double {
        val s = svc.loadSamples
        if (s.isEmpty()) return 0.0
        val n = minOf(4, s.size)
        var sum = 0.0
        for (i in s.size - n until s.size) sum += s[i]
        return sum / n
    }

    /** A queue is building up and staying: the station can't keep up on its own. */
    private fun congested(svc: Service) =
        svc.waiting.size >= 2 && (recentLoad(svc) > 1.0 || svc.waiting.size * 2 >= svc.capacity.coerceAtLeast(1)) ||
            // a stream backlog that more hands would help with (not one held back by the in-flight limit)
            consumes[svc]?.any { it.backlog.size >= 3 && it.inFlightMsgs.size < it.spec.maxInFlight } == true && svc.freePod() == null

    /**
     * Where the floor crew may serve: only the counter, face to face with the customers. The kitchen and the back end
     * scale (or are scaled with ↑/↓); a crew of a few is better spent keeping the dining room clean.
     */
    private fun canHelp(svc: Service) = svc === ingress && svc.spec.crewCanHelp && !svc.spec.crewOnly &&
        !svc.spec.external && !svc.spec.serverless && svc.incident != Incident.POWER_OUTAGE

    /** Messes waiting for somebody to clean them up. */
    private fun choresWaiting() = services.any { it.spec.crewOnly && it.waiting.isNotEmpty() }

    /** Every half second: send servers back from finished jobs, then to the chores, and only then to the counter. */
    private fun dispatchCrew() {
        val spec = topology.crew ?: return
        val chores = choresWaiting()
        for (m in crew) {
            val pod = m.pod ?: continue
            val svc = pod.service
            if (pod.state == PodState.DRAINING || pod.state == PodState.GONE) continue
            val stayed = now - m.since
            val done = when {
                pod.state == PodState.CRASHED -> svc.incident == Incident.POWER_OUTAGE // no point waiting in the dark
                svc.spec.crewOnly -> svc.waiting.isEmpty() && pod.activeJobs.isEmpty() && stayed > 800
                // a mess to clean calls them back from the counter (after the customer in hand)
                else -> !config.crewHelps || chores || (svc.waiting.isEmpty() && recentLoad(svc) < 0.7 && stayed > 3_000)
            }
            if (done) releaseCrew(m)
        }
        val idle = crew.filter { it.pod == null }.toMutableList()
        // 1. the chores: a server for every one waiting, as long as anybody is free
        for (svc in services.filter { it.spec.crewOnly && it.waiting.isNotEmpty() }.sortedByDescending { it.waiting.size }) {
            val busy = svc.podList.count { it.crew != null && it.activeJobs.isNotEmpty() }
            val want = minOf(spec.size, busy + svc.waiting.size)
            var have = svc.crewHere
            while (have < want) {
                val m = idle.removeFirstOrNull() ?: break
                assignCrew(m, svc)
                have++
            }
        }
        // 2. only with the dining room clean: a long line at the counter
        if (config.crewHelps && !chores) {
            for (svc in services.filter { canHelp(it) && congested(it) }.sortedByDescending { recentLoad(it) }) {
                if (svc.crewHere >= spec.maxHelpersPerService) continue
                val m = idle.removeFirstOrNull() ?: break
                assignCrew(m, svc)
                log(Severity.INFO, "Floor crew: server ${m.id} opens a till at ${svc.name}")
            }
        }
    }

    private fun assignCrew(m: CrewMember, svc: Service) {
        m.since = now
        addPod(svc, coldStart = true, crewMember = m)
    }

    private fun releaseCrew(m: CrewMember) {
        val pod = m.pod ?: return
        val svc = pod.service
        m.since = now
        when (pod.state) {
            PodState.STARTING, PodState.CRASHED -> removePod(svc, pod)
            PodState.READY -> drainPod(svc, pod)
            else -> Unit
        }
    }

    /** A cache instance going down loses its share of the stock: it was all in its memory. */
    private fun loseStock(svc: Service) {
        if (svc.stockedAt.isEmpty()) return
        // this instance and the ones still up each held a share
        val holders = 1 + svc.podList.count { it.state == PodState.READY || it.state == PodState.DRAINING }
        val gone = svc.stockedAt.size / holders
        if (gone == 0) return
        repeat(gone) { svc.stockedAt.removeLast() }
        svc.lost += gone
        listeners.forEach { it.onCacheLost(svc, gone) }
    }

    private fun crashPod(svc: Service, pod: Pod, reason: String) {
        if (pod.state == PodState.GONE || pod.state == PodState.CRASHED) return
        val wasDraining = pod.state == PodState.DRAINING
        pod.state = PodState.CRASHED
        pod.stateSince = now
        pod.lastCrash = reason
        pod.leaked = 0
        pod.frozenUntil = 0.0
        pod.oomAt = Double.MAX_VALUE
        podEvent(svc, pod, PodChange.CRASHED)
        loseStock(svc)
        for (job in pod.activeJobs.toList()) finishJob(job, Outcome.crashed())
        if (wasDraining) {
            removePod(svc, pod)
            return
        }
        // CrashLoopBackOff: each consecutive crash doubles the wait, capped at 8x.
        val backoff = if (svc.incident == Incident.CRASHLOOP) 2.0.pow(pod.restarts.coerceAtMost(3)) else 1.0
        val delay = svc.spec.restartDelayMs * backoff
        pod.restarts++
        pod.restartAt = now + delay
        scheduler.schedule(delay) { restartIfAllowed(svc, pod) }
    }

    private fun restartIfAllowed(svc: Service, pod: Pod) {
        if (pod.state != PodState.CRASHED || svc.incident == Incident.POWER_OUTAGE) return
        pod.restartAt = Double.NaN
        podEvent(svc, pod, PodChange.RESTARTING)
        bootPod(svc, pod)
    }

    /** Time-driven parts of incidents: memory leaks filling up, GC pauses. */
    private fun incidentTick() {
        for (svc in services) {
            when (svc.incident) {
                Incident.CRASHLOOP -> for (pod in svc.podList.toList()) {
                    if (pod.state != PodState.READY) continue
                    if (pod.oomAt == Double.MAX_VALUE) pod.oomAt = now + 2_000.0 + rng.nextDouble() * 4_000.0
                    if (now >= pod.oomAt) crashPod(svc, pod, "OOMKilled")
                }
                Incident.GC_PAUSE -> for (pod in svc.podList) {
                    if (pod.state == PodState.READY && !pod.frozen(now) && rng.nextDouble() < 0.07) {
                        pod.frozenUntil = now + 300.0 + rng.nextDouble() * 900.0
                    }
                }
                else -> Unit
            }
        }
    }

    private fun podEvent(svc: Service, pod: Pod, change: PodChange) {
        listeners.forEach { it.onPodChange(svc, pod, change) }
    }

    private fun sampleUtilization() {
        for (svc in services) {
            val cap = svc.capacity
            val processing = svc.podList.sumOf { if (it.state == PodState.READY) it.processing else 0 }
            val held = svc.podList.sumOf { if (it.state == PodState.READY) it.activeJobs.size + it.leaked else 0 }
            val slots = svc.readyPods * svc.spec.workersPerPod
            val cpu = if (slots == 0) 0.0 else processing.toDouble() / slots
            val threads = if (slots == 0) (if (svc.waiting.isEmpty()) 0.0 else 1.0) else held.toDouble() / slots
            // Like KEDA, a stream consumer also counts its consumer lag as load.
            val lag = consumes[svc]?.sumOf { it.lag } ?: 0
            val load = (processing + svc.waiting.size + lag).toDouble() / cap.coerceAtLeast(1)
            svc.cpuUtil += (cpu - svc.cpuUtil) * 0.3
            svc.threadUtil += (threads - svc.threadUtil) * 0.3
            svc.loadSamples.addLast(load)
            if (svc.loadSamples.size > 20) svc.loadSamples.removeFirst()
            // Old news fades: without fresh work to go by (say, it has been refusing everything), the estimate
            // drifts back to normal, or a station that was slow once would refuse calls forever.
            svc.workEstimateMs += (svc.spec.latency.medianMs - svc.workEstimateMs) * 0.05
        }
    }

    private fun autoscale() {
        if (!config.autoscalingEnabled) return
        for (svc in services) {
            val policy = svc.spec.autoscale ?: continue
            if (svc.spec.serverless || svc.spec.crewOnly) continue
            if (svc.spec.external || svc.incident == Incident.POWER_OUTAGE || svc.loadSamples.isEmpty()) continue
            // Scale for the station's own cooks: floor-crew helpers are only on loan.
            val own = svc.podList.filter { it.crew == null }
            val ownCapacity = own.sumOf { if (it.state == PodState.READY) svc.spec.workersPerPod - it.leaked else 0 }
            val load = svc.loadSamples.average() * (if (ownCapacity > 0) svc.capacity.toDouble() / ownCapacity else 1.0)
            val current = own.count { it.state != PodState.DRAINING && it.state != PodState.GONE }
            val ready = own.count { it.state == PodState.READY }.coerceAtLeast(1)
            val desired = ceil(ready * load / policy.targetUtilization).toInt().coerceIn(policy.minPods, policy.maxPods)
            // Up at once, down only when it's been quiet for a while (a scale-down stabilization window, like the
            // Kubernetes HPA's): a lull of a second or two would otherwise send a cook home just before the next rush.
            svc.calmLoad = if (svc.calmLoad.isNaN()) load else svc.calmLoad * 0.9 + load * 0.1
            val calmDesired = ceil(ready * svc.calmLoad / policy.targetUtilization).toInt().coerceIn(policy.minPods, policy.maxPods)
            if (desired > current) {
                val add = (desired - current).coerceAtMost(3)
                repeat(add) { addPod(svc) }
                svc.lastScaleAt = now
                log(Severity.INFO, "HPA: hired $add cook${if (add > 1) "s" else ""} at ${svc.name} ($current→${current + add})")
            } else if (maxOf(desired, calmDesired) < current && current > policy.minPods && now - svc.lastScaleAt > policy.scaleDownCooldownMs) {
                val victim = svc.podList.filter { it.state == PodState.READY && it.crew == null }.minByOrNull { it.activeJobs.size } ?: continue
                drainPod(svc, victim)
                svc.lastScaleAt = now
                log(Severity.INFO, "HPA: ${svc.name} cook clocked out ($current→${current - 1})")
            }
        }
    }

    internal fun breakerChanged(svc: Service, state: BreakerState) {
        listeners.forEach { it.onBreaker(svc, state) }
        when (state) {
            BreakerState.OPEN -> log(Severity.BAD, "Circuit open: ${svc.name} - failing fast")
            BreakerState.HALF_OPEN -> log(Severity.WARN, "Circuit half-open: probing ${svc.name}")
            BreakerState.CLOSED -> log(Severity.GOOD, "Circuit closed: ${svc.name} recovered")
        }
    }

    // --- operator / chaos controls ----------------------------------------------------------

    fun setIncident(svc: Service, incident: Incident?, durationMs: Double? = null) {
        val previous = svc.incident
        if (previous == incident && durationMs == null) return
        svc.incidentTimer?.cancel()
        svc.incidentTimer = null
        svc.incident = incident
        val name = svc.name
        // Recovering from the previous failure mode.
        when (previous) {
            Incident.POWER_OUTAGE -> svc.podList.filter { it.state == PodState.CRASHED }.forEach { restartIfAllowed(svc, it) }
            Incident.POOL_LEAK -> svc.podList.forEach { it.leaked = 0 } // hotfix + rolling restart
            Incident.CRASHLOOP -> svc.podList.forEach {
                it.restarts = 0
                it.oomAt = Double.MAX_VALUE
            }
            Incident.GC_PAUSE -> svc.podList.forEach { it.frozenUntil = 0.0 }
            else -> Unit
        }
        if (previous == Incident.POOL_LEAK || previous != null && incident == null) dispatch(svc)
        when (incident) {
            null -> if (previous != null) log(Severity.GOOD, "$name: ${previous.label} fixed. Back to normal")
            else -> {
                log(Severity.BAD, "$name: ${incident.label}! ${incident.joke}")
                if (incident == Incident.POWER_OUTAGE) {
                    svc.podList.toList().forEach { crashPod(svc, it, "Power lost") }
                    while (svc.waiting.isNotEmpty()) reject(svc, svc.waiting.removeFirst(), Outcome.refused())
                }
            }
        }
        if (incident != null && durationMs != null) {
            svc.incidentTimer = scheduler.schedule(durationMs) { setIncident(svc, null) }
        }
        listeners.forEach { it.onIncident(svc, incident) }
    }

    /** Blast radius: everything. */
    fun setIncidentEverywhere(incident: Incident?) {
        if (incident != null) log(Severity.BAD, "Platform-wide ${incident.label}: every station is affected")
        services.forEach { setIncident(it, incident) }
    }

    fun killPod(svc: Service, by: String = "operator"): Boolean {
        val victim = svc.podList.filter { it.state == PodState.READY }.maxByOrNull { it.activeJobs.size } ?: return false
        log(Severity.BAD, "Killed: a cook at ${svc.name} was sent home mid-order (${victim.activeJobs.size} orders lost)")
        crashPod(svc, victim, "Killed by $by")
        return true
    }

    fun scaleUp(svc: Service): Boolean {
        if (svc.spec.external || svc.activePods >= 12 || svc.incident == Incident.POWER_OUTAGE) return false
        if (svc.spec.crewOnly) {
            log(Severity.INFO, "${svc.name} has no staff of its own: the floor crew covers it")
            return false
        }
        // serverless: manual scale-up is "provisioned concurrency", still capped by the concurrency limit
        if (svc.spec.serverless && svc.activePods >= (svc.spec.autoscale?.maxPods ?: 1)) return false
        addPod(svc)
        svc.lastScaleAt = now
        log(Severity.INFO, "Manual: hired a cook at ${svc.name}")
        return true
    }

    fun scaleDown(svc: Service): Boolean {
        if (svc.spec.external || svc.spec.crewOnly) return false
        // Only the station's own cooks can be sent home (floor-crew helpers leave by themselves), and never the last one.
        val own = svc.podList.filter { it.state != PodState.DRAINING && it.state != PodState.GONE && it.crew == null }
        if (own.size <= (if (svc.spec.serverless) 0 else 1)) return false
        val victim = own.minByOrNull { it.activeJobs.size } ?: return false
        if (victim.state == PodState.READY) drainPod(svc, victim) else removePod(svc, victim)
        svc.lastScaleAt = now
        log(Severity.INFO, "Manual: sent a cook home from ${svc.name}")
        return true
    }

    fun resetBreakers() = services.forEach { it.breaker.reset() }

    /**
     * Every 5–12 s the monkey goes for one healthy station, often two or three at once: a random failure mode for
     * 8–20 s each, or a pod or two killed. Now and then it also sends a cashier home or flags down a tour bus.
     */
    private fun chaosMonkey() {
        if (!config.chaosMonkey || now < nextChaosAt) return
        nextChaosAt = now + 5_000.0 + rng.nextDouble() * 7_000.0
        val healthy = services.filter { it !== ingress && it.incident == null }.toMutableList()
        val roll = rng.nextDouble()
        val count = (if (roll < 0.55) 1 else if (roll < 0.85) 2 else 3).coerceAtMost(healthy.size)
        val victims = List(count) { healthy.removeAt(rng.nextInt(healthy.size)) }
        if (victims.isNotEmpty()) {
            log(Severity.WARN, if (count == 1) "Chaos monkey strikes ${victims[0].name}!" else "Chaos monkey rampage: ${victims.joinToString { it.name }}!")
        }
        val modes = Incident.entries
        for (victim in victims) {
            // any failure mode, or a kill (twice as likely as any one mode; a station with nobody to kill gets a failure)
            val pick = rng.nextInt(modes.size + 2)
            val killed = pick >= modes.size && (1..1 + rng.nextInt(2)).count { killPod(victim, "the chaos monkey") } > 0
            if (!killed) setIncident(victim, modes[pick % modes.size], 8_000.0 + rng.nextDouble() * 12_000.0)
        }
        if (rng.nextDouble() < 0.15 && killPod(ingress, "the chaos monkey")) log(Severity.WARN, "Chaos monkey sent a cashier home!")
        if (rng.nextDouble() < 0.12 && !spikeActive) {
            log(Severity.WARN, "Chaos monkey flagged down a tour bus!")
            touristBus(3.0 + rng.nextInt(3), 6_000.0 + rng.nextDouble() * 6_000.0)
        }
    }

    fun armChaosMonkey() {
        nextChaosAt = now + 3_000.0
    }

    fun log(severity: Severity, message: String) {
        val e = LogEntry(now, severity, message)
        log.addLast(e)
        if (log.size > 200) log.removeFirst()
        listeners.forEach { it.onLog(e) }
    }
}
