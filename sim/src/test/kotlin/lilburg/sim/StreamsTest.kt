package lilburg.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamsTest {
    /**
     * A counter that takes the order and answers 202, a cook and a soda fountain fed by streams,
     * a bagger that packs once both are done, and a till that pays refunds.
     */
    private fun kitchen(
        cookMs: Double = 300.0,
        cookErrors: Double = 0.0,
        sodaErrors: Double = 0.0,
        cookPods: Int = 1,
        cookInFlight: Int = 4,
        ackWaitMs: Double = 2_000.0,
        maxBacklog: Int = 100,
        patienceMs: Double = 20_000.0,
        sodaMs: Double = 50.0,
        dedupe: Boolean = false,
    ) = topology("streams") {
        ingress = "gw"
        if (dedupe) {
            service(ServiceSpec("db", StationKind.FRIDGE, 1, 10, 50, Latency(5.0, 5.0)))
            dedupeStore = DedupeStore("db", timeoutMs = 500.0)
        }
        service(ServiceSpec("gw", StationKind.COUNTER, 1, 100, 100, Latency(1.0, 1.0)))
        service(ServiceSpec("order", StationKind.TICKET_RAIL, 1, 50, 50, Latency(10.0, 10.0)))
        service(ServiceSpec("cook", StationKind.GRILL, cookPods, 2, 20, Latency(cookMs, cookMs), errorRate = cookErrors))
        service(ServiceSpec("soda", StationKind.SODA, 1, 4, 20, Latency(sodaMs, sodaMs), errorRate = sodaErrors))
        service(ServiceSpec("bag", StationKind.BAGGING, 1, 4, 20, Latency(20.0, 20.0)))
        service(ServiceSpec("till", StationKind.REGISTER, 1, 4, 20, Latency(20.0, 20.0)))
        service(ServiceSpec("chores", StationKind.HOUSEKEEPING, 1, 4, 20, Latency(20.0, 20.0)))
        stream("cook.q", consumer = "cook", maxInFlight = cookInFlight, ackWaitMs = ackWaitMs, maxDeliver = 3, maxBacklog = maxBacklog)
        stream("soda.q", consumer = "soda", maxInFlight = 4, maxDeliver = 3)
        stream("pass", consumer = "bag")
        stream("refunds", consumer = "till")
        endpoint("POST /", 1.0, clientTimeoutMs = 2_000.0, patienceMs = patienceMs) {
            call("order", timeoutMs = 1_000.0) {
                asyncOrder(join = "pass", compensate = "refunds") {
                    leg("cook.q")
                    leg("soda.q", optional = true)
                }
            }
            publish("chores", whenServed = true)
        }
    }

    private class Recorder : SimListener {
        val finished = ArrayList<Request>()
        val accepted = ArrayList<Request>()
        val choresAt = ArrayList<Pair<Request, Double>>()
        var now: () -> Double = { 0.0 }
        override fun onRequestFinished(request: Request) {
            finished += request
        }

        override fun onAccepted(request: Request) {
            accepted += request
        }

        override fun onCall(from: Service?, job: Job) {
            if (job.service.name == "chores") choresAt += job.request to now()
        }
    }

    private fun run(
        t: Topology,
        rps: Double,
        seconds: Int,
        config: SimConfig = SimConfig(),
        seed: Long = 3,
        setup: (Simulation) -> Unit = {},
    ): Pair<Simulation, Recorder> {
        config.baseRps = rps
        config.autoscalingEnabled = false
        config.circuitBreakersEnabled = false
        val sim = Simulation(t, config, seed)
        val rec = Recorder()
        rec.now = { sim.now }
        sim.addListener(rec)
        setup(sim)
        repeat(seconds) { sim.advance(1_000.0) }
        return sim to rec
    }

    @Test
    fun `an async order answers 202 at once and is served when every dish is packed`() {
        val (sim, rec) = run(kitchen(cookMs = 600.0), rps = 2.0, seconds = 10)
        sim.config.baseRps = 0.0
        repeat(5) { sim.advance(1_000.0) }
        assertTrue(rec.accepted.size > 10)
        for (r in rec.accepted) {
            assertTrue(r.acceptedAt - r.arrivedAt < 100.0, "202 came quickly: ${r.acceptedAt - r.arrivedAt}")
            assertEquals(200, r.outcome?.code)
            assertTrue(r.latencyMs >= 600.0 + 20.0, "served only after cooking and packing: ${r.latencyMs}")
            assertTrue(r.trail!!.messages.all { it.state == MessageState.ACKED })
        }
        assertEquals(sim.stream("cook.q").published, sim.stream("cook.q").acked)
        assertEquals(sim.stream("pass").published, rec.accepted.size.toLong())
    }

    @Test
    fun `every message knows the instance that published it`() {
        val (sim, _) = run(kitchen(cookPods = 2, cookErrors = 0.5), rps = 3.0, seconds = 10)
        val msgs = ArrayList<StreamMessage>()
        sim.addListener(object : SimListener {
            override fun onStreamPublished(message: StreamMessage) {
                msgs += message
                val pod = message.publisherPod
                assertTrue(pod != null && pod.service === message.publisher, "${message.kind} on ${message.stream.name}: $pod")
                when (message.kind) {
                    // the order-service instance whose job took the order
                    MessageKind.LEG -> assertTrue(message.request.trail!!.messages.first().publisherPod === pod)
                    // the cook (or soda) whose delivery settled the last dish, or the order-service once it is overdue
                    MessageKind.JOIN -> {
                        val trail = message.request.trail!!
                        assertTrue(pod === trail.ownerPod || trail.messages.any { leg -> leg.kind == MessageKind.LEG && leg.deliveryJobs.any { it.pod === pod } })
                    }
                    MessageKind.REFUND -> assertTrue(message.request.trail!!.ownerPod === pod)
                }
            }
        })
        repeat(10) { sim.advance(1_000.0) }
        assertTrue(msgs.count { it.kind == MessageKind.JOIN } > 5 && msgs.any { it.kind == MessageKind.REFUND }, "kinds: ${msgs.groupingBy { it.kind }.eachCount()}")
    }

    @Test
    fun `a consumer outage keeps the backlog, and it is worked off afterwards`() {
        val t = kitchen()
        val sim = Simulation(t, SimConfig(baseRps = 3.0, autoscalingEnabled = false, circuitBreakersEnabled = false), seed = 4)
        sim.advance(2_000.0)
        sim.setIncident(sim.service("cook"), Incident.POWER_OUTAGE, 4_000.0)
        sim.advance(3_000.0)
        val cook = sim.stream("cook.q")
        assertTrue(cook.lag >= 5, "orders wait on the stream while the cook is out: lag ${cook.lag}")
        sim.advance(4_000.0)
        sim.config.baseRps = 0.0
        sim.advance(6_000.0)
        assertEquals(0, cook.lag)
        assertEquals(cook.published, cook.acked, "nothing lost")
        assertEquals(0L, sim.failed)
    }

    @Test
    fun `a slow consumer misses the ack deadline and the redelivery cooks a duplicate`() {
        val t = kitchen(cookMs = 900.0, ackWaitMs = 500.0, cookPods = 3)
        val (sim, _) = run(t, rps = 1.0, seconds = 15)
        val cook = sim.stream("cook.q")
        assertTrue(cook.ackTimeouts > 3, "ack timeouts: ${cook.ackTimeouts}")
        assertTrue(cook.duplicates > 3, "duplicate burgers: ${cook.duplicates}")
        assertEquals(0L, cook.deduped)

        val (sim2, _) = run(t, rps = 1.0, seconds = 15, SimConfig(idempotentConsumers = true))
        val cook2 = sim2.stream("cook.q")
        assertTrue(cook2.duplicates > 3)
        assertEquals(cook2.duplicates, cook2.deduped, "an idempotent consumer recognises every duplicate")
    }

    @Test
    fun `a poison dish is dead-lettered, the order fails and the customer is refunded`() {
        val (sim, rec) = run(kitchen(cookErrors = 1.0), rps = 1.0, seconds = 12, SimConfig(partialOrders = false))
        val cook = sim.stream("cook.q")
        assertTrue(cook.deadLettered > 3)
        assertTrue(cook.deadLetters.all { it.deliveries == 3 }, "tried maxDeliver times first")
        val failed = rec.finished.filter { it.outcome?.ok == false }
        assertTrue(failed.isNotEmpty() && failed.all { it.outcome?.code == 500 })
        assertEquals(0L, sim.succeeded)
        assertTrue(sim.refundsIssued >= failed.size - 1)
        assertTrue(sim.stream("refunds").acked >= failed.size - 2, "refunds paid: ${sim.stream("refunds").acked}")
        assertEquals(0L, sim.stream("pass").published, "nothing to pack")
    }

    @Test
    fun `with partial orders a poison dish leaves the customer with the rest of the order and a refund`() {
        val (sim, rec) = run(kitchen(cookErrors = 1.0), rps = 1.0, seconds = 12)
        val served = rec.finished.filter { it.outcome?.ok == true }
        assertTrue(served.size > 3, "served: ${served.size}")
        assertTrue(served.all { it.outcome?.code == 206 }, "just the soda: ${served.map { it.outcome }}")
        assertTrue(served.all { r -> r.trail!!.missing.map { it.stream } == listOf("cook.q") })
        assertEquals(sim.partialOrdersServed, served.size.toLong())
        assertTrue(sim.refundsIssued >= served.size, "refunded for the burger: ${sim.refundsIssued}")
    }

    @Test
    fun `with partial orders an overdue order ships what is ready and drops the rest`() {
        // the cook takes 4 s, the soda 50 ms; the customer waits 5 s, so at 3.75 s the soda goes out alone
        val (sim, rec) = run(kitchen(cookMs = 4_000.0, cookInFlight = 1, patienceMs = 5_000.0), rps = 1.0, seconds = 20)
        val partial = rec.finished.filter { it.outcome?.code == 206 }
        assertTrue(partial.size > 3, "partial: ${partial.size}, all: ${rec.finished.groupingBy { it.outcome?.code }.eachCount()}")
        for (r in partial) {
            assertTrue(r.latencyMs < 5_000.0, "served before giving up: ${r.latencyMs}")
            val burger = r.trail!!.messages.first { it.stream.name == "cook.q" }
            assertTrue(burger.cancelled && burger.stale, "the burger was cancelled")
        }
        assertTrue(rec.finished.none { it.outcome?.code == 504 }, "nobody walked out empty-handed")
    }

    @Test
    fun `an optional dish that is dead-lettered only degrades the order`() {
        val (sim, rec) = run(kitchen(sodaErrors = 1.0), rps = 1.0, seconds = 10)
        assertTrue(sim.stream("soda.q").deadLettered > 3)
        val served = rec.finished.filter { it.outcome?.ok == true }
        assertTrue(served.size > 3)
        assertTrue(served.all { it.outcome?.code == 203 }, "served without the soda")
        assertEquals(0L, sim.refundsIssued)
    }

    @Test
    fun `a customer who runs out of patience walks out and gets a refund`() {
        val (sim, rec) = run(kitchen(cookMs = 3_000.0, cookInFlight = 1, patienceMs = 5_000.0), rps = 1.0, seconds = 20, SimConfig(partialOrders = false))
        val gaveUp = rec.finished.filter { it.outcome?.code == 504 }
        assertTrue(gaveUp.size > 3, "customers walked out: ${gaveUp.size}")
        assertTrue(gaveUp.all { it.accepted && it.outcome?.reason == "Gave up waiting" })
        assertTrue(sim.refundsIssued >= gaveUp.size)
    }

    @Test
    fun `deadline propagation drops dishes for customers who already left`() {
        val t = kitchen(cookMs = 3_000.0, cookInFlight = 1, patienceMs = 5_000.0)
        val (sim, _) = run(t, rps = 1.0, seconds = 20, SimConfig(deadlinePropagation = true))
        assertTrue(sim.stream("cook.q").droppedStale > 3, "stale dishes skipped: ${sim.stream("cook.q").droppedStale}")
    }

    @Test
    fun `a full stream refuses the order with 503 and refunds it`() {
        val (sim, rec) = run(kitchen(cookMs = 3_000.0, cookInFlight = 1, maxBacklog = 3), rps = 3.0, seconds = 8)
        assertTrue(sim.stream("cook.q").rejected > 3)
        assertTrue(rec.finished.any { it.outcome?.code == 503 && it.outcome?.reason == "Stream full" })
        assertTrue(sim.refundsIssued > 3)
    }

    @Test
    fun `the in-flight limit caps how many messages are worked on, however many cooks there are`() {
        val t = kitchen(cookMs = 500.0, cookPods = 4, cookInFlight = 2)
        val sim = Simulation(t, SimConfig(baseRps = 8.0, autoscalingEnabled = false, circuitBreakersEnabled = false), seed = 5)
        var maxBusy = 0
        repeat(80) {
            sim.advance(100.0)
            maxBusy = maxOf(maxBusy, sim.service("cook").inFlight)
        }
        assertTrue(maxBusy <= 2, "at most 2 cooking at once: $maxBusy")
        assertTrue(sim.stream("cook.q").lag > 5, "and the rest waits on the stream")
    }

    @Test
    fun `an event marked whenServed is published only after the customer is served`() {
        val (_, rec) = run(kitchen(cookMs = 600.0), rps = 2.0, seconds = 10)
        assertTrue(rec.choresAt.size > 5)
        for ((r, at) in rec.choresAt) assertTrue(r.outcome?.ok == true && at >= r.finishedAt)
    }

    @Test
    fun `stream links show up in the call graph`() {
        val links = kitchen().links
        assertTrue(links.any { it.from == "order" && it.to == "cook" && it.kind == LinkKind.STREAM && it.stream == "cook.q" })
        assertTrue(links.any { it.from == "cook" && it.to == "bag" && it.kind == LinkKind.STREAM })
        assertTrue(links.any { it.from == "order" && it.to == "till" && it.stream == "refunds" })
    }

    @Test
    fun `idempotent consumers check every delivery against the shared store`() {
        val (sim, _) = run(kitchen(dedupe = true), rps = 1.0, seconds = 10, SimConfig(idempotentConsumers = true))
        val deliveries = sim.streams.sumOf { st -> st.acked }
        val db = sim.service("db")
        assertTrue(db.callsServed >= deliveries - 2, "one store call per delivery: ${db.callsServed} for $deliveries")

        val (off, _) = run(kitchen(dedupe = true), rps = 1.0, seconds = 10)
        assertEquals(0L, off.service("db").callsServed, "without idempotency nobody asks the store")
    }

    @Test
    fun `with idempotent consumers a store outage stops the streams`() {
        val (sim, rec) = run(kitchen(dedupe = true), rps = 1.0, seconds = 15, SimConfig(idempotentConsumers = true)) {
            it.setIncident(it.service("db"), Incident.POWER_OUTAGE)
        }
        assertTrue(sim.stream("cook.q").deadLettered > 3, "no store, no ack: ${sim.stream("cook.q").deadLettered}")
        assertTrue(rec.finished.none { it.outcome?.code == 200 }, "nothing served whole")

        val (off, offRec) = run(kitchen(dedupe = true), rps = 1.0, seconds = 15) { it.setIncident(it.service("db"), Incident.POWER_OUTAGE) }
        assertEquals(0L, off.stream("cook.q").deadLettered, "not idempotent: the store doesn't matter")
        assertTrue(offRec.finished.count { it.outcome?.code == 200 } > 5)
    }

    @Test
    fun `a redriven dish rejoins an order that is still being made`() {
        // the burger dies at once (bad deploy, 300 ms a try); the soda takes 8 s, so the orders are still open
        // when the cook is fixed and the dead burgers are redriven
        val t = kitchen(sodaMs = 8_000.0)
        val (sim, rec) = run(t, rps = 1.0, seconds = 20, seed = 5) { s ->
            val cook = s.service("cook")
            s.setIncident(cook, Incident.BAD_DEPLOY)
            s.scheduler.schedule(4_000.0) {
                s.setIncident(cook, null)
                s.redrive(cook)
            }
        }
        val cookQ = sim.stream("cook.q")
        assertTrue(cookQ.redriven > 0, "something was redriven")
        assertTrue(cookQ.deadLetters.isEmpty(), "the dead-letter queue is empty: ${cookQ.deadLetters.size}")
        val rescued = rec.finished.filter { r -> r.trail?.messages?.any { it.redrives > 0 && it.stream === cookQ } == true }
        assertTrue(rescued.isNotEmpty())
        assertTrue(rescued.all { it.outcome?.code == 200 }, "served whole after the redrive: ${rescued.map { it.outcome }}")
    }

    @Test
    fun `a redriven dish for an order that already went out is stale`() {
        val (sim, _) = run(kitchen(), rps = 1.0, seconds = 20, SimConfig(deadlinePropagation = true)) { s ->
            val cook = s.service("cook")
            s.setIncident(cook, Incident.BAD_DEPLOY)
            s.scheduler.schedule(10_000.0) {
                s.setIncident(cook, null)
                s.redrive(cook)
            }
        }
        val cookQ = sim.stream("cook.q")
        assertTrue(cookQ.redriven > 0)
        assertTrue(cookQ.droppedStale > 0, "the customers had their 206 already: dropped unread (${cookQ.droppedStale})")
    }

    @Test
    fun `a lost refund is paid when redriven after the fix`() {
        val (sim, _) = run(kitchen(cookErrors = 1.0), rps = 1.0, seconds = 25) { s ->
            val till = s.service("till")
            s.setIncident(till, Incident.BAD_DEPLOY)
            s.scheduler.schedule(15_000.0) {
                s.setIncident(till, null)
                s.redrive(till)
            }
        }
        assertTrue(sim.stream("refunds").redriven > 0, "some refunds died first")
        assertTrue(sim.refundsRecovered > 0, "and were paid after the redrive")
        assertEquals(0L, sim.refundsLost, "nobody is out of pocket")
    }
}
