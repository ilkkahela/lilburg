package lilburg.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchedulerTest {
    @Test
    fun `events run in time order and ties in insertion order`() {
        val s = Scheduler()
        val seen = mutableListOf<String>()
        s.schedule(20.0) { seen += "b" }
        s.schedule(10.0) { seen += "a" }
        s.schedule(20.0) { seen += "c" }
        val cancelled = s.schedule(15.0) { seen += "x" }
        cancelled.cancel()
        s.advanceTo(19.0)
        assertEquals(listOf("a"), seen)
        assertEquals(19.0, s.now)
        s.advanceTo(100.0)
        assertEquals(listOf("a", "b", "c"), seen)
    }
}

class CircuitBreakerTest {
    @Test
    fun `trips open after failures, probes, then closes`() {
        val transitions = mutableListOf<BreakerState>()
        val cb = CircuitBreaker(windowSize = 10, minimumCalls = 4, failureThreshold = 0.5, openMs = 1000.0, halfOpenProbes = 2) {
            transitions += it
        }
        repeat(4) { cb.record(false, 0.0) }
        assertEquals(BreakerState.OPEN, cb.state)
        assertFalse(cb.allow(500.0))
        assertTrue(cb.allow(1000.0))
        assertEquals(BreakerState.HALF_OPEN, cb.state)
        assertTrue(cb.allow(1000.0))
        assertFalse(cb.allow(1000.0), "only two probes allowed")
        cb.record(true, 1010.0)
        cb.record(true, 1020.0)
        assertEquals(BreakerState.CLOSED, cb.state)
        assertEquals(listOf(BreakerState.OPEN, BreakerState.HALF_OPEN, BreakerState.CLOSED), transitions)
    }
}

class SimulationTest {
    private fun tiny(workers: Int = 1, queue: Int = 0, latency: Latency = Latency(100.0, 100.0), timeout: Double = 1_000.0) =
        topology("tiny") {
            ingress = "gw"
            service(ServiceSpec("gw", StationKind.COUNTER, 1, 100, 100, Latency(1.0, 1.0)))
            service(ServiceSpec("backend", StationKind.GRILL, 1, workers, queue, latency))
            endpoint("GET /", 1.0, clientTimeoutMs = 5_000.0) {
                call("backend", timeoutMs = timeout)
            }
        }

    @Test
    fun `load 10 is sustainable once the shift has ramped up to it`() {
        // the load dial turned up a notch every five seconds, from the default 2 to 10, as a player would
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 2.0), seed = 1)
        while (sim.config.baseRps < 10.0) {
            repeat(5) { sim.advance(1_000.0) }
            sim.config.baseRps += 2.0
        }
        val (ok, failed, arrived) = Triple(sim.succeeded, sim.failed, sim.totalRequests)
        repeat(60) { sim.advance(1_000.0) }
        assertTrue(sim.totalRequests - arrived in 450L..750L, "~600 requests expected, got ${sim.totalRequests - arrived}")
        val served = sim.succeeded - ok
        val total = served + sim.failed - failed
        assertTrue(served.toDouble() / total > 0.99, "availability $served/$total")
    }

    @Test
    fun `starting cold at full load is a thundering herd`() {
        // an empty heat lamp and two grill cooks: the burger stream fills before the new cooks are in
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 10.0), seed = 1)
        repeat(30) { sim.advance(1_000.0) }
        assertTrue(sim.stream("kitchen.burgers").rejected > 0, "some burgers are refused at first")
    }

    @Test
    fun `customers order only once they have walked to the counter`() {
        val sim = Simulation(tiny(workers = 50, queue = 50), SimConfig(baseRps = 5.0, walkInMs = 800.0), seed = 2)
        val early = mutableListOf<String>()
        val walking = HashSet<Long>()
        sim.addListener(object : SimListener {
            override fun onRequestArrived(request: Request) {
                if (!request.walkingIn || request.arrivedAt != request.enteredAt + 800.0) early += "#${request.id} not walking in"
                walking += request.id
            }
            override fun onCall(from: Service?, job: Job) {
                val r = job.request
                if (r.walkingIn || sim.now < r.enteredAt + 800.0) early += "#${r.id} called ${job.service.name} at ${sim.now}"
                if (from == null) walking -= r.id
            }
        })
        repeat(10) { sim.advance(1_000.0) }
        assertTrue(early.isEmpty(), "ordered before reaching the counter: ${early.take(3)}")
        assertTrue(sim.succeeded > 20, "served ${sim.succeeded}")
        assertTrue(sim.activeRequests.all { it.walkingIn == (it.id in walking) }, "still walking = not at the counter yet")
        // latency counts from the counter: one 100 ms call, not the walk
        val p50 = sim.requestStats.snapshot(sim.now).p50
        assertTrue(p50 < 300.0, "p50 $p50")
    }

    @Test
    fun `saturated service with no queue rejects with 503`() {
        val sim = Simulation(tiny(workers = 1, queue = 0), SimConfig(baseRps = 50.0, retriesEnabled = false, circuitBreakersEnabled = false, autoscalingEnabled = false))
        repeat(10) { sim.advance(1_000.0) }
        assertTrue((sim.failuresByCode[503] ?: 0) > 100, "expected many 503s: ${sim.failuresByCode}")
        assertTrue(sim.service("backend").callsServed in 80L..110L, "one worker at 100ms ≈ 10 rps")
    }

    @Test
    fun `slow dependency produces timeouts and wasted work`() {
        val sim = Simulation(
            tiny(workers = 50, queue = 50, latency = Latency(500.0, 500.0), timeout = 200.0),
            SimConfig(baseRps = 5.0, retriesEnabled = false, circuitBreakersEnabled = false, autoscalingEnabled = false),
        )
        repeat(10) { sim.advance(1_000.0) }
        assertTrue((sim.failuresByCode[504] ?: 0) > 20)
        assertTrue(sim.service("backend").wastedCalls > 20, "callee keeps cooking for customers who left")
    }

    @Test
    fun `retries amplify load on a failing dependency`() {
        fun backendCalls(retries: Boolean): Long {
            val topo = topology("retry") {
                ingress = "gw"
                service(ServiceSpec("gw", StationKind.COUNTER, 1, 100, 100, Latency(1.0, 1.0)))
                service(ServiceSpec("backend", StationKind.GRILL, 1, 100, 100, Latency(10.0, 10.0), errorRate = 0.9))
                endpoint("GET /", 1.0, 5_000.0) { call("backend", 1_000.0, retries = 3) }
            }
            val sim = Simulation(topo, SimConfig(baseRps = 10.0, retriesEnabled = retries, circuitBreakersEnabled = false, autoscalingEnabled = false), seed = 7)
            repeat(20) { sim.advance(1_000.0) }
            return sim.service("backend").callsServed + sim.service("backend").callsFailed
        }
        assertTrue(backendCalls(true) > 3 * backendCalls(false))
    }

    @Test
    fun `power outage takes all pods down and they come back afterwards`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 10.0, autoscalingEnabled = false))
        val grill = sim.service("grill-service")
        sim.advance(1_000.0)
        sim.setIncident(grill, Incident.POWER_OUTAGE, durationMs = 5_000.0)
        assertEquals(0, grill.readyPods)
        assertTrue(grill.pods.all { it.state == PodState.CRASHED })
        sim.advance(4_000.0)
        assertEquals(0, grill.readyPods)
        sim.advance(1_000.0 + grill.spec.coldStartMs + 100.0)
        // its own cooks are back (floor-crew helpers may have come to help with the backlog too)
        assertEquals(grill.spec.pods, grill.pods.count { it.crew == null && it.state == PodState.READY })
    }

    @Test
    fun `the heat lamp opens empty, only the grill fills it, and every miss goes to the grill`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 4.0), seed = 3)
        val lamp = sim.service("patty-cache")
        assertEquals(0, lamp.stock)
        var lookups = 0
        var misses = 0
        var failedLookups = 0
        var grillCalls = 0
        var stocked = 0L
        var firstLookupMissed: Boolean? = null
        sim.addListener(object : SimListener {
            override fun onCall(from: Service?, job: Job) {
                if (job.service.name == "grill-service" && job.attempt == 0) grillCalls++
            }

            override fun onCallReturned(job: Job, outcome: Outcome) {
                if (job.service !== lamp) return
                lookups++
                if (firstLookupMissed == null) firstLookupMissed = outcome == Outcome.MISS
                if (!outcome.ok) failedLookups++ else if (outcome == Outcome.MISS) misses++
            }

            override fun onCacheStocked(cache: Service, cook: Job, kept: Int, binned: Int) {
                assertEquals("grill-service", cook.service.name)
                assertEquals(2 + if (cook.abandoned) 1 else 0, kept + binned)
                stocked += kept
            }
        })
        sim.advance(60_000.0)
        assertEquals(true, firstLookupMissed, "a cold cache")
        assertTrue(lookups > 100, "lookups: $lookups")
        assertEquals(misses.toLong(), lamp.cacheMisses)
        // every patty taken from under the lamp was put there by the grill
        assertEquals(stocked, lamp.cacheHits + lamp.stock + lamp.expired + lamp.lost)
        assertEquals(misses + failedLookups, grillCalls)
        val ratio = lamp.cacheHits.toDouble() / lookups
        assertTrue(ratio in 0.55..0.8, "hit ratio $ratio")
    }

    @Test
    fun `the grill fetches the frozen patties first, then cooks them`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 3.0), seed = 8)
        var fetches = 0
        var cooked = 0
        sim.addListener(object : SimListener {
            override fun onCall(from: Service?, job: Job) {
                val grillJob = job.parent ?: return
                if (job.service.name != "inventory-db" || grillJob.service.name != "grill-service" || job.attempt > 0) return
                assertEquals(grillJob.startedAt, job.createdAt, "the fridge first")
                fetches++
            }

            override fun onCallReturned(job: Job, outcome: Outcome) {
                if (job.service.name != "grill-service" || !outcome.ok) return
                // the cooking comes after the fetch, and takes most of the time
                assertTrue(job.finishedAt - job.startedAt >= 500.0, "cooked for ${job.finishedAt - job.startedAt} ms")
                cooked++
            }
        })
        sim.advance(60_000.0)
        assertTrue(fetches > 10 && cooked > 10, "fetches $fetches, cooked $cooked")
    }

    @Test
    fun `the fryer and the soda taps keep up at load 10 and jam above it`() {
        /** The fries and drinks streams after two minutes, and the most fries ever waiting. */
        fun sides(rps: Double): Triple<Stream, Stream, Int> {
            val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = rps), seed = 6)
            var friesBacklog = 0
            repeat(120) {
                sim.advance(1_000.0)
                friesBacklog = maxOf(friesBacklog, sim.stream("kitchen.fries").lag)
            }
            return Triple(sim.stream("kitchen.fries"), sim.stream("kitchen.drinks"), friesBacklog)
        }
        val (fries, drinks, friesBacklog) = sides(10.0)
        assertEquals(0L, fries.rejected + drinks.rejected, "load 10: neither stream fills up")
        assertTrue(friesBacklog < 15, "load 10: fries backlog $friesBacklog")
        val (_, rushDrinks, rushBacklog) = sides(16.0)
        assertTrue(rushDrinks.rejected > 20, "load 16: the drinks stream fills up and refuses combos (${rushDrinks.rejected})")
        assertTrue(rushBacklog > 25, "load 16: the fries back up ($rushBacklog waiting)")
    }

    @Test
    fun `when it's quiet, patties go stale under the lamp`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 0.2), seed = 5)
        sim.advance(120_000.0)
        val lamp = sim.service("patty-cache")
        assertTrue(lamp.expired > 0, "expired ${lamp.expired}")
    }

    @Test
    fun `a heat lamp that goes down loses its stock and opens empty again`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 6.0), seed = 9)
        val lamp = sim.service("patty-cache")
        while (lamp.stock == 0) sim.advance(100.0)
        val had = lamp.stock
        sim.setIncident(lamp, Incident.POWER_OUTAGE, durationMs = 3_000.0)
        assertEquals(0, lamp.stock)
        assertEquals(had.toLong(), lamp.lost)
        val hits = lamp.cacheHits
        sim.advance(2_000.0)
        assertEquals(0, lamp.stock, "nothing goes in while it's down")
        assertEquals(hits, lamp.cacheHits)
        sim.advance(1_000.0 + lamp.spec.coldStartMs + 12_000.0)
        assertTrue(lamp.cacheHits > hits, "back up, and the grill fills it again")
    }

    @Test
    fun `cache outage falls back to the grill instead of failing`() {
        // at the usual load: the grill is slow, and a rush without the heat lamp would swamp it (a stampede)
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 1.5, autoscalingEnabled = false), seed = 3)
        sim.setIncident(sim.service("patty-cache"), Incident.POWER_OUTAGE)
        repeat(60) { sim.advance(1_000.0) }
        assertTrue(sim.succeeded > 60, "succeeded ${sim.succeeded}")
        assertTrue(sim.failed * 20 < sim.succeeded, "failed ${sim.failed}")
        assertEquals(0L, sim.service("patty-cache").cacheHits)
        assertTrue(sim.service("grill-service").callsServed > 40, "every patty now comes off the grill")
    }

    @Test
    fun `autoscaler adds pods under load`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 40.0))
        repeat(30) { sim.advance(1_000.0) }
        assertTrue(sim.service("grill-service").activePods > 2 || sim.service("fryer-service").activePods > 2)
    }

    @Test
    fun `rate limiter turns customers away with 429`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 30.0, rateLimiterEnabled = true, rateLimitRps = 10.0, rateLimitBurst = 5.0))
        repeat(10) { sim.advance(1_000.0) }
        assertTrue((sim.failuresByCode[429] ?: 0) > 100)
    }
}

class SchemaTest {
    @Test
    fun `every service publishes a contract with numbered fields`() {
        for (s in Scenarios.lilBurg.services) {
            val api = s.api ?: error("${s.name} has no api")
            for (m in listOf(api.request, api.response)) {
                assertTrue(m.fields.isNotEmpty(), "${m.name} is empty")
                assertEquals((1..m.fields.size).toList(), m.fields.map { it.tag }, "${m.name} tags")
            }
        }
    }

    @Test
    fun `samples share the order id across one request and proto renders every service`() {
        val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 5.0), seed = 2)
        var grillJob: Job? = null
        sim.addListener(object : SimListener {
            override fun onCall(from: Service?, job: Job) {
                if (job.service.name == "grill-service" && grillJob == null) grillJob = job
            }
        })
        repeat(20) { sim.advance(1_000.0) }
        val job = grillJob ?: error("no grill call seen")
        val sample = Schemas.sample(job.service.spec.api!!.request, job.request, sim.now).toMap()
        assertEquals("\"ORD-${job.request.id}\"", sample["order_id"])
        val env = Schemas.envelope(job).toMap()
        assertEquals(job.call.timeoutMs.toLong().toString(), env["deadline_ms"])
        val proto = Schemas.renderProto(Scenarios.lilBurg)
        for (s in Scenarios.lilBurg.services) assertTrue("rpc ${s.api!!.method}(" in proto, s.name)
    }
}

class FailureModeTest {
    private fun quietConfig() = SimConfig(baseRps = 10.0, retriesEnabled = false, circuitBreakersEnabled = false, autoscalingEnabled = false, crewHelps = false)

    @Test
    fun `expired certificate fails fast with 525 and the cooks stay idle`() {
        val sim = Simulation(Scenarios.lilBurg, quietConfig(), seed = 5)
        val coffee = sim.service("hot-drinks-service")
        sim.setIncident(coffee, Incident.CERT_EXPIRED)
        repeat(25) { sim.advance(1_000.0) }
        assertEquals(0L, coffee.callsServed)
        assertTrue((sim.failuresByCode[525] ?: 0) > 10, "${sim.failuresByCode}")
        assertTrue(coffee.pods.all { it.state == PodState.READY })
    }

    @Test
    fun `dns failure loses calls and callers time out instead`() {
        val sim = Simulation(Scenarios.lilBurg, quietConfig(), seed = 5)
        val pay = sim.service("payment-service")
        sim.setIncident(pay, Incident.DNS)
        repeat(10) { sim.advance(1_000.0) }
        sim.config.baseRps = 0.0
        sim.advance(5_000.0) // let every lost call hit its caller's timeout
        assertEquals(0L, pay.callsServed + pay.callsFailed, "the service never sees a single call")
        assertTrue(pay.lostCalls > 30)
        assertTrue(sim.totalTimeouts >= pay.lostCalls, "timeouts ${sim.totalTimeouts} lost ${pay.lostCalls}")
    }

    @Test
    fun `pool leak shrinks capacity until fixed`() {
        val sim = Simulation(Scenarios.lilBurg, quietConfig(), seed = 5)
        val order = sim.service("order-service")
        val full = order.capacity
        sim.setIncident(order, Incident.POOL_LEAK)
        repeat(30) { sim.advance(1_000.0) }
        assertTrue(order.capacity < full / 2, "capacity ${order.capacity} of $full")
        sim.setIncident(order, null)
        assertEquals(full, order.capacity)
    }

    @Test
    fun `crashloop keeps killing pods with growing back-off`() {
        val sim = Simulation(Scenarios.lilBurg, quietConfig(), seed = 5)
        val grill = sim.service("grill-service")
        sim.setIncident(grill, Incident.CRASHLOOP)
        repeat(60) { sim.advance(1_000.0) }
        assertTrue(grill.pods.any { it.restarts >= 3 }, "restarts: ${grill.pods.map { it.restarts }}")
        assertTrue(grill.pods.all { it.lastCrash == "OOMKilled" })
    }

    @Test
    fun `gc pauses stretch latency without errors`() {
        /** The worst ten-second p99 at the fridge in half a minute. */
        fun p99(incident: Incident?): Double {
            val sim = Simulation(Scenarios.lilBurg, quietConfig(), seed = 9)
            val db = sim.service("inventory-db")
            sim.setIncident(db, incident)
            var worst = 0.0
            repeat(30) {
                sim.advance(1_000.0)
                if (it >= 4) worst = maxOf(worst, db.stats.snapshot(sim.now).p99)
            }
            return worst
        }
        val paused = p99(Incident.GC_PAUSE)
        val normal = p99(null)
        assertTrue(paused > 3 * normal, "p99 with GC pauses $paused, without $normal")
    }

    @Test
    fun `disk full fails writes with 507`() {
        val sim = Simulation(Scenarios.lilBurg, quietConfig(), seed = 5)
        sim.setIncident(sim.service("fulfillment-service"), Incident.DISK_FULL)
        repeat(20) { sim.advance(1_000.0) }
        assertTrue((sim.failuresByCode[507] ?: 0) > 10, "${sim.failuresByCode}")
    }
}

class LobbyServicesTest {
    /** A front door that publishes an event to a slow consumer after every order. */
    private fun withConsumer(delayMs: Double = 0.0) = topology("events") {
        ingress = "gw"
        service(ServiceSpec("gw", StationKind.COUNTER, 1, 100, 100, Latency(1.0, 1.0)))
        service(ServiceSpec("kitchen", StationKind.GRILL, 1, 50, 50, Latency(20.0, 20.0)))
        service(ServiceSpec("bussers", StationKind.HOUSEKEEPING, 1, 1, 200, Latency(400.0, 400.0)))
        endpoint("POST /", 1.0, clientTimeoutMs = 2_000.0) {
            call("kitchen", timeoutMs = 1_000.0)
            publish("bussers", delayMs = delayMs)
        }
    }

    @Test
    fun `published events never slow the request down and pile up at a slow consumer`() {
        val sim = Simulation(withConsumer(), SimConfig(baseRps = 10.0, autoscalingEnabled = false), seed = 3)
        repeat(10) { sim.advance(1_000.0) }
        assertEquals(0L, sim.failed)
        assertTrue(sim.requestStats.snapshot(sim.now).p99 < 100.0, "requests don't wait for the bussers")
        val bussers = sim.service("bussers")
        assertTrue(bussers.callsServed in 15L..30L, "one busser at 400 ms: ${bussers.callsServed}")
        assertTrue(bussers.queue.size > 40, "the backlog grows: ${bussers.queue.size}")
    }

    @Test
    fun `events to a dead consumer are lost but the orders still succeed`() {
        val sim = Simulation(withConsumer(delayMs = 500.0), SimConfig(baseRps = 10.0, autoscalingEnabled = false), seed = 4)
        sim.setIncident(sim.service("bussers"), Incident.POWER_OUTAGE)
        repeat(5) { sim.advance(1_000.0) }
        assertEquals(0L, sim.failed)
        assertTrue(sim.service("bussers").callsFailed > 30, "refused events: ${sim.service("bussers").callsFailed}")
    }

    @Test
    fun `serverless scales from zero with a cold start and back to zero when idle`() {
        val topo = topology("faas") {
            ingress = "gw"
            service(ServiceSpec("gw", StationKind.COUNTER, 1, 100, 100, Latency(1.0, 1.0)))
            service(
                ServiceSpec(
                    "fn", StationKind.RESTROOM, pods = 0, workersPerPod = 1, queueCapacity = 40, latency = Latency(200.0, 200.0),
                    coldStartMs = 1_000.0, autoscale = AutoscalePolicy(0, 3), serverless = true, idleTimeoutMs = 2_000.0,
                ),
            )
            endpoint("POST /invoke", 1.0, clientTimeoutMs = 5_000.0) { call("fn", timeoutMs = 4_000.0) }
        }
        val sim = Simulation(topo, SimConfig(baseRps = 0.0), seed = 5)
        val fn = sim.service("fn")
        assertEquals(0, fn.activePods, "nobody on duty")
        sim.config.baseRps = 8.0
        sim.advance(3_000.0)
        assertTrue(fn.activePods in 1..3, "instances started on demand, capped at 3: ${fn.activePods}")
        assertTrue(sim.requestStats.snapshot(sim.now).p99 >= 1_000.0, "the first calls paid for the cold start")
        sim.config.baseRps = 0.0
        sim.advance(5_000.0)
        assertEquals(0, fn.activePods, "scaled back to zero")
        assertEquals(0L, sim.failed)
    }
}

class FloorCrewTest {
    /** A kitchen whose grill can't keep up, plus a chore board that only the floor crew works on. */
    /** A counter and a grill, one of them slow (two workers, 300 ms a job), and chores for the crew. */
    private fun withCrew(crewSize: Int, choreFraction: Double = 0.0, slowCounter: Boolean = false) = topology("crew") {
        ingress = "gw"
        crew = CrewSpec(size = crewSize, switchMs = 500.0, helperSlowdown = 1.0, maxHelpersPerService = 2)
        val slow = Latency(300.0, 300.0)
        val quick = Latency(1.0, 1.0)
        service(ServiceSpec("gw", StationKind.COUNTER, 1, if (slowCounter) 2 else 100, 100, if (slowCounter) slow else quick))
        service(ServiceSpec("grill", StationKind.GRILL, 1, if (slowCounter) 100 else 2, 40, if (slowCounter) quick else slow))
        service(ServiceSpec("chores", StationKind.HOUSEKEEPING, 0, 1, 50, Latency(200.0, 200.0), crewOnly = true))
        endpoint("POST /", 1.0, clientTimeoutMs = 10_000.0) {
            call("grill", timeoutMs = 9_000.0)
            publish("chores", fraction = choreFraction)
        }
    }

    @Test
    fun `chores with no staff of their own are done by the floor crew, who then go back to the floor`() {
        val sim = Simulation(withCrew(crewSize = 2, choreFraction = 1.0), SimConfig(baseRps = 2.0, autoscalingEnabled = false), seed = 8)
        val chores = sim.service("chores")
        assertEquals(0, chores.activePods, "nobody is assigned to chores at the start")
        repeat(10) { sim.advance(1_000.0) }
        assertTrue(chores.callsServed > 10, "the crew did the chores: ${chores.callsServed}")
        assertEquals(0L, chores.callsFailed)
        sim.config.baseRps = 0.0
        repeat(5) { sim.advance(1_000.0) }
        assertEquals(0, chores.activePods, "everyone back on the floor")
        assertTrue(sim.crew.all { it.pod == null })
    }

    @Test
    fun `the floor crew opens a till at a congested counter and the line drains faster`() {
        fun served(helps: Boolean): Long {
            val sim = Simulation(withCrew(crewSize = 2, slowCounter = true), SimConfig(baseRps = 9.0, autoscalingEnabled = false, crewHelps = helps), seed = 9)
            var sawHelpers = false
            repeat(15) {
                sim.advance(1_000.0)
                if (sim.service("gw").crewHere > 0) sawHelpers = true
            }
            assertEquals(helps, sawHelpers, "helpers at the counter when allowed (helps=$helps)")
            return sim.service("gw").callsServed
        }
        val alone = served(helps = false)
        val helped = served(helps = true)
        assertTrue(helped > alone * 1.2, "the helpers clear the line: alone $alone, helped $helped")
    }

    @Test
    fun `the floor crew never helps in the kitchen, which scales on its own`() {
        val sim = Simulation(withCrew(crewSize = 2), SimConfig(baseRps = 9.0, autoscalingEnabled = false), seed = 9)
        repeat(15) {
            sim.advance(1_000.0)
            assertEquals(0, sim.service("grill").crewHere, "nobody from the crew at the grill")
        }
        assertTrue(sim.service("grill").queue.isNotEmpty(), "though the grill is swamped")
    }

    @Test
    fun `a rush at the counter never pulls servers off chores`() {
        val sim = Simulation(withCrew(crewSize = 1, choreFraction = 1.0, slowCounter = true), SimConfig(baseRps = 1.0, autoscalingEnabled = false), seed = 10)
        repeat(4) { sim.advance(1_000.0) }
        val chores = sim.service("chores")
        assertTrue(chores.callsServed > 0, "quiet: the only server does chores")
        val done = chores.callsServed
        sim.config.baseRps = 12.0
        repeat(6) {
            sim.advance(1_000.0)
            assertTrue(sim.crew.single().assignment?.name != "gw", "rush: still on chores")
        }
        assertTrue(chores.callsServed > done, "the chores keep getting done")
        assertTrue(sim.service("gw").queue.isNotEmpty(), "the line waits meanwhile")
    }

    /** A front desk with 8 threads calling a slow station for half its orders and a quick one for the rest. */
    private fun twoDependencies() = topology("bulkheads") {
        ingress = "gw"
        service(ServiceSpec("gw", StationKind.COUNTER, 1, 200, 200, Latency(1.0, 1.0)))
        service(ServiceSpec("front", StationKind.TICKET_RAIL, 1, 8, 40, Latency(5.0, 5.0)))
        service(ServiceSpec("slow", StationKind.COFFEE, 1, 50, 50, Latency(3_000.0, 3_000.0)))
        service(ServiceSpec("quick", StationKind.SODA, 1, 50, 50, Latency(20.0, 20.0)))
        endpoint("POST /slow", 0.5, clientTimeoutMs = 2_000.0) {
            call("front", timeoutMs = 9_000.0) { call("slow", timeoutMs = 8_000.0, bulkhead = 2) }
        }
        endpoint("POST /quick", 0.5, clientTimeoutMs = 2_000.0) {
            call("front", timeoutMs = 9_000.0) { call("quick", timeoutMs = 8_000.0, bulkhead = 2) }
        }
    }

    @Test
    fun `a bulkhead keeps a slow station from tying up every thread`() {
        fun run(bulkheads: Boolean): Pair<Double, Int> {
            val sim = Simulation(twoDependencies(), SimConfig(baseRps = 10.0, autoscalingEnabled = false, circuitBreakersEnabled = false, bulkheadsEnabled = bulkheads), seed = 3)
            var quickOk = 0
            var quick = 0
            var mostWaiting = 0
            sim.addListener(object : SimListener {
                override fun onRequestFinished(request: Request) {
                    if (request.endpoint.name != "POST /quick" || sim.now < 5_000) return
                    quick++
                    if (request.outcome!!.ok) quickOk++
                }
            })
            val front = sim.service("front")
            repeat(300) {
                sim.advance(100.0)
                mostWaiting = maxOf(mostWaiting, front.pods.sumOf { it.waitingOn("slow") })
            }
            return quickOk.toDouble() / quick to mostWaiting
        }
        val (without, waitingWithout) = run(bulkheads = false)
        val (with, waitingWith) = run(bulkheads = true)
        assertTrue(waitingWith <= 2, "never more than two threads wait on the slow station: $waitingWith")
        assertEquals(0, waitingWithout, "without bulkheads nothing is counted")
        assertTrue(without < 0.5, "without: the slow calls take every thread and the quick orders starve ($without)")
        assertTrue(with > 0.95, "with: the quick orders get through ($with)")
    }

    @Test
    fun `bulkheads keep a throttled espresso machine from taking the burgers down with it`() {
        /** Of the burgers and combos ordered in a minute of throttled espresso at load 10: the share served. */
        fun burgers(bulkheads: Boolean, throttled: Boolean = true): Double {
            val sim = Simulation(Scenarios.lilBurg, SimConfig(baseRps = 2.0, bulkheadsEnabled = bulkheads), seed = 7)
            var ok = 0
            var all = 0
            sim.addListener(object : SimListener {
                override fun onRequestFinished(request: Request) {
                    if (sim.now < 40_000 || request.endpoint.name !in setOf("POST /orders/burger", "POST /orders/combo")) return
                    all++
                    if (request.outcome!!.ok) ok++
                }
            })
            while (sim.config.baseRps < 10.0) {
                repeat(5) { sim.advance(1_000.0) }
                sim.config.baseRps += 2.0
            }
            repeat(20) { sim.advance(1_000.0) }
            if (throttled) sim.setIncident(sim.service("hot-drinks-service"), Incident.THROTTLED)
            repeat(60) { sim.advance(1_000.0) }
            return ok.toDouble() / all
        }
        val without = burgers(bulkheads = false)
        val with = burgers(bulkheads = true)
        assertTrue(without < 0.8, "without bulkheads the coffee waiters starve the order desk: $without")
        assertTrue(with > 0.98, "with them only the coffee fails: $with")
        assertTrue(burgers(bulkheads = true, throttled = false) > 0.99, "and on a good day they cost the burgers nothing")
    }

    @Test
    fun `links list callers and callees with how they work together`() {
        val links = Scenarios.lilBurg.links
        assertTrue(Link(CUSTOMER, "api-gateway", LinkKind.CALL, 4_000.0 * Scenarios.PACE, 0) in links)
        assertTrue(links.any { it.from == "assembly-service" && it.to == "patty-cache" && it.kind == LinkKind.CACHE })
        assertTrue(links.any { it.from == "assembly-service" && it.to == "grill-service" && it.kind == LinkKind.ON_MISS })
        assertTrue(links.any { it.from == "order-service" && it.to == "drinks-service" && it.kind == LinkKind.CALL })
        assertTrue(links.any { it.from == "order-service" && it.to == "assembly-service" && it.kind == LinkKind.STREAM && it.stream == "kitchen.burgers" })
        assertTrue(links.any { it.from == "fryer-service" && it.to == "fulfillment-service" && it.kind == LinkKind.STREAM })
        assertTrue(links.any { it.from == "order-service" && it.to == "payment-service" && it.stream == "payments.refunds" })
        assertTrue(links.any { it.from == "lavatory-fn" && it.to == "housekeeping" && it.kind == LinkKind.EVENT })
        assertTrue(links.any { it.from == "api-gateway" && it.to == "housekeeping" && it.kind == LinkKind.EVENT })
    }
}
