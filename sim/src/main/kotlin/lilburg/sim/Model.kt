package lilburg.sim

import java.util.Random
import kotlin.math.exp
import kotlin.math.ln

/** Log-normal latency described the way SREs talk about it: a median and a p99. */
data class Latency(val medianMs: Double, val p99Ms: Double) {
    init {
        require(medianMs > 0 && p99Ms >= medianMs) { "need 0 < median <= p99" }
    }

    private val sigma = ln(p99Ms / medianMs) / 2.326

    fun sample(rng: Random): Double = medianMs * exp(sigma * rng.nextGaussian())
}

/** Which piece of kitchen equipment a service is drawn as. Purely cosmetic. */
enum class StationKind {
    COUNTER, CARD_READER, TICKET_RAIL, REGISTER, HEAT_LAMP, GRILL, FRYER, SODA, FRIDGE, BANK, ASSEMBLY, BAGGING, COFFEE,

    /** Not in the kitchen: the chore board of the floor crew, in the dining room. */
    HOUSEKEEPING,

    /** Not in the kitchen: the lavatories off the lobby. */
    RESTROOM,
}

data class AutoscalePolicy(
    val minPods: Int,
    val maxPods: Int,
    /** Target busy fraction (processing + queued work over capacity). */
    val targetUtilization: Double = 0.6,
    val scaleDownCooldownMs: Double = 15_000.0,
)

data class ServiceSpec(
    val name: String,
    val kind: StationKind,
    val pods: Int,
    /** Concurrent requests one pod can hold (thread pool / connection pool size). */
    val workersPerPod: Int,
    /** Requests waiting for a free worker before new ones are rejected with 503. */
    val queueCapacity: Int,
    val latency: Latency,
    val errorRate: Double = 0.0,
    val coldStartMs: Double = 4_000.0,
    val restartDelayMs: Double = 2_000.0,
    val autoscale: AutoscalePolicy? = null,
    /** Third-party dependency: cannot be scaled from our side. */
    val external: Boolean = false,
    /** The contract of the messages this service accepts and returns. */
    val api: Api? = null,
    /** What the station is in the burger joint, when the name alone doesn't say ("CARD READER"). */
    val nickname: String? = null,
    /**
     * Serverless: no pods at rest. A call that finds no free instance starts one (cold start), up to
     * the autoscale maximum, and an instance idle for [idleTimeoutMs] is removed again.
     */
    val serverless: Boolean = false,
    val idleTimeoutMs: Double = 5_000.0,
    /** What the service is for, in a sentence or two (shown when you hover it). */
    val purpose: String? = null,
    /**
     * No staff of its own: a work queue that only the floor crew (see [CrewSpec]) works on,
     * whenever somebody is free. Background chores, in other words.
     */
    val crewOnly: Boolean = false,
    /** Whether floor-crew servers may jump in here when it is congested. */
    val crewCanHelp: Boolean = true,
    /** What one pod costs, in multiples of [Pricing.podPerHour] (a big managed database: several). */
    val costFactor: Double = 1.0,
    /** A cache: it answers lookups from its stock, which only callers' misses fill (see [CacheAside]). */
    val cache: CacheSpec? = null,
    /**
     * Makes its downstream calls before its own work, like a cook who fetches the ingredients and then cooks them.
     * Otherwise a station does its work first and then calls on (takes the order, then sends it on).
     */
    val fetchesFirst: Boolean = false,
)

/**
 * The joint's economy. What running it costs, in dollars: pods are billed while they exist, starting or not, busy or
 * idle; serverless instances only while they boot or work; the floor crew by the hour, always; a third-party API per
 * call, retries included. And what customers pay, in cents: a served customer pays for the order, and an angry one
 * gets a voucher, which comes off the revenue (like a service credit for breaking an SLA). The prices are set so a
 * healthy joint makes a modest profit, and one that angers a fair share of its customers makes a loss.
 */
data class Pricing(
    val podPerHour: Double = 5.40,
    val crewPerHour: Double = 4.50,
    val serverlessPerHour: Double = 21.60,
    val perExternalCall: Double = 0.01,
    /** Cents for an order served in under [fastMs]. */
    val fastOrder: Int = 6,
    val fastMs: Double = 600.0,
    /** Cents for a slower order. */
    val slowOrder: Int = 4,
    /** Cents for an order served without one of its optional parts (the soda). */
    val degradedOrder: Int = 2,
    /** Cents for a partial order (`206`): a dish is missing, and refunded. */
    val partialOrder: Int = 1,
    /** Cents of voucher for every angry customer: whoever leaves with an error, bounced at the door included. */
    val voucher: Int = 4,
) {
    /** What a served customer pays, in cents. */
    fun pays(code: Int, degraded: Boolean, latencyMs: Double): Int = when {
        code == 206 -> partialOrder
        degraded -> degradedOrder
        latencyMs < fastMs -> fastOrder
        else -> slowOrder
    }
}

/**
 * Where idempotent stream consumers keep the ids of the messages they have processed. With
 * [SimConfig.idempotentConsumers] every delivery checks and records its message id there: one more call, on a
 * shared store, that can fail (and then the delivery fails too).
 */
data class DedupeStore(val service: String, val timeoutMs: Double, val retries: Int = 1)

/**
 * The floor crew: generalist servers who aren't tied to any station. They change roles to wherever
 * they are needed most: helping a congested station first, then background chores (crew-only
 * services), otherwise they wait on the floor. Think of a shared pool of spare capacity.
 */
data class CrewSpec(
    val size: Int,
    /** Walking over, washing hands, swapping aprons: the cold start of a role change. */
    val switchMs: Double = 1_500.0,
    /** Helpers are not specialists: their work takes this much longer. */
    val helperSlowdown: Double = 1.3,
    val maxHelpersPerService: Int = 2,
)

/** One node of an endpoint's call graph. */
sealed interface Step

/**
 * A synchronous RPC to [service]. The callee does its own work, then runs [then]
 * in order while still holding its worker (thread-per-request, like most enterprise stacks).
 */
data class Call(
    val service: String,
    val timeoutMs: Double,
    val retries: Int = 0,
    /** If true a failure here degrades the response instead of failing it. */
    val optional: Boolean = false,
    val then: List<Step> = emptyList(),
    /** An idempotent consumer checking and recording a message id in the [DedupeStore]. */
    val dedupe: Boolean = false,
    /** A cook whose work also stocks a cache: a grill cooking a batch, the rest of it for the heat lamp. */
    val refill: Refill? = null,
    /**
     * Bulkhead (with [SimConfig.bulkheadsEnabled]): at most this many of a calling pod's threads may wait on this
     * call at once; one more fails fast instead of tying up a thread. 0: no bulkhead.
     */
    val bulkhead: Int = 0,
) : Step

/** Besides answering, a call ([Call.refill]) puts [count] more of the same in [cache]. */
data class Refill(val cache: String, val count: Int)

data class Parallel(val branches: List<Step>) : Step

/**
 * Look in a cache first; on a miss (or cache failure) run [onMiss]. What the cache holds is real stock (see
 * [CacheSpec]): only [onMiss] fills it, [Refill.count] at a time, so the hit ratio is whatever the traffic makes it.
 */
data class CacheAside(val cache: String, val timeoutMs: Double, val onMiss: Step) : Step

/** A service that keeps things ([Service.stock]): at most [capacity] of them, each thrown out after [ttlMs]. */
data class CacheSpec(val capacity: Int, val ttlMs: Double)

/**
 * Fire-and-forget event to [service] (think Kafka topic + consumer). The caller carries on at once
 * and never hears back. Sent for a [fraction] of requests, [delayMs] after the step runs. If the
 * consumer is down or its queue is full, the event is lost.
 */
data class Publish(
    val service: String,
    val fraction: Double = 1.0,
    val delayMs: Double = 0.0,
    /** Sent only once the customer has been served (counting [delayMs] from then), not when the step runs. */
    val whenServed: Boolean = false,
) : Step

/**
 * A durable stream in front of one consuming service: a NATS JetStream stream with a pull consumer
 * (or a Kafka topic with a consumer group). Messages wait here until the consumer has a free worker.
 * A message is acknowledged only when its work succeeded; when the work fails, or the ack doesn't come
 * within [ackWaitMs], it is delivered again: at-least-once, so duplicates are possible. After
 * [maxDeliver] failed deliveries it goes to the dead-letter queue.
 */
data class StreamSpec(
    val name: String,
    val consumer: String,
    /** Messages being worked on at once across all the consumer's pods (partitions / max_ack_pending). */
    val maxInFlight: Int = 4,
    /** No ack within this long and the broker assumes the consumer died: it delivers the message again. */
    val ackWaitMs: Double = 2_500.0,
    val maxDeliver: Int = 3,
    /** Stream limit: publishing to a full stream fails, so backpressure reaches the publisher. */
    val maxBacklog: Int = 40,
    /** Pause before a failed (nacked) message is delivered again. */
    val redeliverDelayMs: Double = 400.0,
    /** What the consumer does with a message, while it holds its worker (on top of its own work). */
    val then: List<Step> = emptyList(),
    /** The message contract on the stream (null: the consumer's own API). */
    val api: Api? = null,
)

/** One dish of an [AsyncOrder]: a message on [stream]. An optional one may fail without failing the order. */
data class Leg(val stream: String, val optional: Boolean = false)

/**
 * The kitchen goes asynchronous. Publish one message per leg and carry on at once: the customer gets
 * `202 Accepted` and an order number. When every leg has been processed, the whole order goes on the
 * [join] stream (packing); when that is processed the customer is served. A required leg or the join
 * ending in the dead-letter queue fails the order, and so does the customer running out of patience;
 * either way a refund goes on the [compensate] stream (the compensating action of a saga).
 */
data class AsyncOrder(val legs: List<Leg>, val join: String, val compensate: String? = null) : Step

data class Endpoint(
    val name: String,
    val weight: Double,
    val root: Call,
    /** How long the customer waits in total for an asynchronous order (after getting 202). */
    val patienceMs: Double = root.timeoutMs,
) {
    /** The asynchronous part of the order, if any. */
    val asyncOrder: AsyncOrder? = run {
        fun find(s: Step): AsyncOrder? = when (s) {
            is AsyncOrder -> s
            is Call -> s.then.firstNotNullOfOrNull(::find)
            is Parallel -> s.branches.firstNotNullOfOrNull(::find)
            is CacheAside -> find(s.onMiss)
            is Publish -> null
        }
        find(root)
    }
}

data class Topology(
    val name: String,
    val services: List<ServiceSpec>,
    val endpoints: List<Endpoint>,
    /** The ingress service every request enters through. */
    val ingress: String,
    val sloTarget: Double = 0.99,
    val crew: CrewSpec? = null,
    val streams: List<StreamSpec> = emptyList(),
    val pricing: Pricing = Pricing(),
    val dedupeStore: DedupeStore? = null,
) {
    init {
        val names = services.map { it.name }.toSet()
        val streamNames = streams.map { it.name }.toSet()
        require(ingress in names) { "unknown ingress $ingress" }
        dedupeStore?.let { require(it.service in names) { "unknown dedupe store ${it.service}" } }
        fun check(s: Step, inStream: Boolean = false) {
            when (s) {
                is Call -> {
                    require(s.service in names) { "unknown service ${s.service}" }
                    s.then.forEach { check(it, inStream) }
                }
                is Parallel -> s.branches.forEach { check(it, inStream) }
                is CacheAside -> {
                    require(s.cache in names) { "unknown cache ${s.cache}" }
                    check(s.onMiss, inStream)
                }
                is Publish -> require(s.service in names) { "unknown service ${s.service}" }
                is AsyncOrder -> {
                    require(!inStream) { "an async order can't be started from a stream consumer" }
                    require(s.legs.isNotEmpty()) { "an async order needs at least one leg" }
                    (s.legs.map { it.stream } + listOfNotNull(s.join, s.compensate)).forEach {
                        require(it in streamNames) { "unknown stream $it" }
                    }
                }
            }
        }
        streams.forEach { st ->
            require(st.consumer in names) { "unknown consumer ${st.consumer} for stream ${st.name}" }
            require(st.maxInFlight >= 1 && st.maxDeliver >= 1) { "stream ${st.name}: needs maxInFlight and maxDeliver >= 1" }
            st.then.forEach { check(it, inStream = true) }
        }
        require(streamNames.size == streams.size) { "duplicate stream names" }
        endpoints.forEach {
            require(it.root.service == ingress) { "endpoint ${it.name} must enter via $ingress" }
            check(it.root)
        }
    }

    fun stream(name: String): StreamSpec = streams.first { it.name == name }
}

/** How two services work together. */
enum class LinkKind(val label: String) {
    CALL("Calls"),
    OPTIONAL("Calls (optional)"),
    CACHE("Reads cache"),
    ON_MISS("On a cache miss calls"),
    EVENT("Publishes to"),
    STREAM("Publishes to stream"),
}

/** One caller -> callee edge of the call graph, with the strictest settings any endpoint uses. [stream] names the stream of a STREAM link. */
data class Link(
    val from: String,
    val to: String,
    val kind: LinkKind,
    val timeoutMs: Double,
    val retries: Int,
    val stream: String? = null,
    /** The caller's bulkhead for this call: threads per pod ([Call.bulkhead]); 0 for none. */
    val bulkhead: Int = 0,
)

/** Every distinct caller -> callee edge, in call-graph order. The customer is the caller of the ingress. */
val Topology.links: List<Link>
    get() {
        val out = LinkedHashMap<Triple<String, String, LinkKind>, Link>()
        fun add(l: Link) {
            out.putIfAbsent(Triple(l.from, l.to, l.kind), l)
        }
        fun walk(from: String, s: Step, onMiss: Boolean = false) {
            when (s) {
                is Call -> {
                    val kind = when {
                        onMiss -> LinkKind.ON_MISS
                        s.optional -> LinkKind.OPTIONAL
                        else -> LinkKind.CALL
                    }
                    add(Link(from, s.service, kind, s.timeoutMs, s.retries, bulkhead = s.bulkhead))
                    s.then.forEach { walk(s.service, it) }
                }
                is Parallel -> s.branches.forEach { walk(from, it, onMiss) }
                is CacheAside -> {
                    add(Link(from, s.cache, LinkKind.CACHE, s.timeoutMs, 0))
                    walk(from, s.onMiss, onMiss = true)
                }
                is Publish -> add(Link(from, s.service, LinkKind.EVENT, Double.POSITIVE_INFINITY, 0))
                is AsyncOrder -> {
                    fun toStream(publisher: String, name: String) {
                        val st = stream(name)
                        add(Link(publisher, st.consumer, LinkKind.STREAM, Double.POSITIVE_INFINITY, 0, name))
                        st.then.forEach { walk(st.consumer, it) }
                    }
                    for (leg in s.legs) {
                        toStream(from, leg.stream)
                        // each dish, when done, goes to the pass: the leg's consumer feeds the join
                        val joinConsumer = stream(s.join).consumer
                        add(Link(stream(leg.stream).consumer, joinConsumer, LinkKind.STREAM, Double.POSITIVE_INFINITY, 0, s.join))
                    }
                    stream(s.join).then.forEach { walk(stream(s.join).consumer, it) }
                    s.compensate?.let { toStream(from, it) }
                }
            }
        }
        endpoints.forEach { walk(CUSTOMER, it.root) }
        return out.values.toList()
    }

/** The caller name used for the customer (the outside world) in [links]. */
const val CUSTOMER = "customer"

// ---------------------------------------------------------------------------------------------
// Tiny DSL so topologies read like the architecture diagram they came from.
// ---------------------------------------------------------------------------------------------

class StepsBuilder {
    internal val steps = mutableListOf<Step>()

    fun call(
        service: String,
        timeoutMs: Double,
        retries: Int = 0,
        optional: Boolean = false,
        bulkhead: Int = 0,
        then: StepsBuilder.() -> Unit = {},
    ) {
        steps += Call(service, timeoutMs, retries, optional, StepsBuilder().apply(then).steps.toList(), bulkhead = bulkhead)
    }

    fun parallel(block: StepsBuilder.() -> Unit) {
        steps += Parallel(StepsBuilder().apply(block).steps.toList())
    }

    fun publish(service: String, fraction: Double = 1.0, delayMs: Double = 0.0, whenServed: Boolean = false) {
        steps += Publish(service, fraction, delayMs, whenServed)
    }

    /** Hand the cooking to the kitchen streams and answer 202 at once (see [AsyncOrder]). */
    fun asyncOrder(join: String, compensate: String? = null, block: AsyncOrderBuilder.() -> Unit) {
        steps += AsyncOrder(AsyncOrderBuilder().apply(block).legs.toList(), join, compensate)
    }

    /** On a miss, [onMiss] cooks: one for this caller and [refill] more for the cache. */
    fun cacheAside(cache: String, timeoutMs: Double, refill: Int, onMiss: StepsBuilder.() -> Unit) {
        val miss = StepsBuilder().apply(onMiss).steps
        require(miss.size == 1) { "cacheAside miss path must be exactly one step (use parallel/call)" }
        val step = miss.single()
        val cook = if (step is Call) step.copy(refill = Refill(cache, refill)) else step
        steps += CacheAside(cache, timeoutMs, cook)
    }
}

class AsyncOrderBuilder {
    internal val legs = mutableListOf<Leg>()

    fun leg(stream: String, optional: Boolean = false) {
        legs += Leg(stream, optional)
    }
}

class TopologyBuilder(private val name: String) {
    private val services = mutableListOf<ServiceSpec>()
    private val endpoints = mutableListOf<Endpoint>()
    private val streams = mutableListOf<StreamSpec>()
    var ingress: String = ""
    var sloTarget: Double = 0.99
    var crew: CrewSpec? = null
    var pricing: Pricing = Pricing()
    var dedupeStore: DedupeStore? = null

    fun service(spec: ServiceSpec) {
        services += spec
    }

    /**
     * [clientTimeoutMs]: how long the customer waits for an answer at the counter. For an endpoint with
     * an [AsyncOrder] that answer is the 202; [patienceMs] is then how long they wait for the food in total.
     */
    fun endpoint(name: String, weight: Double, clientTimeoutMs: Double, patienceMs: Double = clientTimeoutMs, block: StepsBuilder.() -> Unit) {
        endpoints += Endpoint(name, weight, Call(ingress, clientTimeoutMs, 0, false, StepsBuilder().apply(block).steps.toList()), patienceMs)
    }

    fun stream(
        name: String,
        consumer: String,
        maxInFlight: Int = 4,
        ackWaitMs: Double = 2_500.0,
        maxDeliver: Int = 3,
        maxBacklog: Int = 40,
        api: Api? = null,
        then: StepsBuilder.() -> Unit = {},
    ) {
        streams += StreamSpec(name, consumer, maxInFlight, ackWaitMs, maxDeliver, maxBacklog, then = StepsBuilder().apply(then).steps.toList(), api = api)
    }

    fun build() = Topology(name, services.toList(), endpoints.toList(), ingress, sloTarget, crew, streams.toList(), pricing, dedupeStore)
}

fun topology(name: String, block: TopologyBuilder.() -> Unit): Topology = TopologyBuilder(name).apply(block).build()
