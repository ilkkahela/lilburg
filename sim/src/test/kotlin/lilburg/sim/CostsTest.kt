package lilburg.sim

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CostsTest {
    /** A dollar per pod-second, crew-second or busy instance-second, and 50 cents a bank call: easy sums. */
    private val prices = Pricing(podPerHour = 3_600.0, crewPerHour = 3_600.0, serverlessPerHour = 3_600.0, perExternalCall = 0.5)

    private fun joint(crew: Int = 0) = topology("costs") {
        ingress = "gw"
        pricing = prices
        if (crew > 0) this.crew = CrewSpec(crew)
        service(ServiceSpec("gw", StationKind.COUNTER, 1, 50, 50, Latency(1.0, 1.0)))
        service(ServiceSpec("svc", StationKind.TICKET_RAIL, 2, 10, 50, Latency(10.0, 10.0)))
        service(ServiceSpec("db", StationKind.FRIDGE, 1, 10, 50, Latency(5.0, 5.0), costFactor = 4.0))
        service(ServiceSpec("bank", StationKind.BANK, 1, 40, 0, Latency(50.0, 50.0), external = true))
        service(
            ServiceSpec(
                "fn", StationKind.RESTROOM, 0, 1, 4, Latency(100.0, 100.0), serverless = true,
                autoscale = AutoscalePolicy(0, 2), coldStartMs = 100.0,
            ),
        )
        endpoint("POST /", 1.0, clientTimeoutMs = 2_000.0) {
            call("svc", timeoutMs = 1_000.0) {
                call("bank", timeoutMs = 500.0)
            }
        }
    }

    private fun sim(t: Topology, rps: Double, config: SimConfig = SimConfig()) =
        Simulation(t, config.apply { baseRps = rps; autoscalingEnabled = false }, 3)

    @Test
    fun `pods and the crew are billed by the hour, busy or not`() {
        val s = sim(joint(crew = 1), rps = 0.0)
        s.advance(10_000.0)
        // gw 1 + svc 2 + db 1 x 4 = 7 pod-units, plus one crew member: $8 a second; the idle function costs nothing
        assertTrue(abs(s.bill - 80.0) < 0.01, "bill: ${s.bill}")
        assertEquals(8.0 * 3_600, s.billPerHour, 0.01)
        assertEquals(0.0, s.service("fn").cost)
        assertEquals(40.0, s.service("db").cost, 0.01)
        assertEquals(s.earned - (s.bill * 100).toLong(), s.score)
    }

    @Test
    fun `revenue, costs and profit add up, lifetime and per hour`() {
        val s = sim(joint(crew = 1), rps = 3.0)
        s.advance(90_000.0)
        assertEquals(s.earned / 100.0, s.revenue, 1e-9)
        assertEquals(s.revenue - s.bill, s.profit, 1e-9)
        assertEquals(s.revenuePerHour - s.costsPerHour, s.profitPerHour, 1e-9)
        assertTrue(s.revenuePerHour > 0 && s.costsPerHour > 0)
        // steady load: the last minute's averages are close to the lifetime ones
        val hours = 90_000.0 / 3_600_000.0
        assertTrue(abs(s.revenuePerHour / (s.revenue / hours) - 1) < 0.15, "revenue/hr ${s.revenuePerHour} vs ${s.revenue / hours}")
        assertTrue(abs(s.costsPerHour / (s.bill / hours) - 1) < 0.15, "costs/hr ${s.costsPerHour} vs ${s.bill / hours}")
    }

    @Test
    fun `angry customers get vouchers, and enough of them put the joint in the red`() {
        val s = sim(joint(), rps = 3.0)
        s.setIncident(s.service("svc"), Incident.CERT_EXPIRED)
        s.advance(30_000.0)
        assertTrue(s.failed > 50, "failed: ${s.failed}")
        assertEquals(s.failed * s.topology.pricing.voucher, s.vouchers)
        assertEquals(s.sales - s.vouchers, s.earned)
        assertTrue(s.revenue < 0 && s.profit < 0, "revenue ${s.revenue}, profit ${s.profit}")
    }

    @Test
    fun `the per-hour averages cover only the last minute`() {
        val s = sim(joint(), rps = 3.0)
        s.advance(60_000.0)
        val busy = s.revenuePerHour
        assertTrue(busy > 0)
        s.config.baseRps = 0.0
        s.advance(75_000.0)
        // a quiet minute: nothing earned in it, while the pods still cost the same
        assertEquals(0.0, s.revenuePerHour, 1e-9)
        assertEquals(s.billPerHour, s.costsPerHour, s.billPerHour * 0.02)
        assertTrue(s.profitPerHour < 0)
    }

    @Test
    fun `a third-party API is billed per call, retries included`() {
        val s = sim(joint(), rps = 2.0)
        s.advance(10_000.0)
        val bank = s.service("bank")
        assertTrue(bank.billedCalls > 10)
        assertEquals(bank.billedCalls * 0.5, bank.cost, 0.001)
        assertTrue(s.score < s.earned, "the bill comes off the score")
    }

    @Test
    fun `a serverless function costs only while it boots or works`() {
        val t = topology("fn") {
            ingress = "gw"
            pricing = prices
            service(ServiceSpec("gw", StationKind.COUNTER, 1, 50, 50, Latency(1.0, 1.0), costFactor = 0.0))
            service(
                ServiceSpec(
                    "fn", StationKind.RESTROOM, 0, 1, 4, Latency(100.0, 100.0), serverless = true,
                    autoscale = AutoscalePolicy(0, 2), coldStartMs = 100.0, idleTimeoutMs = 1_000.0,
                ),
            )
            endpoint("POST /", 1.0, clientTimeoutMs = 2_000.0) { call("fn", timeoutMs = 1_000.0) }
        }
        val s = sim(t, rps = 1.0)
        s.advance(20_000.0)
        val fn = s.service("fn")
        // about 20 visits of 100 ms each, plus some cold starts: a few dollars, far less than 20 s of a pod
        assertTrue(fn.cost > 1.0 && fn.cost < 8.0, "fn cost: ${fn.cost}")
    }

    @Test
    fun `with deadline propagation a slow station refuses calls it can't finish in time`() {
        val t = topology("shed") {
            ingress = "gw"
            service(ServiceSpec("gw", StationKind.COUNTER, 1, 50, 100, Latency(1.0, 1.0)))
            service(ServiceSpec("mid", StationKind.TICKET_RAIL, 1, 50, 100, Latency(1.0, 1.0)))
            service(ServiceSpec("slow", StationKind.GRILL, 1, 1, 100, Latency(400.0, 1_200.0)))
            endpoint("POST /", 1.0, clientTimeoutMs = 5_000.0) {
                call("mid", timeoutMs = 4_000.0) {
                    call("slow", timeoutMs = 900.0)
                }
            }
        }
        val on = sim(t, rps = 4.0, SimConfig(deadlinePropagation = true, circuitBreakersEnabled = false))
        on.advance(30_000.0)
        val slow = on.service("slow")
        assertTrue(slow.shedCalls > 10, "shed: ${slow.shedCalls}")
        assertTrue(slow.shedInVain in 1 until slow.shedCalls, "some would have made it: ${slow.shedInVain} of ${slow.shedCalls}")
        assertTrue(on.failuresByCode.containsKey(504))

        val off = sim(t, rps = 4.0, SimConfig(deadlinePropagation = false, circuitBreakersEnabled = false))
        off.advance(30_000.0)
        assertEquals(0L, off.service("slow").shedCalls)
        assertTrue(off.service("slow").wastedCalls > on.service("slow").wastedCalls, "but without it, more work is wasted")
    }
}
