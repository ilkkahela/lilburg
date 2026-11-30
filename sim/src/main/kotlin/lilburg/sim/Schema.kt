package lilburg.sim

/** One field of a message, protobuf-style: a stable tag number, a type and a name. */
data class Field(
    val tag: Int,
    val name: String,
    val type: String,
    val repeated: Boolean = false,
    val optional: Boolean = false,
    val enumValues: List<String> = emptyList(),
) {
    val typeLabel: String
        get() = buildString {
            if (repeated) append("repeated ")
            if (optional) append("optional ")
            append(if (enumValues.isNotEmpty()) "enum" else type)
        }
}

data class Message(val name: String, val fields: List<Field>)

/** The API a service exposes: one RPC with its request and response messages. */
data class Api(
    /** Wire protocol, e.g. "gRPC", "HTTP/JSON". */
    val transport: String,
    /** Fully-qualified service name or base path. */
    val qualifiedName: String,
    val method: String,
    val request: Message,
    val response: Message,
    /** What the caller promises when it calls (beyond the message shape): preconditions, etiquette. */
    val callerDuties: List<String> = emptyList(),
    /** What this service promises back: postconditions, idempotency, side effects. */
    val calleeDuties: List<String> = emptyList(),
)

class MessageBuilder(private val name: String) {
    private val fields = mutableListOf<Field>()
    private fun add(name: String, type: String, repeated: Boolean, optional: Boolean, values: List<String> = emptyList()) {
        fields += Field(fields.size + 1, name, type, repeated, optional, values)
    }

    fun string(name: String, repeated: Boolean = false, optional: Boolean = false) = add(name, "string", repeated, optional)
    fun int32(name: String, optional: Boolean = false) = add(name, "int32", false, optional)
    fun int64(name: String, optional: Boolean = false) = add(name, "int64", false, optional)
    fun bool(name: String) = add(name, "bool", false, false)
    fun float(name: String) = add(name, "float", false, false)
    fun bytes(name: String, optional: Boolean = false) = add(name, "bytes", false, optional)
    fun timestamp(name: String) = add(name, "timestamp", false, false)
    fun enum(name: String, vararg values: String) = add(name, "enum", false, false, values.toList())
    fun message(name: String, type: Message, repeated: Boolean = false, optional: Boolean = false) =
        add(name, type.name, repeated, optional)

    fun build() = Message(name, fields.toList())
}

fun message(name: String, block: MessageBuilder.() -> Unit): Message = MessageBuilder(name).apply(block).build()

object Schemas {
    /** Metadata that rides along with every call (gRPC metadata / HTTP headers). */
    val ENVELOPE = message("Envelope") {
        string("trace_id")
        string("span_id")
        string("parent_span_id", optional = true)
        int64("deadline_ms")
        int32("attempt")
        string("idempotency_key")
    }

    /** What comes back instead of the response when a call fails. */
    val STATUS = message("Status") {
        int32("code")
        string("reason")
        bool("retryable")
    }

    val MONEY = message("Money") {
        string("currency")
        int64("cents")
    }

    val LINE_ITEM = message("LineItem") {
        string("sku")
        int32("qty")
        string("modifiers", repeated = true)
    }

    val ROW = message("Row") {
        string("columns", repeated = true)
    }

    val shared: List<Message> = listOf(ENVELOPE, STATUS, MONEY, LINE_ITEM, ROW)

    /** Codes worth retrying, mirroring what the simulation's clients do. */
    fun retryable(code: Int) = code == 429 || code == 502 || code == 503 || code == 504 || code == 500

    /** Envelope values for an actual job in the simulation. */
    fun envelope(job: Job): List<Pair<String, String>> = listOf(
        "trace_id" to "\"%08x\"".format(traceId(job.request)),
        "span_id" to "\"%04x\"".format(job.id and 0xffff),
        "parent_span_id" to (job.parent?.let { "\"%04x\"".format(it.id and 0xffff) } ?: "null"),
        "deadline_ms" to (if (job.async) "null" else job.call.timeoutMs.toLong().toString()),
        "attempt" to (job.attempt + 1).toString(),
        "idempotency_key" to "\"idem-${job.request.id}-${job.service.name.substringBefore('-')}\"",
    )

    fun traceId(r: Request): Long = (r.id * 2654435761L) and 0xffffffffL

    /**
     * Plausible example values for [msg], derived from the request so that the same order id
     * shows up in every message belonging to one customer's order.
     */
    fun sample(msg: Message, request: Request, nowMs: Double): List<Pair<String, String>> =
        msg.fields.map { it.name to sampleValue(it, request, nowMs) }

    private fun sampleValue(f: Field, r: Request, nowMs: Double): String {
        val seed = r.id * 31 + f.tag
        val one = when {
            f.enumValues.isNotEmpty() -> f.enumValues[(seed % f.enumValues.size).toInt()]
            f.type == "string" -> stringSample(f.name, r, seed)
            f.type == "int32" || f.type == "int64" -> when {
                f.name.endsWith("_ms") -> (100 + seed % 900).toString()
                f.name == "ml" -> listOf("350", "500", "750")[(seed % 3).toInt()]
                else -> (1 + seed % 3).toString()
            }
            f.type == "bool" -> (seed % 3 != 0L).toString()
            f.type == "float" -> when {
                f.name.contains("temp") -> "%.1f".format(68 + (seed % 70) / 10.0)
                else -> "0.%d".format(70 + seed % 29)
            }
            f.type == "bytes" -> "<${48 + seed % 200} bytes>"
            f.type == "timestamp" -> "T+%.1fs".format(nowMs / 1000)
            f.type == MONEY.name -> "{USD, ${499 + (r.id % 7) * 100}}"
            f.type == LINE_ITEM.name -> "{${listOf("BURG-1", "FRY-M", "SODA-L", "BURG-2")[(seed % 4).toInt()]}, ${1 + seed % 2}}"
            f.type == ROW.name -> "{...}"
            else -> "{...}"
        }
        return if (f.repeated) "[$one${if (seed % 2 == 0L) ", ..." else ""}]" else one
    }

    private fun stringSample(name: String, r: Request, seed: Long): String = "\"" + when {
        name == "order_id" -> "ORD-${r.id}"
        name == "customer_id" -> "CUST-${r.look % 1000}"
        name.contains("token") -> "tok_***${seed % 1000}"
        name == "statement" -> "UPDATE stock SET qty = qty - \$1"
        name == "currency" -> "USD"
        name == "key" -> "patty:${listOf("classic", "double", "veggie")[(seed % 3).toInt()]}"
        name == "client_id" -> "kiosk-${seed % 12}"
        name == "merchant_id" -> "MRC-LILBURG-01"
        name == "scopes" -> "orders:write"
        name == "params" -> "ORD-${r.id}"
        name.endsWith("_id") || name == "id" -> "${name.removeSuffix("_id").take(4)}-%04x".format(seed and 0xffff)
        name.endsWith("_ids") -> "${name.removeSuffix("_ids").take(4)}-%04x".format(seed and 0xffff)
        name.endsWith("_code") || name.endsWith("_ref") -> "%06d".format(seed % 1_000_000)
        else -> "$name-${seed % 100}"
    } + "\""

    private fun pascal(s: String) = s.split('-', '_').joinToString("") { p -> p.replaceFirstChar { it.uppercase() } }

    /** A .proto-flavoured rendering of the whole topology's contracts. */
    fun renderProto(t: Topology): String = buildString {
        appendLine("// Message contracts for ${t.name}")
        appendLine("syntax = \"proto3\";")
        appendLine("package lilburg.v1;")
        appendLine()
        appendLine("// ---- shared types; every call carries an Envelope as metadata, failures return a Status ----")
        for (m in shared) appendMessage(m)
        val seen = shared.map { it.name }.toMutableSet()
        for (s in t.services) {
            val api = s.api ?: continue
            appendLine("// ---- ${s.name}${if (s.external) " (third party)" else ""} via ${api.transport}: ${api.qualifiedName}")
            appendLine("service ${pascal(s.name)} {")
            appendLine("  rpc ${api.method}(${api.request.name}) returns (${api.response.name});")
            appendLine("}")
            for (m in listOf(api.request, api.response)) if (seen.add(m.name)) appendMessage(m)
        }
        if (t.streams.isNotEmpty()) appendLine("// ---- durable streams: at-least-once, acked after the work, redelivered on failure or ack timeout")
        for (st in t.streams) {
            val api = st.api
            appendLine(
                "// stream ${st.name} -> ${st.consumer}${api?.let { " via ${it.transport}" } ?: ""}: ack wait ${st.ackWaitMs.toLong()} ms, " +
                    "max deliver ${st.maxDeliver} (then dead-letter), max in flight ${st.maxInFlight}, max backlog ${st.maxBacklog}",
            )
            if (api != null) {
                appendLine("//   message: ${api.request.name}, consumer acks with ${api.response.name}")
                for (m in listOf(api.request, api.response)) if (seen.add(m.name)) appendMessage(m)
            }
        }
    }

    private fun StringBuilder.appendMessage(m: Message) {
        appendLine("message ${m.name} {")
        for (f in m.fields) {
            val type = if (f.enumValues.isNotEmpty()) pascal(f.name) else f.type
            val prefix = (if (f.repeated) "repeated " else "") + (if (f.optional) "optional " else "")
            val comment = if (f.enumValues.isNotEmpty()) "  // ${f.enumValues.joinToString(" | ")}" else ""
            appendLine("  $prefix$type ${f.name} = ${f.tag};$comment")
        }
        appendLine("}")
        appendLine()
    }
}
