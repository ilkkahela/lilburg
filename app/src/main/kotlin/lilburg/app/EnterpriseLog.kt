package lilburg.app

import com.badlogic.gdx.graphics.Color
import lilburg.app.gfx.Font
import lilburg.app.gfx.Gfx
import lilburg.app.gfx.Pal
import lilburg.sim.BreakerState
import lilburg.sim.Incident
import lilburg.sim.Job
import lilburg.sim.JobState
import lilburg.sim.Leg
import lilburg.sim.LogEntry
import lilburg.sim.MessageKind
import lilburg.sim.PARTIAL_AT
import lilburg.sim.Outcome
import lilburg.sim.Pod
import lilburg.sim.PodChange
import lilburg.sim.PodState
import lilburg.sim.Request
import lilburg.sim.Schemas
import lilburg.sim.Service
import lilburg.sim.Severity
import lilburg.sim.SimListener
import lilburg.sim.Simulation
import lilburg.sim.StationKind
import lilburg.sim.StreamMessage
import kotlin.math.abs

/** A pod's name, the same everywhere in the game: its service and a short hash. */
fun podLabel(pod: Pod): String = "${pod.service.name}-%04x".format((pod.id * 40503) and 0xffff)

/** What a dish is called at the pickup counter. */
fun dishName(sim: Simulation, leg: Leg): String = when (sim.stream(leg.stream).consumer.spec.kind) {
    StationKind.ASSEMBLY -> "burger"
    StationKind.FRYER -> "fries"
    StationKind.SODA -> "soda"
    else -> leg.stream.substringAfterLast('.')
}

/** What became of the customer whose message was dead-lettered. */
fun deadLetterFate(m: StreamMessage): Pair<String, Color> {
    val r = m.request
    val o = r.outcome
    return when {
        m.kind == MessageKind.REFUND -> "Refund lost: the customer is out of pocket" to Pal.RED
        m.cancelled -> "Order had already gone out without it" to Pal.GREY
        o == null -> "Customer still waiting at the pickup" to Pal.ORANGE
        o.code == 206 -> "Customer got the rest (206) and a refund" to Pal.ORANGE
        o.code == 203 -> "Served without it (203)" to Pal.ORANGE
        !o.ok -> "Order failed (${o.code})${if (r.trail?.compensated == true) ", refunded" else ""}" to Pal.RED
        else -> "Served anyway" to Pal.GREEN
    }
}

enum class LogLevel(val color: Color, val text: Color) {
    TRACE(Pal.GREY, Pal.GREY),
    DEBUG(Pal.BLUE, Pal.LAVENDER),
    INFO(Pal.GREEN, Pal.LIGHT),
    WARN(Pal.ORANGE, Pal.ORANGE),
    ERROR(Pal.RED, Pal.RED),
}

/** One line of the log; a stack trace is one line per frame ([frame]), right under the line that threw. */
class LogLine(
    val seq: Long,
    val at: Double,
    val level: LogLevel,
    private val pod: Pod?,
    /** For a line about a call: the pod is looked up when drawn, as a call gets its pod only just after it is logged. */
    private val job: Job?,
    val service: Service?,
    private val source: String,
    val thread: String,
    val logger: String,
    val text: String,
    val traceId: String?,
    val frame: Boolean,
) {
    val where: String get() = (pod ?: job?.pod)?.let(::podLabel) ?: source
}

/** Who writes a line: a pod (or a call's pod, once it has one), else a name; on which thread; about which customer. */
private class At(val pod: Pod?, val job: Job?, val service: Service?, val source: String, val thread: String, val req: Request? = null)

/** The code behind a station, for logger names and stack traces. [boom] is its favourite exception. */
private class Code(val pkg: String, val impl: String, val grpc: String, val boom: String)

/**
 * Lil'Burg Enterprise Logging™: every simulation event written up the way a typical enterprise Java shop logs it,
 * which is to say several times, at every layer, with the full stack trace each time. Also draws the log viewer
 * screen (E), with the dead-letter queues under the log tail. [focus] lines (the selected station) are highlighted.
 */
class EnterpriseLog(private val sim: Simulation) : SimListener {
    private val buf = ArrayDeque<LogLine>()
    private var seq = 0L
    var minLevel = LogLevel.TRACE

    /** The newest line on screen when scrolled back; -1 follows the tail. */
    private var anchor = -1L
    private var lastRows = 30

    // lines and bytes per simulated second, for the ingest meter
    private val secOf = LongArray(10) { -1 }
    private val secLines = LongArray(10)
    private val secBytes = LongArray(10)
    private val nextChatter = HashMap<Pod, Double>()

    // =========================================================================================
    // Writing lines
    // =========================================================================================

    private fun add(at: At, level: LogLevel, logger: String, text: String, frames: List<String> = emptyList()) {
        val trace = at.req?.let(::traceId)
        put(LogLine(seq++, sim.now, level, at.pod, at.job, at.service, at.source, at.thread, abbreviate(logger, 32), text, trace, false))
        for (f in frames) put(LogLine(seq++, sim.now, level, at.pod, at.job, at.service, at.source, at.thread, "", f, null, true))
    }

    private fun put(l: LogLine) {
        buf.addLast(l)
        if (buf.size > 5_000) buf.removeFirst()
        val sec = (sim.now / 1000).toLong()
        val i = (sec % 10).toInt()
        if (secOf[i] != sec) {
            secOf[i] = sec
            secLines[i] = 0
            secBytes[i] = 0
        }
        secLines[i]++
        secBytes[i] += 110L + l.text.length // the timestamp, pod, thread, logger and MDC columns, then the message
    }

    /** Lines and bytes per simulated second over the last ten seconds. */
    private fun rate(): Pair<Double, Double> {
        val now = (sim.now / 1000).toLong()
        var lines = 0L
        var bytes = 0L
        for (i in 0 until 10) if (secOf[i] in now - 9..now) {
            lines += secLines[i]
            bytes += secBytes[i]
        }
        val span = (now + 1).coerceIn(1, 10).toDouble()
        return lines / span to bytes / span
    }

    private val abbreviated = HashMap<String, String>()

    /** "com.lilburg.kitchen.grill.GrillServiceImpl" -> "c.l.k.grill.GrillServiceImpl", Spring Boot style. */
    private fun abbreviate(name: String, max: Int): String = abbreviated.getOrPut(name) { shorten(name, max) }

    private fun shorten(name: String, max: Int): String {
        if (name.length <= max) return name
        val parts = name.split('.').toMutableList()
        var i = 0
        while (parts.joinToString(".").length > max && i < parts.size - 1) {
            parts[i] = parts[i].take(1)
            i++
        }
        return parts.joinToString(".")
    }

    private fun traceId(r: Request): String =
        "%08x%08x%016x".format(Schemas.traceId(r), (r.id * 40503L) and 0xffffffffL, r.id * -7046029254386353131L)

    private fun spanId(j: Job): String = "%016x".format(j.id * -4658895280553007687L)

    private fun code(svc: Service): Code = when (svc.spec.kind) {
        StationKind.COUNTER -> Code("gateway", "OrderRoutingFilter", "GatewayHandler", "NullPointerException: Cannot invoke \"String.length()\" because \"header\" is null")
        StationKind.CARD_READER -> Code("identity", "AuthServiceImpl", "AuthGrpcService", "InvalidTokenException: JWT expired 3 seconds ago (clock skew?)")
        StationKind.TICKET_RAIL -> Code("orders", "OrderServiceImpl", "OrdersGrpcService", "OptimisticLockException: Row was updated or deleted by another transaction")
        StationKind.REGISTER -> Code("payments", "PaymentServiceImpl", "PaymentsGrpcService", "PaymentDeclinedException: Issuer declined (05 Do not honor)")
        StationKind.HEAT_LAMP -> Code("kitchen.cache", "PattyCacheService", "PattyCacheGrpcService", "SerializationException: Cached Patty has serialVersionUID 7, expected 8")
        StationKind.GRILL -> Code("kitchen.grill", "GrillServiceImpl", "GrillGrpcService", "PattyBurntException: Internal temperature 96°C exceeds 74°C")
        StationKind.FRYER -> Code("kitchen.fryer", "FryerServiceImpl", "FryerGrpcService", "OilTemperatureException: Oil at 212°C, expected 175°C")
        StationKind.SODA -> Code("kitchen.fountain", "FountainServiceImpl", "FountainGrpcService", "Co2PressureException: CO2 at 1.2 bar, need 2.5 bar")
        StationKind.FRIDGE -> Code("inventory", "StockRepository", "StockRepository", "PSQLException: ERROR: deadlock detected")
        StationKind.BANK -> Code("payments.bank", "MegaBankClient", "MegaBankClient", "HttpServerErrorException: 500 Internal Server Error")
        StationKind.ASSEMBLY -> Code("kitchen.assembly", "AssemblyServiceImpl", "AssemblyGrpcService", "BunNotFoundException: No BRIOCHE bun left on the rack")
        StationKind.BAGGING -> Code("fulfillment", "BaggingServiceImpl", "BaggingGrpcService", "BagCapacityExceededException: Order does not fit a size M bag")
        StationKind.COFFEE -> Code("kitchen.espresso", "EspressoServiceImpl", "EspressoGrpcService", "ChannelingException: Shot pulled in 9.1 s, expected 25-30 s")
        StationKind.HOUSEKEEPING -> Code("housekeeping", "ChoreListener", "ChoreListener", "MopNotFoundException: No mop in closet B")
        StationKind.RESTROOM -> Code("lavatory", "LavatoryHandler", "LavatoryHandler", "OutOfPaperException: Roll empty in stall 2")
    }

    private fun logger(svc: Service) = code(svc).let { "com.lilburg.${it.pkg}.${it.impl}" }
    private fun method(svc: Service) = svc.spec.api?.method ?: "Handle"
    private fun camel(s: String) = s.filter { it.isLetterOrDigit() }.replaceFirstChar { it.lowercase() }
    private fun appName(svc: Service) = svc.name.split('-').joinToString("") { p -> p.replaceFirstChar { it.uppercase() } } + "Application"
    private fun lineNo(svc: Service, k: Int) = 40 + abs((svc.name.hashCode() * 31 + k * 17) % 260)
    private fun ms(v: Double) = "${v.toLong().coerceAtLeast(0)} ms"
    private fun ip(r: Request) = "203.0.113.${(r.id * 37 % 254) + 1}"
    private fun agent(r: Request) = if (r.id % 3 == 0L) "LilBurgKiosk/3.1 (LilBurgOS)" else "LilBurgApp/4.2.1 (${if (r.id % 2 == 0L) "iOS 18.1" else "Android 15"})"

    private fun thread(svc: Service?, n: Long): String = when {
        svc == null -> "main"
        svc === sim.ingress -> "reactor-http-epoll-${n % 4 + 1}"
        svc.spec.serverless -> "fn-invoker-${n % 3 + 1}"
        svc.spec.crewOnly -> "nats-dispatch-${n % 2 + 1}"
        else -> "grpc-default-executor-${n % 16}"
    }

    /** The instance doing [job] (the callee). */
    private fun callee(job: Job) = At(
        null, job, job.service, job.service.name,
        if (job.message != null) "jetstream-pull-${job.id % 4 + 1}" else thread(job.service, job.id), job.request,
    )

    /** The instance waiting for [job] (the caller). */
    private fun caller(job: Job): At {
        val p = job.parent
        return At(p?.pod, null, p?.service, p?.service?.name ?: "edge", thread(p?.service, p?.id ?: job.id), job.request)
    }

    private fun on(svc: Service, thread: String = "main", pod: Pod? = null) = At(pod, null, svc, svc.name, thread)
    private fun infra(source: String, thread: String = "main") = At(null, null, null, source, thread)

    // =========================================================================================
    // Stack traces (logged in full by every layer they pass, naturally)
    // =========================================================================================

    private fun serverTrace(svc: Service, o: Outcome): List<String> {
        val c = code(svc)
        val fq = "com.lilburg.${c.pkg}"
        val m = camel(method(svc))
        val head = when (o.code) {
            500 -> "$fq.${c.boom}"
            507 -> "java.io.IOException: No space left on device"
            504 -> "com.lilburg.common.grpc.DownstreamTimeoutException: A downstream call exceeded its deadline"
            else -> "com.lilburg.common.grpc.DownstreamException: Downstream failed with ${o.code} ${o.reason}"
        }
        val frames = if (o.code == 507) {
            listOf(
                "    at java.base/sun.nio.ch.FileDispatcherImpl.write0(Native Method)",
                "    at ch.qos.logback.core.FileAppender.writeOut(FileAppender.java:279)",
                "    at ch.qos.logback.core.OutputStreamAppender.subAppend(OutputStreamAppender.java:228)",
                "    at $fq.${c.impl}.$m(${c.impl}.java:${lineNo(svc, 1)})",
            )
        } else {
            listOf(
                "    at $fq.${c.impl}.$m(${c.impl}.java:${lineNo(svc, 1)})",
                "    at $fq.${c.impl}\$\$SpringCGLIB\$\$0.$m(<generated>)",
                "    at org.springframework.aop.framework.CglibAopProxy\$DynamicAdvisedInterceptor.intercept(CglibAopProxy.java:713)",
                "    at $fq.grpc.${c.grpc}.$m(${c.grpc}.java:${lineNo(svc, 2)})",
                "    at io.grpc.stub.ServerCalls\$UnaryServerCallHandler\$UnaryServerCallListener.onHalfClose(ServerCalls.java:182)",
            )
        }
        val cause = when (o.code) {
            504 -> listOf("Caused by: io.grpc.StatusRuntimeException: DEADLINE_EXCEEDED: context timed out", "    ... ${22 + svc.name.length} more")
            502, 503 -> listOf("Caused by: io.grpc.StatusRuntimeException: UNAVAILABLE: io exception", "    ... ${22 + svc.name.length} more")
            else -> emptyList()
        }
        return listOf(head) + frames + "    ... ${38 + svc.name.length} common frames omitted" + cause
    }

    /** What the caller of [job] sees when it fails with [o], in the caller's own words (and frames). */
    private fun clientTrace(job: Job, o: Outcome): List<String> {
        val svc = job.service
        val parent = job.parent?.service
        val pc = parent?.let(::code)
        val callerFrame = if (pc != null && parent != null) "    at com.lilburg.${pc.pkg}.${pc.impl}.${camel(method(parent))}(${pc.impl}.java:${lineNo(parent, 3)})" else null
        val host = "${svc.name}.lilburg.svc.cluster.local"
        val out = ArrayList<String>()
        fun causedBy(vararg lines: String) {
            out += "Caused by: ${lines[0]}"
            for (l in lines.drop(1)) out += "    at $l"
            out += "    ... ${12 + lines.size} more"
        }
        when {
            svc.spec.kind == StationKind.FRIDGE -> {
                out += when (o.code) {
                    503, 504 -> "org.springframework.jdbc.CannotGetJdbcConnectionException: Failed to obtain JDBC Connection"
                    507 -> "org.springframework.dao.DataAccessResourceFailureException: could not extend file \"base/16384/2619\": No space left on device"
                    525 -> "org.springframework.jdbc.CannotGetJdbcConnectionException: Failed to obtain JDBC Connection: SSL error"
                    else -> "org.springframework.dao.CannotAcquireLockException: could not execute statement [ERROR: deadlock detected]"
                }
                out += "    at org.springframework.jdbc.datasource.DataSourceUtils.getConnection(DataSourceUtils.java:84)"
                out += "    at org.hibernate.engine.jdbc.internal.JdbcCoordinatorImpl.executeBatch(JdbcCoordinatorImpl.java:187)"
                callerFrame?.let { out += it }
                if (o.code == 503 || o.code == 504) {
                    causedBy(
                        "java.sql.SQLTransientConnectionException: HikariPool-1 - Connection is not available, request timed out after 30000ms (total=10, active=10, idle=0, waiting=${svc.queue.size})",
                        "com.zaxxer.hikari.pool.HikariPool.createTimeoutException(HikariPool.java:686)",
                    )
                }
            }
            svc.spec.external -> {
                out += when (o.code) {
                    504 -> "org.springframework.web.client.ResourceAccessException: I/O error on POST request for \"https://api.megabank.example/v2/authorizations\": Read timed out"
                    525 -> "org.springframework.web.client.ResourceAccessException: I/O error on POST request: PKIX path validation failed"
                    else -> "org.springframework.web.client.HttpServerErrorException\$ServiceUnavailable: ${o.code} ${o.reason}: \"{\"error\":\"upstream_failure\",\"retry_after\":30}\""
                }
                out += "    at org.springframework.web.client.DefaultResponseErrorHandler.handleError(DefaultResponseErrorHandler.java:168)"
                out += "    at org.springframework.web.client.RestClient\$DefaultResponseSpec.toEntity(RestClient.java:782)"
                callerFrame?.let { out += it }
            }
            else -> {
                val stub = code(svc).grpc.removeSuffix("GrpcService").ifEmpty { "Service" }
                out += "io.grpc.StatusRuntimeException: " + when {
                    o.code == 500 -> "INTERNAL: ${code(svc).boom}"
                    o.code == 507 -> "INTERNAL: java.io.IOException: No space left on device"
                    o.reason == "Queue full" -> "RESOURCE_EXHAUSTED: Server queue full (${svc.spec.queueCapacity} calls waiting)"
                    o.code == 502 -> "UNAVAILABLE: Network closed for unknown reason"
                    o.code == 503 || o.code == 525 -> "UNAVAILABLE: io exception"
                    o.code == 504 -> "DEADLINE_EXCEEDED: deadline exceeded after ${"%.9f".format(job.call.timeoutMs / 1000)}s. [remote_addr=$host/10.42.${svc.name.length}.${job.id % 200 + 10}:9090]"
                    else -> "UNKNOWN: ${o.reason}"
                }
                out += "    at io.grpc.stub.ClientCalls.toStatusRuntimeException(ClientCalls.java:268)"
                out += "    at io.grpc.stub.ClientCalls.getUnchecked(ClientCalls.java:249)"
                out += "    at io.grpc.stub.ClientCalls.blockingUnaryCall(ClientCalls.java:167)"
                out += "    at com.lilburg.${code(svc).pkg}.v1.${stub}Grpc\$${stub}BlockingStub.${camel(method(svc))}(${stub}Grpc.java:311)"
                callerFrame?.let { out += it }
                when {
                    o.code == 525 -> {
                        causedBy(
                            "javax.net.ssl.SSLHandshakeException: PKIX path validation failed: java.security.cert.CertPathValidatorException: validity check failed",
                            "java.base/sun.security.ssl.Alert.createSSLException(Alert.java:130)",
                        )
                        causedBy("java.security.cert.CertificateExpiredException: NotAfter: Sun Nov 29 23:59:59 UTC 2026", "java.base/sun.security.x509.CertificateValidity.valid(CertificateValidity.java:182)")
                    }
                    o.reason == "Conn refused" -> {
                        causedBy("io.netty.channel.AbstractChannel\$AnnotatedConnectException: Connection refused: $host/10.42.3.17:9090")
                        causedBy("java.net.ConnectException: Connection refused", "java.base/sun.nio.ch.Net.pollConnect(Native Method)")
                    }
                }
            }
        }
        out += "    ... ${50 + (parent?.name?.length ?: 0)} common frames omitted"
        return out
    }

    // =========================================================================================
    // The simulation, as the logs see it
    // =========================================================================================

    override fun onRequestArrived(request: Request) {
        add(infra("edge-lb-0", "epoll-1"), LogLevel.TRACE, "io.netty.handler.ssl.SslHandler", "TLSv1.3 handshake with ${ip(request)}:${40_000 + request.id % 20_000} completed (TLS_AES_128_GCM_SHA256)")
    }

    override fun onCall(from: Service?, job: Job) {
        val r = job.request
        val svc = job.service
        val m = job.message
        when {
            m != null -> {
                val at = callee(job)
                add(at, LogLevel.DEBUG, "io.nats.client.impl.NatsJetStreamPullSubscription", "Pulled ${m.stream.name} seq=${m.id} (delivery ${m.deliveries}/${m.stream.spec.maxDeliver}, lag=${m.stream.lag})")
                add(at, if (m.deliveries > 1) LogLevel.WARN else LogLevel.INFO, logger(svc), "Processing ${m.stream.spec.api?.request?.name ?: "message"} for ORD-${r.id}" + if (m.deliveries > 1) " (redelivery ${m.deliveries})" else "")
            }
            from == null -> {
                val at = callee(job)
                add(at, LogLevel.INFO, "com.lilburg.gateway.filter.AccessLogFilter", "Incoming request ${r.endpoint.name} from ${ip(r)} (${agent(r)})")
                add(at, LogLevel.DEBUG, "org.springframework.cloud.gateway.handler.RoutePredicateHandlerMapping", "Route matched: ${r.endpoint.name.substringAfter(' ').trim('/').replace('/', '-')}-route")
                add(
                    at, LogLevel.TRACE, "com.lilburg.gateway.filter.HeaderLoggingFilter",
                    "Request headers: {host=api.lilburg.example, content-type=application/json, authorization=Bearer eyJhbGciOiJSUzI1NiJ9.****, " +
                        "x-request-id=${"%08x".format(r.id * 2654435761L and 0xffffffffL)}, traceparent=00-${traceId(r)}-${spanId(job)}-01, user-agent=${agent(r)}}",
                )
            }
            job.async -> {
                val event = if (from?.spec?.kind == StationKind.RESTROOM) "CLEAN_STALL" else "BUS_TABLE"
                add(caller(job), LogLevel.DEBUG, "io.nats.client.impl.NatsConnection", "PUB chores.${event.lowercase()} 212 bytes (at most once: no ack, no retry)")
                add(callee(job), LogLevel.INFO, logger(svc), "Received $event for ORD-${r.id}; queued for the floor crew")
            }
            job.call.dedupe -> {
                val at = caller(job)
                val m = job.parent?.message
                add(at, LogLevel.DEBUG, "org.hibernate.SQL", "insert into processed_messages (consumer,msg_id,processed_at) values (?,?,now()) on conflict do nothing")
                add(at, LogLevel.TRACE, "org.hibernate.orm.jdbc.bind", "binding parameter (2:VARCHAR) <- [${m?.stream?.name}:${m?.id}]")
            }
            svc.spec.kind == StationKind.FRIDGE -> {
                val at = caller(job)
                val sql = if (from?.spec?.kind == StationKind.TICKET_RAIL) {
                    listOf("insert into orders (created_at,customer_ref,status,total_cents,version,id) values (?,?,?,?,?,?)")
                } else {
                    listOf(
                        "select s1_0.sku,s1_0.qty,s1_0.version from stock s1_0 where s1_0.sku=? for update",
                        "update stock set qty=?,version=? where sku=? and version=?",
                    )
                }
                for (s in sql) add(at, LogLevel.DEBUG, "org.hibernate.SQL", s)
                add(at, LogLevel.TRACE, "org.hibernate.orm.jdbc.bind", "binding parameter (1:VARCHAR) <- [${if (sql.size == 1) "ORD-${r.id}" else "PATTY-BEEF-120G"}]")
            }
            svc.spec.external -> {
                val at = caller(job)
                add(at, LogLevel.DEBUG, "org.springframework.web.client.RestClient", "HTTP POST https://api.megabank.example/v2/authorizations")
                add(at, LogLevel.TRACE, "org.springframework.web.client.RestClient", "Writing [AuthorizationRequest{amount=${8 + r.id % 9}.90, currency=EUR, token=tok_****4242, orderRef=ORD-${r.id}}] as \"application/json\"")
            }
            else -> {
                val ca = caller(job)
                if (job.attempt > 0) {
                    add(ca, LogLevel.WARN, "io.grpc.internal.RetriableStream", "Retrying ${svc.name}/${method(svc)} for ORD-${r.id} (attempt ${job.attempt + 1} of ${job.call.retries + 1})")
                }
                add(ca, LogLevel.DEBUG, "io.grpc.ClientCall", "--> ${svc.name}/${method(svc)} deadline=${job.call.timeoutMs.toLong()}ms")
                val c = code(svc)
                add(callee(job), LogLevel.TRACE, "com.lilburg.common.aop.TracingAspect", ">>> ${c.impl}.${camel(method(svc))}(${svc.spec.api?.request?.name ?: "Request"}{orderId=ORD-${r.id}})")
            }
        }
    }

    override fun onCallReturned(job: Job, outcome: Outcome) {
        val r = job.request
        val svc = job.service
        val took = ms(job.finishedAt - job.createdAt)
        val m = job.message
        if (m != null) {
            val at = callee(job)
            if (outcome.ok) {
                add(at, LogLevel.INFO, logger(svc), "Processed ${m.stream.spec.api?.request?.name ?: "message"} for ORD-${r.id} in $took" + if (m.kind == MessageKind.JOIN) ": order No.${r.id % 100} bagged and on the pickup shelf" else "")
            } else {
                val last = m.deliveries >= m.stream.spec.maxDeliver
                add(
                    at, LogLevel.ERROR, "com.lilburg.common.messaging.ConsumerErrorHandler",
                    "Error processing ${m.stream.name} seq=${m.id} (ORD-${r.id}), delivery ${m.deliveries}/${m.stream.spec.maxDeliver}: ${if (last) "giving up" else "NAK, the broker will redeliver"}",
                    serverTrace(svc, outcome),
                )
            }
            return
        }
        if (job.async) {
            if (outcome.ok) add(callee(job), LogLevel.INFO, logger(svc), "Chore done for ORD-${r.id} in $took")
            return
        }
        if (job.parent == null) {
            // the counter answers the customer: an access log line, Apache style, as is tradition
            val code = if (outcome.ok && r.trail != null) 202 else if (outcome.ok && r.degraded) 203 else outcome.code
            val level = if (code >= 500) LogLevel.ERROR else if (code >= 400) LogLevel.WARN else LogLevel.INFO
            add(callee(job), level, "com.lilburg.gateway.filter.AccessLogFilter", "${ip(r)} - - \"${r.endpoint.name} HTTP/2.0\" $code ${180 + r.id % 400} $took \"${agent(r)}\"")
            return
        }
        val plain = svc.spec.kind != StationKind.FRIDGE && !svc.spec.external
        if (outcome.ok) {
            if (plain) {
                val c = code(svc)
                add(callee(job), LogLevel.INFO, logger(svc), "${method(svc)} done for ORD-${r.id} in $took")
                add(callee(job), LogLevel.TRACE, "com.lilburg.common.aop.TracingAspect", "<<< ${c.impl}.${camel(method(svc))}() returned ${svc.spec.api?.response?.name ?: "Response"}{orderId=ORD-${r.id}} in $took")
            }
            if (job.abandoned) {
                add(callee(job), LogLevel.WARN, logger(svc), "The caller of ${method(svc)} for ORD-${r.id} had already given up: response discarded, $took of work wasted")
            } else {
                add(caller(job), LogLevel.DEBUG, if (svc.spec.external) "org.springframework.web.client.RestClient" else "io.grpc.ClientCall", "<-- OK ${svc.name}/${method(svc)} ($took)")
            }
            return
        }
        // log and rethrow: the server logs it, then the client logs it again
        if (outcome.reason == Outcome.TOO_LATE) {
            val left = (sim.deadlineOf(job) - sim.now).toLong().coerceAtLeast(0)
            add(
                on(svc, thread(svc, job.id)), LogLevel.WARN, "com.lilburg.common.grpc.DeadlineGuard",
                "Rejecting ${method(svc)} for ORD-${r.id}: $left ms left on the propagated deadline, calls take ~${svc.workEstimateMs.toLong()} ms lately",
            )
        } else if (plain && job.pod != null) {
            add(callee(job), LogLevel.ERROR, logger(svc), "${method(svc)} failed for ORD-${r.id}", serverTrace(svc, outcome))
        } else if (outcome.reason == "Queue full") {
            add(
                on(svc, "grpc-nio-boss-1"), LogLevel.WARN, "io.grpc.netty.NettyServerHandler",
                "java.util.concurrent.RejectedExecutionException: Task rejected from ThreadPoolExecutor[Running, pool size = ${svc.capacity}, active threads = ${svc.inFlight}, queued tasks = ${svc.queue.size}]",
            )
        }
        if (!job.abandoned) {
            add(caller(job), if (outcome.code == 500) LogLevel.ERROR else LogLevel.WARN, "com.lilburg.common.grpc.ClientErrorInterceptor", "Call to ${svc.name}/${method(svc)} failed for ORD-${r.id}: ${outcome.code} ${outcome.reason}", clientTrace(job, outcome))
        }
    }

    override fun onTimeout(job: Job) {
        val svc = job.service
        val r = job.request
        val lost = job.outcome?.reason == "NXDOMAIN"
        val still = job.pod?.takeIf { job.state != JobState.DONE }?.let { " (${podLabel(it)} is still working on it: wasted work)" } ?: ""
        val frames = if (lost) {
            listOf(
                "java.net.UnknownHostException: ${svc.name}.lilburg.svc.cluster.local: Temporary failure in name resolution",
                "    at java.base/java.net.Inet6AddressImpl.lookupAllHostAddr(Native Method)",
                "    at io.grpc.internal.DnsNameResolver.resolveAddresses(DnsNameResolver.java:223)",
                "    ... 31 more",
            )
        } else {
            clientTrace(job, Outcome.timeout())
        }
        add(caller(job), LogLevel.WARN, "com.lilburg.common.grpc.DeadlineInterceptor", "${svc.name}/${method(svc)} for ORD-${r.id} timed out after ${job.call.timeoutMs.toLong()} ms$still", frames)
    }

    override fun onShortCircuit(from: Service?, to: Service, caller: Job?) {
        val pod = from?.pods?.filter { it.state == PodState.READY }?.let { if (it.isEmpty()) null else it[(seq % it.size).toInt()] }
        val at = if (from != null) on(from, thread(from, seq), pod) else infra("edge")
        add(at, LogLevel.WARN, "io.github.resilience4j.circuitbreaker.CallNotPermittedException", "CircuitBreaker '${to.name}' is OPEN and does not permit further calls")
    }

    override fun onBulkheadFull(caller: Job, to: Service) {
        val at = on(caller.service, thread(caller.service, seq), caller.pod)
        add(at, LogLevel.WARN, "io.github.resilience4j.bulkhead.BulkheadFullException", "Bulkhead '${to.name}' is full and does not permit further calls")
    }

    override fun onAccepted(request: Request) {
        val trail = request.trail ?: return
        val at = At(trail.ownerPod, null, trail.owner, trail.owner.name, thread(trail.owner, request.id), request)
        add(at, LogLevel.INFO, logger(trail.owner), "Order ORD-${request.id} accepted: PAID -> IN_KITCHEN, orderNo=${request.id % 100}, ${trail.order.legs.size} kitchen ticket${if (trail.order.legs.size == 1) "" else "s"} via the transactional outbox")
    }

    override fun onRequestFinished(request: Request) {
        val o = request.outcome ?: return
        val r = request
        if (o.code == 429) {
            add(on(sim.ingress, "reactor-http-epoll-1"), LogLevel.WARN, "com.lilburg.gateway.ratelimit.TokenBucketFilter", "Rate limit exceeded for ${ip(r)}: 429 Too Many Requests (${sim.config.rateLimitRps} rps, bucket empty)")
            return
        }
        val trail = r.trail ?: return
        val at = At(trail.ownerPod, null, trail.owner, trail.owner.name, "saga-timer-1", r)
        val l = logger(trail.owner)
        when {
            o.code == 206 -> add(at, LogLevel.WARN, l, "ORD-${r.id} completed PARTIALLY (206): went out without ${trail.missing.joinToString { dishName(sim, it) }}; refunding the difference")
            o.ok -> add(at, LogLevel.INFO, l, "ORD-${r.id} (No.${r.id % 100}) picked up, ${o.code} after ${ms(r.latencyMs)} end to end")
            o.reason == "Gave up waiting" -> add(at, LogLevel.WARN, l, "Customer of ORD-${r.id} (No.${r.id % 100}) gave up after ${ms(r.latencyMs)}: order CANCELLED, compensating")
            else -> add(at, LogLevel.ERROR, l, "ORD-${r.id} FAILED: ${o.code} ${o.reason}; compensating")
        }
    }

    override fun onStreamPublished(message: StreamMessage) {
        val svc = message.publisher
        val at = At(message.publisherPod, null, svc, svc?.name ?: "nats-0", "outbox-relay-1", message.request)
        val r = message.request
        val name = message.stream.spec.api?.request?.name ?: "message"
        when (message.kind) {
            MessageKind.REFUND -> add(at, LogLevel.WARN, "com.lilburg.orders.saga.OrderSaga", "Compensating ORD-${r.id}: publishing $name")
            MessageKind.JOIN -> {
                val missing = r.trail?.missing.orEmpty()
                add(
                    at, if (r.trail?.partial == true) LogLevel.WARN else LogLevel.INFO, "com.lilburg.kitchen.pass.OrderAggregator",
                    when {
                        missing.isEmpty() -> "All dishes for ORD-${r.id} are in: off to the pass"
                        r.trail?.messages?.any { it.kind == MessageKind.LEG && it.cancelled } == true ->
                            "ORD-${r.id} goes to the pass WITHOUT ${missing.joinToString { dishName(sim, it) }} (completion timeout: ${(PARTIAL_AT * 100).toInt()}% of the customer's patience used)"
                        else -> "ORD-${r.id} goes to the pass WITHOUT ${missing.joinToString { dishName(sim, it) }} (dead-lettered: will never arrive)"
                    },
                )
            }
            MessageKind.LEG -> Unit
        }
        add(at, LogLevel.DEBUG, "io.nats.client.impl.NatsJetStream", "PUB ${message.stream.name} [Nats-Msg-Id=ORD-${r.id}-${message.kind.name.lowercase()}] ${260 + message.id % 90} bytes -> PubAck{seq=${message.id}, duplicate=false}")
    }

    override fun onRedelivery(message: StreamMessage, reason: String) {
        add(infra("nats-0", "jetstream"), LogLevel.WARN, "nats-server", "[WRN] Consumer ${message.stream.consumer.name} on ${message.stream.name}: redelivering seq ${message.id} (ORD-${message.request.id}): $reason")
    }

    override fun onMessageAcked(message: StreamMessage, job: Job?) {
        val svc = message.stream.consumer
        if (job == null) {
            val why = if (message.cancelled) "the order already went out without it" else "the customer is gone (deadline exceeded)"
            add(on(svc, "jetstream-pull-1"), LogLevel.INFO, logger(svc), "Dropping ${message.stream.name} seq=${message.id} (ORD-${message.request.id}) unprocessed: $why")
            return
        }
        add(callee(job), LogLevel.DEBUG, "io.nats.client.impl.NatsJetStreamMessage", "+ACK ${message.stream.name} seq=${message.id} (ORD-${message.request.id}) after ${message.deliveries} deliver${if (message.deliveries == 1) "y" else "ies"}")
    }

    override fun onDuplicate(message: StreamMessage, job: Job, deduped: Boolean) {
        val r = message.request
        if (deduped) {
            add(callee(job), LogLevel.INFO, "com.lilburg.common.messaging.IdempotencyFilter", "Idempotency key ORD-${r.id}:${message.stream.name} already processed: skipping side effects")
        } else {
            add(callee(job), LogLevel.WARN, logger(job.service), "Processed ORD-${r.id} on ${message.stream.name} AGAIN (delivery ${message.deliveries})" + if (message.kind == MessageKind.REFUND) ": refund paid twice" else "")
        }
    }

    override fun onDeadLetter(message: StreamMessage) {
        val r = message.request
        add(
            infra("nats-0", "jetstream"), LogLevel.ERROR, "nats-server",
            "[ERR] ${message.stream.name} seq ${message.id} (ORD-${r.id}) exceeded max deliveries (${message.stream.spec.maxDeliver}): moved to \$JS.DLQ.${message.stream.name}. Last error: ${message.deadReason}",
        )
        add(
            on(message.stream.consumer, "jetstream-pull-1", message.deliveryJobs.lastOrNull()?.pod), LogLevel.ERROR, "com.lilburg.common.messaging.DeadLetterHandler",
            "Dead-lettered ORD-${r.id}: manual intervention required (ticket INC-${4000 + message.id % 6000} auto-created, assigned to: nobody)",
        )
    }

    override fun onRedrive(message: StreamMessage) {
        val r = message.request
        add(
            infra("nats-0", "jetstream"), LogLevel.WARN, "nats-server",
            "[WRN] Operator redrive: \$JS.DLQ.${message.stream.name} ORD-${r.id} back onto ${message.stream.name} (redrive ${message.redrives}, last error: ${message.lastDeadReason})",
        )
        if (message.stale) {
            add(
                on(message.stream.consumer, "jetstream-pull-1"), LogLevel.WARN, "com.lilburg.common.messaging.DeadLetterHandler",
                "Redriven ORD-${r.id} is for an order that is already over: whoever makes it now is wasting their time",
            )
        }
    }

    override fun onPodChange(service: Service, pod: Pod, change: PodChange) {
        val at = At(pod, null, service, service.name, "main")
        val kubelet = At(pod, null, service, service.name, "kubelet")
        val name = podLabel(pod)
        if (service.spec.serverless) {
            when (change) {
                PodChange.ADDED -> add(at, LogLevel.INFO, "fn-runtime", "INIT_START Runtime: java21, cold start (${service.spec.coldStartMs.toLong()} ms)")
                PodChange.READY -> add(at, LogLevel.INFO, "fn-runtime", "INIT_REPORT Init Duration: ${service.spec.coldStartMs.toLong()} ms. Ready for invocations")
                PodChange.REMOVED -> add(at, LogLevel.INFO, "fn-runtime", "SHUTDOWN idle instance (billing stopped)")
                else -> add(at, LogLevel.WARN, "fn-runtime", "Instance ${change.name.lowercase()}")
            }
            return
        }
        when (change) {
            PodChange.ADDED -> {
                add(kubelet, LogLevel.INFO, "kubelet", if (pod.crew != null) "Floor crew member ${pod.crew!!.id} switching role to ${service.name}" else "Pulling image \"registry.lilburg.example/${service.name}:4.2.1\"")
                add(kubelet, LogLevel.INFO, "kubelet", "Started container ${service.name} in pod $name")
            }
            PodChange.READY -> {
                val boot = service.spec.coldStartMs / 1000
                add(at, LogLevel.INFO, "com.lilburg.${code(service).pkg}.${appName(service)}", "Starting ${appName(service)} v4.2.1 using Java 21.0.5 with PID 1 (/app/app.jar started by spring in /app)")
                add(at, LogLevel.INFO, "com.lilburg.${code(service).pkg}.${appName(service)}", "The following 3 profiles are active: \"prod\", \"k8s\", \"verbose-logging\"")
                add(at, LogLevel.INFO, "net.devh.boot.grpc.server.serverfactory.GrpcServerLifecycle", "gRPC Server started, listening on address: *, port: 9090")
                add(at, LogLevel.INFO, "org.springframework.boot.actuate.endpoint.web.EndpointLinksResolver", "Exposing 15 endpoints beneath base path '/actuator'")
                add(at, LogLevel.INFO, "com.lilburg.${code(service).pkg}.${appName(service)}", "Started ${appName(service)} in ${"%.3f".format(boot)} seconds (process running for ${"%.3f".format(boot + 0.8)})")
            }
            PodChange.DRAINING -> add(at, LogLevel.INFO, "org.springframework.boot.web.embedded.netty.GracefulShutdown", "Commencing graceful shutdown. Waiting for active requests to complete")
            PodChange.REMOVED -> add(kubelet, LogLevel.INFO, "kubelet", "Killing container ${service.name} in pod $name with grace period 30s")
            PodChange.CRASHED -> {
                val why = pod.lastCrash ?: "Error"
                val oom = why.contains("OOM")
                add(kubelet, LogLevel.ERROR, "kubelet", "Container ${service.name} in pod $name terminated: $why (exit code ${if (oom) 137 else 143})")
                if (oom) {
                    add(
                        at, LogLevel.ERROR, "org.springframework.boot.SpringApplication", "Uncaught exception in thread \"grpc-default-executor-3\"",
                        listOf(
                            "java.lang.OutOfMemoryError: Java heap space",
                            "    at java.base/java.util.Arrays.copyOf(Arrays.java:3537)",
                            "    at com.lilburg.${code(service).pkg}.cache.EverythingCache.put(EverythingCache.java:42)",
                        ),
                    )
                }
            }
            PodChange.RESTARTING -> add(kubelet, LogLevel.WARN, "kubelet", "Back-off restarting failed container ${service.name} in pod $name (restart ${pod.restarts})")
        }
    }

    override fun onBreaker(service: Service, state: BreakerState) {
        val level = if (state == BreakerState.OPEN) LogLevel.ERROR else LogLevel.WARN
        add(on(service, "resilience4j-1"), level, "io.github.resilience4j.circuitbreaker.internal.CircuitBreakerStateMachine", "CircuitBreaker '${service.name}' changed state to $state")
    }

    override fun onIncident(service: Service, incident: Incident?) {
        val n = service.name
        if (incident == null) {
            add(infra("alertmanager-0", "dispatcher"), LogLevel.INFO, "alertmanager", "[RESOLVED] $n")
            return
        }
        add(infra("alertmanager-0", "dispatcher"), LogLevel.ERROR, "alertmanager", "[FIRING:1] $n ${incident.label} (severity=critical, runbook=https://wiki.lilburg.example/runbooks/${incident.name.lowercase()}, last edited 2019)")
        val at = on(service)
        when (incident) {
            Incident.POOL_LEAK -> add(
                on(service, "HikariPool-1 housekeeper"), LogLevel.WARN, "com.zaxxer.hikari.pool.ProxyLeakTask",
                "Connection leak detection triggered for org.postgresql.jdbc.PgConnection@3f2a1b9c on thread grpc-default-executor-7, stack trace follows",
                listOf("java.lang.Exception: Apparent connection leak detected", "    at com.lilburg.${code(service).pkg}.${code(service).impl}.${camel(method(service))}(${code(service).impl}.java:${lineNo(service, 4)})"),
            )
            Incident.THROTTLED -> add(at, LogLevel.WARN, "com.lilburg.common.metrics.CpuThrottleWatcher", "CPU throttled in 78% of CFS periods (quota 500m): everything is 5x slower")
            Incident.BAD_DEPLOY -> add(infra("argocd-server-0"), LogLevel.INFO, "argocd", "Sync succeeded: $n 4.2.1 -> 4.2.2-hotfix-FINAL-v2 (commit 'small fix, no need to test')")
            Incident.DNS -> add(infra("coredns-0"), LogLevel.ERROR, "coredns", "[ERROR] plugin/errors: 2 $n.lilburg.svc.cluster.local. A: read udp 10.42.0.12:41234->10.43.0.10:53: i/o timeout")
            Incident.CERT_EXPIRED -> add(infra("cert-manager-0"), LogLevel.ERROR, "cert-manager", "Certificate $n-tls expired at 2026-11-29T23:59:59Z: renewal failed (the reminder email went to someone who left)")
            Incident.DISK_FULL -> add(on(service, "kubelet"), LogLevel.ERROR, "kubelet", "Disk pressure on $n: ephemeral-storage 40Gi of 40Gi used (39.8Gi of it DEBUG logs)")
            Incident.POWER_OUTAGE -> add(infra("node-controller"), LogLevel.ERROR, "node-controller", "Node lilburg-node-${service.name.length % 5 + 1} status is now: NodeNotReady")
            Incident.GC_PAUSE -> add(at, LogLevel.WARN, "gc", "[gc] Heap at 97% after full GC: 2047M->2041M(2048M)")
            Incident.CRASHLOOP -> add(at, LogLevel.WARN, "com.lilburg.common.cache.EverythingCache", "Cache size 1,048,576 entries and growing (no eviction configured)")
        }
    }

    override fun onLog(entry: LogEntry) {
        val level = when (entry.severity) {
            Severity.INFO, Severity.GOOD -> LogLevel.INFO
            Severity.WARN -> LogLevel.WARN
            Severity.BAD -> LogLevel.ERROR
        }
        add(infra("shift-supervisor", "main"), level, "com.lilburg.ops.ShiftSupervisor", entry.message)
    }

    /** Background chatter: health checks, pool stats, metrics, GC. Every pod, every few seconds, forever. */
    fun tick() {
        val now = sim.now
        for (svc in sim.services) {
            if (svc.spec.external) continue
            for (pod in svc.pods) {
                if (pod.state == PodState.GONE) continue
                val next = nextChatter.getOrPut(pod) { now + 500.0 + (pod.id * 977 % 4_000) }
                if (now < next) continue
                nextChatter[pod] = now + 4_000.0
                chatter(svc, pod)
            }
        }
        if (nextChatter.size > 200) nextChatter.keys.removeIf { it.state == PodState.GONE }
        if (now >= nextFinops) {
            nextFinops = now + 30_000.0
            finops()
        }
    }

    private var nextFinops = 30_000.0

    /** Every 30 s the FinOps bot posts the bill, and nags about whatever looks over-provisioned. */
    private fun finops() {
        val at = infra("finops-bot", "cron")
        val month = sim.billPerHour * 24 * 30
        val top = sim.services.maxByOrNull { it.cost }
        add(
            at, LogLevel.INFO, "finops-bot",
            "Spend so far \$%.2f, burning \$%.2f/hr: on track for \$%,.0f this month. Biggest line item: %s (\$%.2f). Revenue \$%.2f/hr, profit \$%.2f/hr".format(
                sim.bill, sim.billPerHour, month, top?.name ?: "-", top?.cost ?: 0.0, sim.revenuePerHour, sim.profitPerHour,
            ),
        )
        val p = sim.topology.pricing
        for (svc in sim.services) {
            val scale = svc.spec.autoscale ?: continue
            if (svc.spec.external || svc.spec.serverless) continue
            val pods = svc.pods.count { it.crew == null && it.state == PodState.READY }
            if (pods > scale.minPods && svc.cpuUtil < 0.1) {
                val save = (pods - scale.minPods) * p.podPerHour * svc.spec.costFactor
                add(
                    at, LogLevel.WARN, "finops-bot",
                    "Rightsizing: ${svc.name} runs $pods pods at ${(svc.cpuUtil * 100).toInt()}%% CPU. Going down to ${scale.minPods} saves \$%.2f/hr".format(save),
                )
            }
        }
        val bank = sim.services.firstOrNull { it.spec.external }
        if (bank != null && bank.billedCalls > 0 && sim.totalRetries > 0) {
            add(at, LogLevel.INFO, "finops-bot", "${bank.name}: ${bank.billedCalls} calls billed at \$%.2f each (retries are billed too)".format(p.perExternalCall))
        }
    }

    private fun chatter(svc: Service, pod: Pod) {
        val mgmt = At(pod, null, svc, svc.name, "http-nio-8081-exec-${pod.id % 8 + 1}")
        if (pod.state == PodState.READY) {
            val up = svc.incident == null
            add(
                mgmt, if (up) LogLevel.DEBUG else LogLevel.WARN, "org.springframework.boot.actuate.health.HealthEndpointWebExtension",
                "GET /actuator/health/readiness ${if (up) "200 {\"status\":\"UP\"}" else "503 {\"status\":\"DOWN\",\"details\":\"${svc.incident?.label}\"}"} (kube-probe/1.31)",
            )
        }
        add(mgmt, LogLevel.TRACE, "io.micrometer.core.instrument.push.PushMeterRegistry", "Publishing ${1_100 + pod.id * 7 % 400} meters to otel-collector:4317")
        val usesDb = svc.spec.kind == StationKind.TICKET_RAIL || svc.spec.kind == StationKind.GRILL
        if (usesDb) {
            val db = sim.services.firstOrNull { it.spec.kind == StationKind.FRIDGE }
            val active = (db?.inFlight ?: 0).coerceAtMost(10)
            add(
                At(pod, null, svc, svc.name, "HikariPool-1 housekeeper"), LogLevel.DEBUG, "com.zaxxer.hikari.pool.HikariPool",
                "HikariPool-1 - Pool stats (total=10, active=$active, idle=${10 - active}, waiting=${db?.queue?.size ?: 0})",
            )
        }
        if (svc.spec.kind == StationKind.FRIDGE) {
            add(mgmt, LogLevel.INFO, "postgres", "LOG:  checkpoint complete: wrote ${200 + pod.id * 13 % 900} buffers (${pod.id % 9 + 1}.${pod.id % 7}%); sync files=31, longest=0.012 s")
        }
        if (svc.incident == Incident.GC_PAUSE) {
            val pause = 800 + (sim.now.toLong() / 7 % 1_500)
            add(At(pod, null, svc, svc.name, "GC Thread#0"), LogLevel.WARN, "gc", "[${"%.3f".format(sim.now / 1000)}s][info][gc] GC(${sim.now.toLong() / 4_000}) Pause Full (G1 Compaction Pause) 2047M->2045M(2048M) $pause.211ms")
        }
    }

    // =========================================================================================
    // The viewer
    // =========================================================================================

    fun cycleLevel() {
        minLevel = LogLevel.entries[(minLevel.ordinal + 1) % LogLevel.entries.size]
    }

    /** Scrolls [n] lines back in time (negative: forward); reaching the newest line follows the tail again. */
    fun scroll(n: Int) {
        if (buf.isEmpty() || n == 0) return
        val first = buf.first().seq
        var i = ((if (anchor < 0) buf.last().seq else anchor) - first).toInt().coerceIn(0, buf.size - 1)
        var left = abs(n)
        val step = if (n > 0) -1 else 1
        while (left > 0) {
            val j = i + step
            if (j < 0) break
            if (j >= buf.size) {
                anchor = -1
                return
            }
            i = j
            if (buf[i].level >= minLevel) left--
        }
        anchor = buf[i].seq
    }

    fun page(down: Boolean) = scroll(if (down) -(lastRows - 2) else lastRows - 2)
    fun follow() {
        anchor = -1
    }
    fun oldest() {
        anchor = (buf.firstOrNull()?.seq ?: -1) + lastRows
    }

    private fun visible(rows: Int): List<LogLine> {
        if (anchor >= 0 && buf.isNotEmpty() && anchor < buf.first().seq + rows) anchor = buf.first().seq + rows
        val out = ArrayList<LogLine>(rows)
        val it = buf.listIterator(buf.size)
        while (it.hasPrevious() && out.size < rows) {
            val l = it.previous()
            if (anchor >= 0 && l.seq > anchor) continue
            if (l.level < minLevel) continue
            out += l
        }
        out.reverse()
        return out
    }

    private fun clock(ms: Double): String {
        val t = 12 * 3_600_000L + ms.toLong()
        return "%02d:%02d:%02d.%03d".format(t / 3_600_000 % 24, t / 60_000 % 60, t / 1_000 % 60, t % 1_000)
    }

    /** Draws text clipped to [budget] characters; returns the x after it and the characters left. */
    private fun Gfx.clipped(s: String, x: Float, y: Float, c: Color, budget: Int, alpha: Float = 1f): Pair<Float, Int> {
        if (budget <= 0 || s.isEmpty()) return x to budget
        val t = if (s.length <= budget) s else s.take(budget - 1) + "…"
        return text(t, x, y, c, Font.MONO, alpha = alpha) to budget - t.length
    }

    /** The viewer over the main area: a title bar, the log tail, and the dead-letter queues. [focus] is highlighted. */
    fun draw(g: Gfx, focus: Service?) {
        val y0 = Layout.MAIN_Y.toFloat()
        val y1 = Layout.MAIN_TOP.toFloat()
        val lh = 7f
        g.rect(0f, y0, VW.toFloat(), y1 - y0, Pal.BLACK)
        val cw = g.measure("0123456789".repeat(10), Font.MONO) / 100f
        val cols = ((VW - 6f) / cw).toInt()

        // title bar
        g.rect(0f, y1 - 11f, VW.toFloat(), 11f, Pal.NAVY)
        val ty = y1 - 8.5f
        var x = g.text("Lil'Burg Enterprise Log Viewer", 4f, ty, Pal.YELLOW, Font.BOLD)
        x = g.text("  v7.4.2 Ultimate  ", x, ty, Pal.LAVENDER, Font.SMALL)
        val (lps, bps) = rate()
        val perMonth = bps * 86_400 * 30 / 1e9 * 2.5
        g.text("%,.0f lines/s  %.1f KB/s  ingest bill \$%,.0f/month".format(lps, bps / 1024, perMonth), x, ty, Pal.ORANGE, Font.SMALL)
        val status = (if (anchor < 0) "Following" else "Scrolled back") + "   Level ${minLevel.name}+"
        val sx = VW - 4f - g.measure(status, Font.SMALL)
        g.text(status, sx, ty, if (anchor < 0) Pal.GREEN else Pal.YELLOW, Font.SMALL)

        // the dead-letter queues
        val dlqRows = 6
        val dlqTop = y0 + 4f + (dlqRows + 2) * lh
        drawDeadLetters(g, y0, dlqTop, lh, cols, dlqRows)

        // the log tail
        val top = y1 - 13f
        val rows = ((top - dlqTop - 4f) / lh).toInt()
        lastRows = rows
        val shown = visible(rows)
        var y = top - lh + 1.5f
        for (l in shown) {
            if (focus != null && l.service === focus) g.rect(0f, y - 1.6f, VW.toFloat(), lh, Pal.YELLOW, 0.09f)
            var left = cols
            var lx = 3f
            if (l.frame) {
                val c = when {
                    l.text.startsWith("Caused by") -> Pal.RED
                    l.text.startsWith("    at com.lilburg") -> Pal.ORANGE
                    l.text.startsWith("    at") -> Pal.MAROON
                    l.text.startsWith("    ...") -> Pal.GREY
                    else -> Pal.RED
                }
                g.clipped(l.text, lx + 2 * cw, y, c, left - 2)
            } else {
                fun seg(s: String, c: Color) {
                    val (nx, nl) = g.clipped(s, lx, y, c, left)
                    lx = nx
                    left = nl
                }
                seg(clock(l.at) + " ", Pal.GREY)
                seg(l.level.name.padEnd(6), l.level.color)
                seg("[" + l.where.take(24).padEnd(24) + "] ", Pal.CYAN)
                seg("[" + l.thread.takeLast(15).padStart(15) + "] ", Pal.GREY)
                seg(l.logger.takeLast(32).padEnd(32), Pal.BLUE)
                seg(" : ", Pal.GREY)
                seg(l.text, l.level.text)
                l.traceId?.let { seg("  [traceId=$it]", Pal.DGREEN) }
            }
            y -= lh
        }
        if (shown.isEmpty()) g.text("No log lines at ${minLevel.name} or above yet. Give it a second.", 4f, top - lh, Pal.GREY, Font.MONO)
    }

    private fun drawDeadLetters(g: Gfx, y0: Float, top: Float, lh: Float, cols: Int, rows: Int) {
        g.rect(0f, y0, VW.toFloat(), top - y0, Pal.PANEL)
        g.line(0, top.toInt(), VW, top.toInt(), Pal.MAROON)
        var y = top - lh + 0.5f
        val hx = g.text("Dead-letter queues", 4f, y, Pal.RED, Font.BOLD)
        var x = hx + 8f
        for (st in sim.streams) {
            val n = st.deadLetters.size
            x = g.text("${st.name} $n", x, y, if (n > 0) Pal.RED else Pal.GREY, Font.SMALL) + 8f
        }
        val keys = "X redrive (Shift: all)   Wheel PgUp PgDn scroll   End follow   Shift+E level"
        g.text(keys, VW - 4f - g.measure(keys, Font.SMALL), y, Pal.GREY, Font.SMALL)
        y -= lh + 1f
        val dead = sim.streams.flatMap { it.deadLetters }.sortedByDescending { it.settledAt }
        if (dead.isEmpty()) {
            // each stream has its own delivery limit
            val limits = sim.streams.groupBy { it.spec.maxDeliver }.entries.sortedBy { it.key }
                .joinToString("; ") { (n, sts) -> "$n on ${sts.joinToString(", ") { it.name }}" }
            val redriven = sim.streams.sumOf { it.redriven }
            g.text("Empty. A message lands here once it has failed every delivery the stream allows: $limits.", 4f, y, Pal.GREY, Font.MONO)
            g.text(
                if (redriven > 0) "$redriven redriven so far." else "Try B (bad deploy) on the fryer, then X once it is fixed (0).",
                4f, y - lh, Pal.GREY, Font.MONO,
            )
            return
        }
        for (m in dead.take(rows)) {
            var left = cols
            var lx = 3f
            fun seg(s: String, c: Color) {
                val (nx, nl) = g.clipped(s, lx, y, c, left)
                lx = nx
                left = nl
            }
            val what = when (m.kind) {
                MessageKind.LEG -> m.leg?.let { dishName(sim, it) } ?: "dish"
                MessageKind.JOIN -> "packing"
                MessageKind.REFUND -> "refund"
            }
            seg(clock(m.settledAt) + " ", Pal.GREY)
            seg("\$JS.DLQ.${m.stream.name}".padEnd(26), STREAM_TINT_LOG)
            seg("ORD-${m.request.id} No.${m.request.id % 100}".padEnd(17), Pal.WHITE)
            seg(what.padEnd(8), Pal.LIGHT)
            seg("${m.deliveries}/${m.stream.spec.maxDeliver} tries  ", Pal.LAVENDER)
            seg((m.deadReason ?: "?").padEnd(26), Pal.RED)
            val (fate, c) = deadLetterFate(m)
            seg("-> $fate", c)
            y -= lh
        }
        if (dead.size > rows) {
            val more = "+${dead.size - rows} older"
            g.text(more, VW - 4f - g.measure(more, Font.SMALL), y + lh, Pal.GREY, Font.SMALL)
        }
    }

    private companion object {
        val STREAM_TINT_LOG: Color = Pal.hex("ffa040")
    }
}
