package lilburg.sim

import kotlin.system.exitProcess

private const val USAGE = """
lilburg-headless: run the Lil'Burg microservice simulation without graphics and print a report.

  --seconds N        simulated seconds to run            (default 120)
  --rps N            base arrival rate                   (default 2)
  --seed N           random seed                         (default 42)
  --no-retries       disable client retries
  --no-breakers      disable circuit breakers
  --no-autoscale     disable the horizontal pod autoscaler
  --rate-limit N     enable ingress rate limiting at N rps
  --deadlines        enable deadline propagation (stream consumers also drop orders whose customer left)
  --idempotent       stream consumers deduplicate redeliveries
  --bulkheads        each pod caps the threads waiting on any one station
  --chaos            unleash the chaos monkey
  --incident S:K@T   at T seconds hit service S with failure mode K for 20 s, e.g. grill-service:GC_PAUSE@30
                     K = CRASHLOOP | CERT_EXPIRED | POOL_LEAK | GC_PAUSE | THROTTLED | BAD_DEPLOY
                         DNS | DISK_FULL | POWER_OUTAGE
  --bus T            a tour bus (4x traffic for 8 s) arrives at T seconds
  --log              print the event log
  --schema           print the message contracts (.proto style) and exit
"""

fun main(args: Array<String>) {
    val config = SimConfig()
    var seconds = 120
    var seed = 42L
    var printLog = false
    val incidents = mutableListOf<Triple<String, Incident, Double>>()
    val buses = mutableListOf<Double>()

    val it = args.iterator()
    try {
        while (it.hasNext()) {
            when (val a = it.next()) {
                "--seconds" -> seconds = it.next().toInt()
                "--rps" -> config.baseRps = it.next().toDouble()
                "--seed" -> seed = it.next().toLong()
                "--no-retries" -> config.retriesEnabled = false
                "--no-breakers" -> config.circuitBreakersEnabled = false
                "--no-autoscale" -> config.autoscalingEnabled = false
                "--rate-limit" -> {
                    config.rateLimiterEnabled = true
                    config.rateLimitRps = it.next().toDouble()
                }
                "--deadlines" -> config.deadlinePropagation = true
                "--idempotent" -> config.idempotentConsumers = true
                "--bulkheads" -> config.bulkheadsEnabled = true
                "--chaos" -> config.chaosMonkey = true
                "--incident" -> {
                    val spec = it.next()
                    val (svc, rest) = spec.split(":", limit = 2)
                    val (kind, at) = rest.split("@", limit = 2)
                    incidents += Triple(svc, Incident.valueOf(kind.uppercase()), at.toDouble() * 1000)
                }
                "--bus" -> buses += it.next().toDouble() * 1000
                "--log" -> printLog = true
                "--schema" -> {
                    print(Schemas.renderProto(Scenarios.lilBurg))
                    return
                }
                "-h", "--help" -> {
                    println(USAGE.trimIndent())
                    return
                }
                else -> error("unknown argument $a")
            }
        }
    } catch (e: Exception) {
        System.err.println("error: ${e.message}\n${USAGE.trimIndent()}")
        exitProcess(2)
    }

    val sim = Simulation(Scenarios.lilBurg, config, seed)
    if (config.chaosMonkey) sim.armChaosMonkey()
    for ((svc, kind, at) in incidents) {
        val service = sim.service(svc)
        sim.scheduler.schedule(at) { sim.setIncident(service, kind, 20_000.0) }
    }
    for (at in buses) sim.scheduler.schedule(at) { sim.touristBus() }

    // Track per-service stats across the whole run.
    val allLatencies = ArrayList<Double>()
    sim.addListener(object : SimListener {
        override fun onRequestFinished(request: Request) {
            if (request.outcome!!.ok) allLatencies += request.latencyMs
        }
    })
    val step = 1_000.0
    repeat(seconds) { sim.advance(step) }

    println(Report.render(sim, allLatencies, printLog))
}

object Report {
    fun render(sim: Simulation, okLatencies: List<Double>, includeLog: Boolean): String = buildString {
        val sorted = okLatencies.sorted()
        fun pct(p: Double) = if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * p).toInt()]
        val total = sim.succeeded + sim.failed
        val availability = if (total == 0L) 1.0 else sim.succeeded.toDouble() / total
        appendLine("== ${sim.topology.name} :: ${"%.0f".format(sim.now / 1000)} s simulated ==")
        appendLine(
            "requests %d  ok %d  failed %d  availability %.3f%%  (SLO %.1f%%)".format(
                sim.totalRequests, sim.succeeded, sim.failed, availability * 100, sim.topology.sloTarget * 100,
            ),
        )
        appendLine("latency (ok) p50 %.0f ms  p95 %.0f ms  p99 %.0f ms".format(pct(0.5), pct(0.95), pct(0.99)))
        appendLine("failures by status: ${sim.failuresByCode.ifEmpty { "none" }}")
        appendLine("error budget left: %.0f%%   score: %d (a point is a cent)".format(sim.budget.fraction * 100, sim.score))
        appendLine(
            "revenue \$%.2f (\$%.2f/hr; sales \$%.2f minus vouchers \$%.2f)   costs \$%.2f (\$%.2f/hr, \$%.2f/hr right now)   profit \$%.2f (\$%.2f/hr); per hour: the last minute's average".format(
                sim.revenue, sim.revenuePerHour, sim.sales / 100.0, sim.vouchers / 100.0, sim.bill, sim.costsPerHour, sim.billPerHour, sim.profit, sim.profitPerHour,
            ),
        )
        appendLine("retries %d  timeouts %d".format(sim.totalRetries, sim.totalTimeouts))
        for (c in sim.services.filter { it.spec.cache != null }) {
            val lookups = c.cacheHits + c.cacheMisses
            appendLine(
                "%s: %d/%d in stock  hits %d  misses %d  hit ratio %s  stale %d  binned %d  lost %d".format(
                    c.name, c.stock, c.spec.cache!!.capacity, c.cacheHits, c.cacheMisses,
                    if (lookups == 0L) "-" else "%.0f%%".format(100.0 * c.cacheHits / lookups), c.expired, c.binned, c.lost,
                ),
            )
        }
        for ((ep, st) in sim.endpointStats) {
            val snap = st.snapshot(sim.now)
            appendLine("  %-22s last 10s: %5.1f rps  err %5.1f%%  p99 %5.0f ms".format(ep.name, snap.perSecond, snap.errorRate * 100, snap.p99))
        }
        appendLine()
        appendLine("%-20s %5s %8s %8s %7s %6s %8s %6s %6s %8s %s".format("service", "pods", "served", "failed", "wasted", "shed", "p99(10s)", "cpu", "thr", "cost", "breaker"))
        for (s in sim.services) {
            val snap = s.stats.snapshot(sim.now)
            appendLine(
                "%-20s %5d %8d %8d %7d %6s %8.0f %5.0f%% %5.0f%% %8s %s".format(
                    s.name, s.activePods, s.callsServed, s.callsFailed, s.wastedCalls,
                    if (s.shedCalls > 0) "${s.shedCalls}/${s.shedInVain}" else "0", snap.p99,
                    s.cpuUtil * 100, s.threadUtil * 100, "\$%.2f".format(s.cost), s.breaker.state,
                ),
            )
        }
        appendLine("%-20s %58s %8s".format("floor crew", "", "\$%.2f".format(sim.crewCost)))
        sim.services.filter { it.bulkheadRejections > 0 }.takeIf { it.isNotEmpty() }?.let { full ->
            appendLine("bulkheads failed fast: " + full.joinToString("  ") { "${it.name} ${it.bulkheadRejections}" })
        }
        if (sim.streams.isNotEmpty()) {
            appendLine()
            appendLine(
                "async orders: %d got 202, %d went out partial   refunds %d (lost in DLQ %d, paid twice %d, recovered %d)".format(
                    sim.acceptedOrders, sim.partialOrdersServed, sim.refundsIssued, sim.refundsLost, sim.doubleRefunds, sim.refundsRecovered,
                ),
            )
            appendLine("%-18s %-20s %6s %6s %5s %6s %6s %6s %5s %5s".format("stream", "consumer", "pub", "acked", "lag", "redel", "noack", "dupes", "dlq", "full"))
            for (st in sim.streams) {
                appendLine(
                    "%-18s %-20s %6d %6d %5d %6d %6d %6s %5d %5d".format(
                        st.name, st.consumer.name, st.published, st.acked, st.lag, st.redelivered, st.ackTimeouts,
                        if (st.deduped > 0) "${st.duplicates}/${st.deduped}d" else st.duplicates.toString(), st.deadLettered, st.rejected,
                    ),
                )
            }
        }
        if (includeLog) {
            appendLine()
            for (e in sim.log) appendLine("[%7.1fs] %-4s %s".format(e.timeMs / 1000, e.severity, e.message))
        }
    }
}
