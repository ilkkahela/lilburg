package lilburg.app

import com.badlogic.gdx.graphics.Color
import lilburg.app.gfx.Arms
import lilburg.app.gfx.Build
import lilburg.app.gfx.Extra
import lilburg.app.gfx.Face
import lilburg.app.gfx.Folks
import lilburg.app.gfx.Font
import lilburg.app.gfx.Gfx
import lilburg.app.gfx.Hair
import lilburg.app.gfx.Hat
import lilburg.app.gfx.HeadShape
import lilburg.app.gfx.Legs
import lilburg.app.gfx.Look
import lilburg.app.gfx.Outfit
import lilburg.app.gfx.Pal
import lilburg.app.gfx.Stache
import lilburg.app.gfx.Tool
import lilburg.sim.AsyncOrder
import lilburg.sim.BreakerState
import lilburg.sim.CUSTOMER
import lilburg.sim.CacheAside
import lilburg.sim.CacheSpec
import lilburg.sim.Call
import lilburg.sim.CrewMember
import lilburg.sim.Endpoint
import lilburg.sim.Incident
import lilburg.sim.Job
import lilburg.sim.JobState
import lilburg.sim.Leg
import lilburg.sim.Link
import lilburg.sim.LinkKind
import lilburg.sim.LogEntry
import lilburg.sim.MessageKind
import lilburg.sim.MessageState
import lilburg.sim.Message
import lilburg.sim.Outcome
import lilburg.sim.Parallel
import lilburg.sim.Pod
import lilburg.sim.PodChange
import lilburg.sim.PodState
import lilburg.sim.Publish
import lilburg.sim.Request
import lilburg.sim.Scenarios
import lilburg.sim.Schemas
import lilburg.sim.Service
import lilburg.sim.Severity
import lilburg.sim.SimConfig
import lilburg.sim.SimListener
import lilburg.sim.Simulation
import lilburg.sim.StationKind
import lilburg.sim.Stream
import lilburg.sim.StreamMessage
import lilburg.sim.links
import lilburg.sim.Step
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.roundToInt
import kotlin.math.sqrt

const val VW = 640
const val VH = 360

/** Screen geometry, all in virtual pixels (origin bottom-left). */
object Layout {
    const val TICKER_H = 11
    const val HINT_Y = 12
    const val MAIN_Y = 22
    const val MAIN_TOP = 340
    const val LOBBY_W = 200
    const val KX = 202
    const val COLS = 4
    const val CW = 109
    const val CH = 106
    const val COUNTER_X = 168
    const val COUNTER_W = 10
    const val COUNTER_BOTTOM = 24
    const val COUNTER_TOP = 312
    const val DOOR_Y = 26
    const val DOOR_H = 32
    val PICKUP_X = 154f
    val PICKUP_Y = 28f
    const val MAX_WINDOWS = 6

    fun windowY(i: Int) = 282 - i * 42

    const val LINE_COLS = 7
    fun lineSlot(i: Int): Pair<Float, Float> {
        val row = i / LINE_COLS
        val col = i % LINE_COLS
        val x = if (row % 2 == 0) 146f - col * 14 else 146f - (LINE_COLS - 1 - col) * 14
        return x to (150f - (row % 6) * 14f)
    }

    const val SEAT_COLS = 7
    const val SEAT_ROWS = 5
    fun seat(i: Int): Pair<Float, Float> {
        val c = i % SEAT_COLS
        val r = i / SEAT_COLS
        return (14f + c * 19f) to (172f + r * 19f)
    }

    // the dining room: tables, the housekeeping chore board (a cart), a header panel on top
    const val DINING_X = 4
    const val DINING_Y = 170
    const val DINING_W = 136
    const val DINING_H = 152
    const val DINING_PANEL_Y = 302
    const val CART_X = 88

    /** The gap at the top end of the counter: the way between the lobby and the kitchen. */
    const val PASS_X = 183f
    const val PASS_Y = 313f

    // the restrooms (lavatory-fn): three stalls and no regular staff
    const val WC_X = 4
    const val WC_Y = 96
    const val WC_W = 50
    const val WC_H = 68
    const val STALLS = 3
    fun stallX(i: Int) = WC_X + 3 + i * 16
    const val STALL_DOOR_Y = WC_Y + 21
    const val STALL_FEET_Y = WC_Y + 17f
    fun wcSpot(i: Int) = (63f + i * 13f) to (WC_Y + 2f)

    /** Where a server stands to mop out stall [i]. */
    fun mopSpot(i: Int) = (stallX(i) + 6.5f) to (WC_Y + 1f)

    /** Customers holding an order number (202 Accepted) wait here, near the pickup shelf, closest first. */
    fun waitSpot(i: Int): Pair<Float, Float> {
        val col = i % 8
        val row = (i / 8) % 4
        return (142f - col * 14f - (row % 2) * 7f) to (30f + row * 12f)
    }

    // the pickup shelf (three shelves of three) and the bin next to it
    const val SHELF_SLOTS = 9
    fun shelfSlot(i: Int) = (163f + (i % 3) * 9f) to (30f + (i / 3) * 12f)
    const val BIN_X = 191f
    const val BIN_Y = 24f
}

/** How many virtual pixels off a target the mouse may be and still point at it, by [Hover] tier. */
private val HOVER_REACH = floatArrayOf(4f, 3f, 2f, 0f)

/** In a gap between targets, the pointer keeps its target while the mouse stays this close to it. */
private const val HOVER_STICKY = 7f

/**
 * Simulated ms from the door to the counter. About what the walk takes at the usual pace (around 220 px at 70 px/s
 * of quarter-speed time); customers still walking in speed up or slow down a little to get there on the dot.
 */
private const val WALK_IN_MS = 800.0

/** Customers walk this many virtual pixels per real second at [KitchenScene.speedBoost] 1. */
private const val WALK_PX_PER_S = 70f

// Tooltip typography, in virtual pixels (x3 on screen): 18 px DejaVu Sans on 25 px lines, 12 px padding.
private const val TIP_PAD = 4f
private const val TIP_LH = 25f / 3f
private const val TIP_CAP = 13f / 3f
private const val TIP_DESC = 5f / 3f
private const val TIP_HEAD_GAP = 2f
private const val TIP_MAX_W = 250f

/** A word with the spaces in front of it: how tooltip text is broken into wrappable pieces. */
private val WORD_PIECE = Regex(" *[^ ]+| +")

/** Tickets on a durable stream are orange; the sync request tickets are white. */
private val STREAM_TINT: Color = Pal.hex("ffa040")

/** Prices and bills. */
private val MONEY: Color = Pal.hex("e8c870")

/** Dollars and cents; [cents] false drops them for big round rates. */
/** The first keys a new player needs: on the title screen, and on the card shown as a shift starts. */
val STARTER_KEYS: List<Pair<List<String>, String>> = listOf(
    listOf("+") to "More customers: traffic goes up (hold it down to keep going)",
    listOf("−") to "Fewer customers: traffic goes down",
    listOf("M") to "Chaos monkey: random failures (M again stops it)",
)

fun money(d: Double, cents: Boolean = true): String = when {
    d < -0.004 -> "−" + money(-d, cents)
    cents || d < 100 -> "\$%,.2f".format(maxOf(d, 0.0))
    else -> "\$%,.0f".format(d)
}

/** What the cooks of a kind of station work with, so their work looks like that station's job. */
fun toolFor(kind: StationKind): Tool = when (kind) {
    StationKind.COUNTER -> Tool.KEYS
    StationKind.CARD_READER -> Tool.CARD
    StationKind.TICKET_RAIL -> Tool.PAD
    StationKind.REGISTER -> Tool.TERMINAL
    StationKind.HEAT_LAMP -> Tool.PLATE
    StationKind.GRILL -> Tool.SPATULA
    StationKind.FRYER -> Tool.BASKET
    StationKind.SODA -> Tool.CUP
    StationKind.FRIDGE -> Tool.CRATE
    StationKind.BANK -> Tool.STAMP
    StationKind.ASSEMBLY -> Tool.BURGER
    StationKind.BAGGING -> Tool.BAG
    StationKind.COFFEE -> Tool.MUG
    StationKind.HOUSEKEEPING, StationKind.RESTROOM -> Tool.HAMMER
}

/** Where a station is drawn: the kitchen grid, the counter, or out in the lobby. */
enum class Place { COUNTER, KITCHEN, DINING, RESTROOM }

class StationView(
    val service: Service,
    val index: Int,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val place: Place = Place.KITCHEN,
) {
    /** Where flying items leave from / land. */
    val cx: Float get() = when (place) {
        Place.COUNTER -> 188f
        Place.KITCHEN -> x + 18f
        Place.DINING -> Layout.CART_X + 22f
        Place.RESTROOM -> x + w / 2f
    }
    val cy: Float get() = when (place) {
        Place.COUNTER -> 170f
        Place.KITCHEN -> y + 82f
        Place.DINING -> 292f
        Place.RESTROOM -> y + 48f
    }
    var flash = 0f
    var popupCooldown = 0f

    /** Where a patty lands on the heat lamp's shelf (see [KitchenScene.drawStock]). */
    fun shelfSpot(): Pair<Float, Float> = x + 18f to y + 82f

    val item: String = when (service.spec.kind) {
        StationKind.COUNTER -> "bag"
        StationKind.CARD_READER -> "key"
        StationKind.TICKET_RAIL -> "ticket"
        StationKind.REGISTER -> "coin"
        StationKind.HEAT_LAMP -> "patty"
        StationKind.GRILL -> "patty"
        StationKind.FRYER -> "fries"
        StationKind.SODA -> "cup"
        StationKind.FRIDGE -> "record"
        StationKind.BANK -> "bill"
        StationKind.ASSEMBLY -> "burger"
        StationKind.BAGGING -> "receipt"
        StationKind.COFFEE -> "mug"
        StationKind.HOUSEKEEPING -> "ticket"
        StationKind.RESTROOM -> "tp"
    }

    /** What it sends [caller]: the fridge hands the grill frozen patties and the fryer frozen fries. */
    fun itemFor(caller: Service): String = when {
        service.spec.kind != StationKind.FRIDGE -> item
        caller.spec.kind == StationKind.GRILL -> "frozen_patty"
        caller.spec.kind == StationKind.FRYER -> "frozen_fries"
        else -> item
    }

    /** A cache: stock the simulation has put in that is still flying over from the grill. */
    var inbound = 0

    /** A cache: stock the simulation has handed out that the cook hasn't been seen taking yet. */
    var taking = 0

    /** What's under the heat lamp on screen: the simulation's stock, as far as the animations have got. */
    val stockShown: Int get() = (service.stock - inbound + taking).coerceIn(0, service.spec.cache?.capacity ?: 0)

    /** What its cooks work with. */
    val tool: Tool = toolFor(service.spec.kind)

    val cookKind: String = when {
        service.spec.kind == StationKind.COUNTER -> "cashier"
        service.spec.kind == StationKind.HOUSEKEEPING -> "busser"
        service.spec.external -> "banker"
        else -> "chef"
    }

    fun contains(px: Float, py: Float) = px >= x && px < x + w && py >= y && py < y + h
}

private class Flight(
    val sprite: String,
    val x0: Float,
    val y0: Float,
    var x1: Float,
    var y1: Float,
    val duration: Float,
    val alpha: Float,
    val from: Service,
    val to: Service,
    /** Message type on the wire, for schema mode. */
    val label: String,
    val labelColor: Color,
    /** The call this message belongs to; [outcome] is null while it is the request going out. */
    val job: Job?,
    val outcome: Outcome?,
    val tint: Color = Color.WHITE,
    /** A message on a durable stream (published, or a finished dish going to the pass). */
    val message: StreamMessage? = null,
) {
    /** Seconds since it left; negative while it waits to leave (see [KitchenScene.onCall]). */
    var t = 0f
    val request: Request get() = job?.request ?: message!!.request

    /** False until a message going out has looked for the instance that picked it up (see [KitchenScene.fly]). */
    var aimed = true

    /** Run when it lands. For a request: its answer, held so no answer ever leaves before its order arrives. */
    val onLand = ArrayList<() -> Unit>(0)

    /** A patty from a grill's batch on its way under the heat lamp (a cache write). */
    var stock = false
}

/** The most recent call a service finished, kept for the schema inspector. */
private class Exchange(val job: Job, val outcome: Outcome, val latencyMs: Double, val at: Double)

private class Popup(val text: String, var x: Float, var y: Float, val color: Color, var life: Float = 1.2f, val font: Font = Font.SMALL)

private class Puff(var x: Float, var y: Float, var life: Float, val sprite: String)

/** [APPROACH]: past the door, on the way to the counter while the request is still walking in (see [SimConfig.walkInMs]). */
private enum class Stage { ENTER, APPROACH, LINE, COUNTER, SEAT, NUMBER, PICKUP, EAT, RESTROOM, STALL, ANGRY, BOUNCED, EXIT }

/** Anybody who walks around: customers, and floor-crew servers on their way to a job. */
private open class Walker(var x: Float, var y: Float) {
    var walk = 0f
    var moving = false
    var faceLeft = false
}

private class Customer(val req: Request, startY: Float) : Walker(-14f, startY) {
    val look: Look = Folks.customer(req.look)
    var stage = Stage.ENTER
    var dwell = 0f
    var seat = -1
    var window = -1
    var bubble: String? = null
    var removed = false

    /** What they picked up from the shelf (and walk out with). */
    var carry: String? = null

    /** Eats in: sits down with the food until the TableVacated event goes out at [eatUntil] (sim ms). */
    var dineIn = false
    var eatUntil = Double.NaN

    /** Only here for the restroom. */
    var wc = false
    var stall = -1
}

/**
 * Leftovers on a table (or, with [stall], a used restroom stall), waiting for the server that the
 * [job] (a chore event) sends. [seat] is the stall number for a stall.
 */
private class Mess(val seat: Int, val job: Job?, val kind: Int, val since: Float, val stall: Boolean = false) {
    /** When the event turned out to be lost (rejected, refused, crashed): nobody is coming. */
    var lostAt = -1f
}

/** An order the bagging cooks threw onto the pickup shelf. */
private class ShelfItem(val reqId: Long, val sprite: String, val at: Float) {
    var landed = false
    var receipt = false
}

/** Something tossed through the air in an arc (and spinning). Positions are the sprite's bottom-left. */
private class Thrown(
    val sprite: String,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val dur: Float,
    val height: Float,
    val spins: Int,
    /** Whose order it is (for trace mode), or -1. */
    val reqId: Long,
    val onLand: () -> Unit,
) {
    var t = 0f
}

class KitchenScene(val config: SimConfig = SimConfig(), seed: Long = System.nanoTime()) : SimListener {
    // Customers order at the counter, not at the door: the request reaches the gateway once they've walked over.
    val sim = Simulation(Scenarios.lilBurg, config.apply { walkInMs = WALK_IN_MS }, seed)

    val gateway: StationView
    /** The kitchen grid. */
    val stations: List<StationView>
    /** Everything selectable besides the gateway: the kitchen, then the lobby services. */
    val views: List<StationView>
    private val dining: StationView?
    private val restroom: StationView?
    private val byService = HashMap<Service, StationView>()

    var selected = 0
    var paused = false
    /** Simulated seconds per real second. The default, 1/8, gives time to watch the cooks. */
    var speedIndex = 2
    val speeds = doubleArrayOf(0.025, 0.05, 0.125, 0.25, 0.5, 1.0, 2.0, 4.0)
    val speed: Double get() = speeds[speedIndex]
    var showHelp = false
    var showGraph = false
    var schemaMode = false
    var failureMenu = false

    /** The enterprise log viewer (E), which covers the restaurant. */
    var logMode = false
    val log = EnterpriseLog(sim)

    /** Mouse position in virtual pixels, updated by the game every frame. */
    var mouseX = -1f
    var mouseY = -1f
    private val tracked = HashSet<Long>()
    private val requestJobs = HashMap<Long, MutableList<Job>>()
    private val childJobs = HashMap<Long, MutableList<Job>>()

    /** The station each job (of an on-screen customer) last had a call refused to, by an open breaker or a full bulkhead. */
    private val refusedCalls = HashMap<Long, Service>()

    /** Why each cross cook got cross, the last time something annoyed them. */
    private val annoyWhy = HashMap<Pod, String>()
    private val lastExchange = HashMap<Service, Exchange>()
    /**
     * Whether the error budget is spent. There is no game over (every outage here is self-inflicted, to learn from):
     * the shift goes on, and the ticker says when the budget runs out and when it has earned some back.
     */
    private var budgetSpent = false

    /** Seconds the "your shift starts" card stays up; it fades out over the last one. */
    var introLeft = 12f
    fun dismissIntro() {
        introLeft = minOf(introLeft, 0.6f)
    }

    // characters: their looks, how long each cook has been idle, and how cross they are
    private var animClock = 0f
    private val podLooks = HashMap<Pod, Look>()
    private val rookieLooks = HashMap<Pod, Look>()
    private val idleSince = HashMap<Pod, Float>()
    private val podAnger = HashMap<Pod, Float>()
    private val skinTmp = Color()
    private val bouncer = Look(
        Build.ROUND, Outfit.SUIT, HeadShape.LANTERN, Hair.BALD, Hat.NONE, Extra.SHADES, Stache.NONE,
        Pal.hex("3a3346"), Pal.hex("2b2233"), Pal.TAN, Pal.hex("2b2233"), 0,
    )

    private val customers = ArrayList<Customer>()
    private val pending = ArrayList<Customer>()
    private val seatTaken = arrayOfNulls<Customer>(Layout.SEAT_COLS * Layout.SEAT_ROWS)
    private val mess = arrayOfNulls<Mess>(Layout.SEAT_COLS * Layout.SEAT_ROWS)
    private val messByJob = HashMap<Long, Mess>()
    private var lostEvents = 0L
    /** The floor crew on screen: where each server is, and what they look like out of uniform. */
    private val crewWalkers = LinkedHashMap<CrewMember, Walker>()
    private val crewLooks = HashMap<CrewMember, Look>()
    private val roleLooks = HashMap<String, Look>()
    private val stallMess = arrayOfNulls<Mess>(Layout.STALLS)

    /** Trace mode: every message in the air carries the face of the customer it is for. */
    var traceMode = false
    private val traceLooks = HashMap<Long, Look>()
    private val stallOf = HashMap<Pod, Int>()
    private val wcQueue = HashMap<Long, Int>()
    /** Where each customer holding an order number stands (see [Layout.waitSpot]). */
    private val waitSlot = HashMap<Long, Int>()
    /** How many customers walking in will reach the counter before this one. */
    private val approachRank = HashMap<Long, Int>()
    private val shelf = arrayOfNulls<ShelfItem>(Layout.SHELF_SLOTS)
    private val throws = ArrayList<Thrown>()
    private val throwUntil = HashMap<Pod, Float>()

    /** Cooks seen working a little longer than the simulation took: a cache lookup is over in a few milliseconds. */
    private val showWorkUntil = HashMap<Pod, Float>()

    /** Things to do a moment from now (on [animClock]), such as sending an answer once the cook has been seen working. */
    private val later = ArrayList<Pair<Float, () -> Unit>>()

    /** How long a cook is seen working on a call the simulation finished at once. */
    private fun workBeat() = (0.35f / speedBoost()).coerceIn(0.12f, 0.7f)
    /** What each menu item looks like on the pickup shelf. */
    private val endpointItem: Map<Endpoint, String>
    private val restroomEndpoints: Set<Endpoint>
    private val flights = ArrayList<Flight>()
    private val popups = ArrayList<Popup>()
    private val puffs = ArrayList<Puff>()
    private var time = 0f
    private var lastLog: LogEntry? = null
    private var tickerFlash = 0f
    private var shake = 0f
    private val shakeMatrix = com.badlogic.gdx.math.Matrix4()
    private val edges: List<Pair<Service, Service>>
    /** Edges that are messages over a durable stream rather than calls. */
    private val streamEdges: Set<Pair<Service, Service>>
    private val rnd = java.util.Random(seed)
    var hiScore = 0L

    init {
        gateway = StationView(
            sim.ingress, -1, Layout.COUNTER_X - 2, Layout.MAIN_Y, Layout.LOBBY_W - Layout.COUNTER_X + 2,
            Layout.MAIN_TOP - Layout.MAIN_Y, Place.COUNTER,
        )
        val lobbyKinds = setOf(StationKind.HOUSEKEEPING, StationKind.RESTROOM)
        val kitchen = sim.services.filter { it !== sim.ingress && it.spec.kind !in lobbyKinds }.take(Layout.COLS * 3)
        stations = kitchen.mapIndexed { i, s ->
            val col = i % Layout.COLS
            val row = i / Layout.COLS
            StationView(s, i, Layout.KX + col * Layout.CW, Layout.MAIN_TOP - (row + 1) * Layout.CH, Layout.CW - 2, Layout.CH - 2)
        }
        val lobby = ArrayList<StationView>()
        dining = sim.services.firstOrNull { it.spec.kind == StationKind.HOUSEKEEPING }?.let {
            StationView(it, stations.size + lobby.size, Layout.DINING_X, Layout.DINING_Y, Layout.DINING_W, Layout.DINING_H, Place.DINING)
                .also(lobby::add)
        }
        restroom = sim.services.firstOrNull { it.spec.kind == StationKind.RESTROOM }?.let {
            StationView(it, stations.size + lobby.size, Layout.WC_X, Layout.WC_Y, Layout.WC_W, Layout.WC_H, Place.RESTROOM)
                .also(lobby::add)
        }
        views = stations + lobby
        for ((i, m) in sim.crew.withIndex()) {
            val (hx, hy) = crewHome(i)
            crewWalkers[m] = Walker(hx, hy)
            crewLooks[m] = Folks.cook("server", 1000 + m.id * 7)
        }
        byService[sim.ingress] = gateway
        views.forEach { byService[it.service] = it }
        sim.addListener(this)
        sim.addListener(log)

        fun kinds(steps: List<Step>, out: MutableSet<StationKind>) {
            for (step in steps) when (step) {
                is Call -> {
                    out += sim.service(step.service).spec.kind
                    kinds(step.then, out)
                }
                is Parallel -> kinds(step.branches, out)
                is CacheAside -> {
                    out += sim.service(step.cache).spec.kind
                    kinds(listOf(step.onMiss), out)
                }
                is Publish -> Unit
                is AsyncOrder -> for (name in step.legs.map { it.stream } + step.join) {
                    val st = sim.stream(name)
                    out += st.consumer.spec.kind
                    kinds(st.spec.then, out)
                }
            }
        }
        val endpointKinds = sim.topology.endpoints.associateWith { ep -> HashSet<StationKind>().also { kinds(listOf(ep.root), it) } }
        endpointItem = endpointKinds.mapValues { (_, k) ->
            when {
                StationKind.ASSEMBLY in k && StationKind.FRYER in k -> "meal"
                StationKind.ASSEMBLY in k -> "burger"
                StationKind.COFFEE in k -> "mug"
                StationKind.SODA in k -> "cup"
                else -> "bag"
            }
        }
        restroomEndpoints = endpointKinds.filterValues { StationKind.RESTROOM in it }.keys

        val e = LinkedHashSet<Pair<Service, Service>>()
        val se = HashSet<Pair<Service, Service>>()
        fun walk(from: Service, step: Step) {
            when (step) {
                is Call -> {
                    val to = sim.service(step.service)
                    e += from to to
                    step.then.forEach { walk(to, it) }
                }
                is Parallel -> step.branches.forEach { walk(from, it) }
                is CacheAside -> {
                    e += from to sim.service(step.cache)
                    walk(from, step.onMiss)
                }
                is Publish -> e += from to sim.service(step.service)
                is AsyncOrder -> {
                    val join = sim.stream(step.join).consumer
                    for (leg in step.legs) {
                        val st = sim.stream(leg.stream)
                        e += from to st.consumer
                        e += st.consumer to join
                        se += from to st.consumer
                        se += st.consumer to join
                        st.spec.then.forEach { walk(st.consumer, it) }
                    }
                    sim.stream(step.join).spec.then.forEach { walk(join, it) }
                    step.compensate?.let { c ->
                        val st = sim.stream(c)
                        e += from to st.consumer
                        se += from to st.consumer
                        st.spec.then.forEach { walk(st.consumer, it) }
                    }
                }
            }
        }
        for (ep in sim.topology.endpoints) ep.root.then.forEach { walk(sim.ingress, it) }
        edges = e.toList()
        streamEdges = se
    }

    /** (Screenshots) where a synchronous call is in the air right now, to point the mouse at. */
    /** (Screenshots) the angry customer the mouse follows. */
    private var anchoredCustomer = -1L

    /** (Screenshots) where to hold the mouse: on a flying message, an angry customer or a cross cook. */
    fun mouseAnchor(on: String): Pair<Float, Float>? = when (on) {
        "flight" -> flights.lastOrNull { it.job?.async == false && it.outcome == null && it.t > 0.3f * it.duration && it.t < 0.7f * it.duration }?.let(::flightPos)
        "angry" -> {
            fun cross(c: Customer) = c.req.outcome?.ok == false && c.x > 8f && c.stage != Stage.STALL
            val c = customers.firstOrNull { it.req.id == anchoredCustomer && cross(it) } ?: customers.lastOrNull(::cross)
            anchoredCustomer = c?.req?.id ?: -1
            c?.let { it.x to it.y + 12f }
        }
        "cross" -> views.firstNotNullOfOrNull { sv ->
            sv.service.pods.filter { it.state != PodState.GONE }.take(5).withIndex()
                .firstOrNull { (_, pod) -> pod.crew == null && podMood(sv.service, pod) == PodMood.ANGRY }
                ?.let { (i, _) -> podX(sv, i) to podY(sv) + 3f }
        }
        else -> null
    }

    val selectedView: StationView get() = if (selected < 0) gateway else views[selected]

    // =========================================================================================
    // Sim events -> animations
    // =========================================================================================

    override fun onRequestArrived(request: Request) {
        if (customers.size + pending.size < 150) {
            val c = Customer(request, Layout.DOOR_Y + 4f + rnd.nextInt(Layout.DOOR_H - 22))
            c.wc = request.endpoint in restroomEndpoints
            pending += c
            tracked += request.id
            traceLooks[request.id] = c.look
        }
    }

    override fun onCall(from: Service?, job: Job) {
        // Remember the spans of on-screen customers for the inspection tooltip.
        if (job.request.id in tracked) {
            requestJobs.getOrPut(job.request.id) { ArrayList() } += job
            job.parent?.let { childJobs.getOrPut(it.id) { ArrayList() } += job }
        }
        if (from == null) return
        if (job.async && job.service.spec.kind == StationKind.HOUSEKEEPING) {
            return if (from.spec.kind == StationKind.RESTROOM) stallUsed(job) else tableVacated(job)
        }
        val a = byService[from] ?: return
        val b = byService[job.service] ?: return
        val msg = job.service.spec.api?.request?.name ?: "Request"
        val label = if (job.attempt > 0) "$msg retry ${job.attempt}" else msg
        // from the very cashier or cook whose job made the call
        val (x0, y0) = podSpot(job.parent?.pod) ?: (a.cx to a.cy)
        // ... but not before that cook's own order has reached them: one who fetches first calls out at once
        val incoming = job.parent?.let { p -> flights.firstOrNull { it.job === p && it.outcome == null } }
        val f = fly(if (job.attempt > 0) "ticket_zombie" else "ticket", x0, y0, b, 1f, from, job.service, label, Pal.CYAN, job, null)
        if (f != null && incoming != null) f.t = -(incoming.duration - incoming.t)
    }

    override fun onCallReturned(job: Job, outcome: Outcome) {
        lastExchange[job.service] = Exchange(job, outcome, sim.now - job.createdAt, sim.now)
        val m = job.message
        if (m != null) {
            // A delivery from a durable stream finished. A packed order goes on the shelf (or, packed a second
            // time by a duplicate delivery, in the bin); a failure is smoke before the broker tries again.
            if (outcome.ok && m.kind == MessageKind.JOIN) {
                if (m.state == MessageState.ACKED) {
                    if (!config.idempotentConsumers) binOrder(job)
                } else {
                    throwOrder(job)
                }
            }
            if (!outcome.ok && puffs.size < 60) byService[job.service]?.let { puffs += Puff(it.cx - 4, it.cy, 1.2f, "smoke") }
            return
        }
        // Nobody waits for an event's result: the tables and stalls themselves show how it went.
        if (job.async) return
        val parent = job.parent ?: return
        if (outcome.reason == Outcome.TOO_LATE) byService[job.service]?.let { popupAt(it, "Too late", Pal.GREY) }
        if (!outcome.ok && !job.abandoned) parent.pod?.let {
            annoy(it, 0.45f, "${job.service.name} answered ${outcome.code} ${outcome.reason} (ORD-${job.request.id})")
        }
        if (outcome.ok && job.service.spec.kind == StationKind.BAGGING) throwOrder(job)
        val a = byService[job.service] ?: return
        val b = byService[parent.service] ?: return
        val miss = outcome == Outcome.MISS
        val hit = outcome.ok && !miss && job.service.spec.cache != null
        if (hit) a.taking++ // the patty stays on screen until the cook is seen taking it
        val sprite = when {
            miss -> "plate" // nothing under the heat lamp: the caller goes to the grill next
            outcome.ok -> a.itemFor(parent.service)
            outcome.code == 500 -> "burnt"
            else -> "x"
        }
        val response = job.service.spec.api?.response?.name ?: "Response"
        val label = if (miss) "$response (miss)" else if (outcome.ok) response else "Status ${outcome.code}"
        afterWork(job) {
            if (hit) a.taking--
            if (miss) popupAt(a, "Miss", Pal.LIGHT)
            // back from whoever did the work (or off the rail, if it never got that far) to the instance waiting for it
            val (x0, y0) = podSpot(job.pod) ?: (a.cx to a.cy)
            fly(
                sprite, x0, y0, b, if (job.abandoned) 0.35f else 1f, job.service, parent.service, label,
                if (outcome.ok) Pal.GREEN else Pal.RED, job, outcome, dest = podSpot(parent.pod),
            )
            if (outcome.code == 500 && puffs.size < 60) puffs += Puff(a.cx - 4, a.cy, 1.2f, "smoke")
        }
    }

    /**
     * Runs [act] (sending what came of [job]) once [job]'s order has arrived. A quick call (the heat lamp answers in
     * a few milliseconds, while a ticket takes a moment to fly over) waits for its ticket to land; then the cook is
     * seen doing the work, and only then does the answer fly back.
     */
    private fun afterWork(job: Job, act: () -> Unit) {
        val order = flights.firstOrNull { it.job === job && it.outcome == null }
        if (order == null) return act()
        order.onLand += {
            val pod = job.pod
            if (pod == null || pod.state == PodState.GONE) {
                act()
            } else {
                showWorkUntil[pod] = animClock + workBeat() + 0.1f
                later += (animClock + workBeat()) to act
            }
        }
    }

    override fun onCacheStocked(cache: Service, cook: Job, kept: Int, binned: Int) {
        val lamp = byService[cache] ?: return
        val grill = byService[cook.service] ?: return
        lamp.inbound += kept
        afterWork(cook) {
            // the rest of the batch, one patty after another, from the cook to the heat lamp
            val (x0, y0) = podSpot(cook.pod) ?: (grill.cx to grill.cy)
            for (i in 0 until kept) {
                later += (animClock + i * 0.08f) to {
                    val f = fly("patty", x0, y0, lamp, 1f, cook.service, cache, "Set", Pal.GREEN, cook, Outcome.OK, dest = lamp.shelfSpot())
                    if (f == null) {
                        lamp.inbound--
                    } else {
                        f.stock = true
                        f.onLand += { lamp.inbound-- }
                    }
                }
            }
            if (binned > 0) {
                val full = cache.readyPods > 0 && cache.incident == null
                popupAt(if (full) lamp else grill, if (full) "Full: $binned binned" else "No lamp: $binned binned", Pal.LIGHT)
                if (puffs.size < 60) puffs += Puff(grill.cx - 4, grill.cy, 1.2f, "smoke")
            }
        }
    }

    override fun onCacheExpired(cache: Service, count: Int) {
        val lamp = byService[cache] ?: return
        popupAt(lamp, "$count stale", Pal.LIGHT)
        if (puffs.size < 60) puffs += Puff(lamp.x + 14f, lamp.y + 84f, 1.2f, "smoke")
    }

    override fun onCacheLost(cache: Service, count: Int) {
        val lamp = byService[cache] ?: return
        lamp.inbound = 0
        popupAt(lamp, "Restarted: $count lost", Pal.RED, force = true)
    }

    override fun onRequestFinished(request: Request) {
        // Packed, but the order failed further up (or the customer walked out): into the bin with it.
        if (request.outcome?.ok == false) {
            for (i in shelf.indices) if (shelf[i]?.reqId == request.id) binShelfItem(i)
        }
    }

    override fun onPublishScheduled(request: Request, service: Service, atMs: Double) {
        if (service.spec.kind != StationKind.HOUSEKEEPING || request.endpoint in restroomEndpoints) return
        val c = customers.firstOrNull { it.req === request } ?: pending.firstOrNull { it.req === request } ?: return
        c.dineIn = true
        c.eatUntil = atMs
    }

    override fun onTimeout(job: Job) {
        val parent = job.parent ?: return
        parent.pod?.let { annoy(it, 0.7f, "${job.service.name} took too long: gave up on it after ${secs(job.call.timeoutMs)} (ORD-${job.request.id})") }
        val sv = byService[parent.service] ?: return
        popupAt(sv, "Timeout", Pal.ORANGE)
    }

    // --- asynchronous orders over durable streams --------------------------------------------------

    override fun onStreamPublished(message: StreamMessage) {
        val to = byService[message.stream.consumer] ?: return
        val publisher = message.publisher ?: return
        val from = byService[publisher] ?: return
        val label = message.stream.spec.api?.request?.name ?: "Message"
        if (message.kind == MessageKind.REFUND) popupAt(from, "Refund", Pal.ORANGE, force = true)
        val tint = if (message.kind == MessageKind.REFUND) Pal.PINK else STREAM_TINT
        val (x0, y0) = podSpot(message.publisherPod) ?: (from.cx to from.cy)
        fly("ticket", x0, y0, to, 1f, publisher, message.stream.consumer, label, Pal.ORANGE, null, null, tint, message)
    }

    override fun onRedelivery(message: StreamMessage, reason: String) {
        val sv = byService[message.stream.consumer] ?: return
        popupAt(sv, if (reason.startsWith("No ACK")) "No ACK!" else "Redeliver", Pal.ORANGE)
    }

    override fun onMessageAcked(message: StreamMessage, job: Job?) {
        if (job == null || message.kind != MessageKind.LEG) return
        if (message.stale) {
            // cooked for an order that already went out without it (or a customer who left): wasted
            byService[message.stream.consumer]?.let { popupAt(it, "Wasted", Pal.GREY) }
            return
        }
        // the dish is done: off to the pass, where the bagging station collects the whole order
        val trail = message.request.trail ?: return
        val pass = sim.stream(trail.order.join).consumer
        val a = byService[message.stream.consumer] ?: return
        val b = byService[pass] ?: return
        val label = "${message.stream.name} ACK"
        val (x0, y0) = podSpot(job.pod) ?: (a.cx to a.cy)
        fly(a.item, x0, y0, b, 1f, message.stream.consumer, pass, label, Pal.GREEN, job, Outcome.OK, Color.WHITE, message)
    }

    override fun onDuplicate(message: StreamMessage, job: Job, deduped: Boolean) {
        val sv = byService[message.stream.consumer] ?: return
        if (deduped) {
            popupAt(sv, "Deduped", Pal.GREEN)
        } else {
            popupAt(sv, if (message.kind == MessageKind.REFUND) "Paid twice!" else "Duplicate!", Pal.RED, force = true)
            if (puffs.size < 60) puffs += Puff(sv.cx + 4, sv.cy, 1.0f, "smoke")
        }
    }

    override fun onRedrive(message: StreamMessage) {
        byService[message.stream.consumer]?.flash = 0.3f
    }

    override fun onDeadLetter(message: StreamMessage) {
        val sv = byService[message.stream.consumer] ?: return
        popupAt(sv, "Dead letter!", Pal.RED, force = true)
        sv.flash = 0.6f
    }

    override fun onShortCircuit(from: Service?, to: Service, caller: Job?) {
        if (caller != null && caller.request.id in tracked) refusedCalls[caller.id] = to
        val sv = byService[to] ?: return
        popupAt(sv, "CB open", Pal.RED)
    }

    override fun onBulkheadFull(caller: Job, to: Service) {
        if (caller.request.id in tracked) refusedCalls[caller.id] = to
        // at the caller: it's their own rule, and the thread it saved is theirs
        val sv = byService[caller.service] ?: return
        popupAt(sv, "Bulkhead", Pal.ORANGE)
    }

    override fun onPodChange(service: Service, pod: Pod, change: PodChange) {
        val sv = byService[service] ?: return
        if (pod.crew != null) {
            // a floor-crew server arriving to help, or going back to the floor
            if (!service.spec.crewOnly) when (change) {
                PodChange.ADDED -> popupAt(sv, "Help is here", Pal.PINK, force = true)
                PodChange.REMOVED -> popupAt(sv, "Thanks!", Pal.PINK, force = true)
                PodChange.CRASHED -> popupAt(sv, "KO!", Pal.RED, force = true)
                else -> Unit
            }
            return
        }
        val serverless = service.spec.serverless
        when (change) {
            PodChange.CRASHED -> {
                popupAt(sv, if (serverless) "Clogged!" else "KO!", Pal.RED, force = true)
                shake = 0.25f
            }
            PodChange.ADDED -> if (pod.state == PodState.STARTING) {
                popupAt(sv, if (serverless) "Lights on" else "Hired!", if (serverless) Pal.CYAN else Pal.GREEN, force = true)
            }
            PodChange.REMOVED -> popupAt(sv, if (serverless) "Lights off" else "Clocked out", Pal.LIGHT, force = true)
            PodChange.RESTARTING -> popupAt(sv, "Reboot", Pal.YELLOW, force = true)
            else -> Unit
        }
    }

    override fun onBreaker(service: Service, state: BreakerState) {
        byService[service]?.flash = 1f
    }

    override fun onIncident(service: Service, incident: Incident?) {
        byService[service]?.flash = 1.5f
        if (incident == Incident.POWER_OUTAGE) shake = 0.5f
    }

    override fun onLog(entry: LogEntry) {
        lastLog = entry
        tickerFlash = 1.5f
    }

    /**
     * Sends [sprite] flying from ([x0], [y0]) to the instance at [dest], or, without one, onto [b]'s rail. A message
     * going out ([outcome] null) then homes in on the instance that picked it up, if one did at once: the simulation
     * hands a call to a free worker (or a stream message to a consumer) only just after announcing it.
     */
    private fun fly(
        sprite: String,
        x0: Float,
        y0: Float,
        b: StationView,
        alpha: Float,
        from: Service,
        to: Service,
        label: String,
        labelColor: Color,
        job: Job?,
        outcome: Outcome?,
        tint: Color = Color.WHITE,
        message: StreamMessage? = null,
        dest: Pair<Float, Float>? = null,
    ): Flight? {
        if (flights.size > 300) return null
        // Slow the flights down a little more in schema mode so the labels can be read.
        val base = if (schemaMode) 1.8f else 0.9f
        val dur = (base / speedBoost()).coerceAtLeast(0.24f)
        val (x1, y1) = dest ?: ((b.cx + rnd.nextInt(9) - 4) to (b.cy + rnd.nextInt(5) - 2))
        val f = Flight(sprite, x0, y0, x1, y1, dur, alpha, from, to, label, labelColor, job, outcome, tint, message)
        f.aimed = dest != null || outcome != null
        flights += f
        return f
    }

    /** A message on its way out: aim it at the instance that took it, now that the simulation has handed it out. */
    private fun aim(f: Flight) {
        f.aimed = true
        val pod = f.job?.pod ?: f.message?.current?.pod
        podSpot(pod)?.let { (x, y) ->
            f.x1 = x
            f.y1 = y
        }
    }

    /**
     * Where [pod]'s worker is on screen (about chest high), to send messages from and catch them: a cashier at their
     * window, a cook at their spot, a floor-crew server wherever they have walked to, a restroom instance's stall.
     * Null when the instance isn't drawn (gone, or one more than there is room for).
     */
    private fun podSpot(pod: Pod?): Pair<Float, Float>? {
        if (pod == null || pod.state == PodState.GONE) return null
        pod.crew?.let { m -> return crewWalkers[m]?.let { it.x to it.y + 12f } }
        val svc = pod.service
        if (svc === sim.ingress) {
            val w = cashierWindow(pod)
            return if (w >= 0) cashierX to Layout.windowY(w) + 3f else null
        }
        val sv = byService[svc] ?: return null
        return when (sv.place) {
            Place.KITCHEN -> {
                val i = svc.pods.filter { it.state != PodState.GONE }.take(5).indexOf(pod)
                if (i >= 0) podX(sv, i) to podY(sv) + 12f else null
            }
            Place.RESTROOM -> stallOf[pod]?.let { (Layout.stallX(it) + 6f) to (Layout.STALL_DOOR_Y + 12f) }
            else -> null
        }
    }

    /** The window a gateway instance serves at (as [drawGateway] lays them out), or -1 if it has none. */
    private fun cashierWindow(pod: Pod): Int {
        val i = sim.ingress.pods.filter { it.state != PodState.GONE }.indexOf(pod)
        return if (i in 0 until windows()) i else -1
    }

    // --- housekeeping: chore events (bus a table, clean a stall) and the messes they are about -----

    private fun seatFree(i: Int) = seatTaken[i] == null && mess[i] == null

    private fun freeSeat(): Int {
        val free = seatTaken.indices.filter(::seatFree)
        return if (free.isEmpty()) -1 else free[rnd.nextInt(free.size)]
    }

    private fun releaseSeat(c: Customer) {
        if (c.seat >= 0 && seatTaken[c.seat] === c) seatTaken[c.seat] = null
        c.seat = -1
    }

    /** Where a seat's leftovers lie: on the table that seat faces (the bottom-left of the mess). */
    private fun messPos(seat: Int): Pair<Float, Float> {
        val (sx, sy) = Layout.seat(seat)
        return if ((seat / Layout.SEAT_COLS) % 2 == 0) (sx - 7f) to (sy + 18f) else (sx + 1f) to (sy - 1f)
    }

    /** Where a server stands to wipe a seat's table. */
    private fun wipeSpot(seat: Int): Pair<Float, Float> {
        val (sx, sy) = Layout.seat(seat)
        return if ((seat / Layout.SEAT_COLS) % 2 == 0) (sx + 3f) to sy else (sx - 3f) to sy
    }

    /** A dine-in customer got up: their table needs bussing, and the event to say so is [job]. */
    private fun tableVacated(job: Job) {
        val dv = dining ?: return
        val c = customers.firstOrNull { it.req === job.request && !it.removed }
        var seat = -1
        if (c != null) {
            seat = c.seat
            releaseSeat(c)
            c.dineIn = false
            if (c.stage == Stage.EAT) c.stage = Stage.EXIT
        }
        // Somebody we weren't watching (or who ate standing up) left a mess on whatever table was free.
        if (seat < 0 || !seatFree(seat)) seat = freeSeat()
        if (seat >= 0) {
            val m = Mess(seat, job, (job.request.id % 3).toInt(), animClock)
            mess[seat] = m
            messByJob[job.id] = m
        }
        // The customer only leaves the rubbish: the chore ticket comes from the cashier who served them (the gateway
        // publishes the event).
        val label = job.service.spec.api?.request?.name ?: "Event"
        val (sx, sy) = podSpot(job.parent?.pod) ?: (gateway.cx to gateway.cy)
        fly("ticket", sx, sy, dv, 1f, job.parent?.service ?: sim.ingress, job.service, label, Pal.CYAN, job, null)
    }

    private fun clearMess(seat: Int) {
        val m = mess[seat] ?: return
        mess[seat] = null
        m.job?.let { messByJob.remove(it.id) }
    }

    /** A restroom visit is over and the stall needs a once-over: the chore event is [job]. */
    private fun stallUsed(job: Job) {
        val dv = dining ?: return
        val stall = job.parent?.pod?.let { stallOf[it] } ?: -1
        val label = job.service.spec.api?.request?.name ?: "Event"
        val from = job.parent?.service ?: return
        // from the function instance itself: the stall
        val (sx, sy) = podSpot(job.parent?.pod) ?: ((restroom?.cx ?: 30f) to (restroom?.cy ?: 140f))
        if (stall >= 0 && stallMess[stall] == null) {
            val m = Mess(stall, job, 3, animClock, stall = true)
            stallMess[stall] = m
            messByJob[job.id] = m
        }
        fly("ticket", sx, sy, dv, 1f, from, job.service, label, Pal.CYAN, job, null)
    }

    private fun clearStall(i: Int) {
        val m = stallMess[i] ?: return
        stallMess[i] = null
        m.job?.let { messByJob.remove(it.id) }
    }

    // --- the pickup shelf: bagging cooks throw finished orders onto it ----------------------------

    /** Where a bagging cook's hands are (to throw from). */
    private fun handsOf(job: Job): Pair<Float, Float> {
        val sv = byService[job.service] ?: return gateway.cx to gateway.cy
        val pod = job.pod
        pod?.crew?.let { m -> crewWalkers[m]?.let { return (it.x - 8f) to (it.y + 11f) } }
        val i = if (pod == null) -1 else sv.service.pods.filter { it.state != PodState.GONE }.take(5).indexOf(pod)
        return if (i >= 0) (podX(sv, i) - 8f) to (podY(sv) + 11f) else (sv.cx to sv.cy)
    }

    private fun throwOrder(job: Job) {
        val (hx, hy) = handsOf(job)
        job.pod?.let { throwUntil[it] = animClock + (0.4f / speedBoost()).coerceAtLeast(0.15f) }
        val sprite = shelfSprite(job.request)
        val dur = (0.55f / speedBoost()).coerceAtLeast(0.15f)
        if (throws.size > 60) return
        if (job.abandoned || job.request.outcome?.ok == false) {
            // packed for somebody who already gave up: wasted work goes straight in the bin
            throws += Thrown(sprite, hx, hy, Layout.BIN_X + 1f, Layout.BIN_Y + 6f, dur, 18f, 1, job.request.id) { binPuff() }
            return
        }
        if (shelf.any { it?.reqId == job.request.id }) return
        val slot = shelf.indexOfFirst { it == null }
        if (slot < 0) return
        val item = ShelfItem(job.request.id, sprite, animClock)
        shelf[slot] = item
        val (sx, sy) = Layout.shelfSlot(slot)
        // an order taken with a number: call it out, if they are standing there waiting for it
        val waiting = customers.any { it.req === job.request && it.stage == Stage.NUMBER }
        if (job.message != null && waiting && popups.size < 80) addPopup(Popup("No.${orderNo(job.request)}!", sx - 8f, sy + 14f, Pal.YELLOW))
        throws += Thrown(sprite, hx, hy, sx, sy, dur, 16f, 1, job.request.id) { item.landed = true }
        throws += Thrown("receipt", hx, hy + 2f, sx + 5f, sy, dur * 1.3f, 24f, 2, -1) { item.receipt = true }
    }

    /** A second bag for an order that was already packed (a duplicate delivery): straight in the bin. */
    private fun binOrder(job: Job) {
        if (throws.size > 60) return
        val (hx, hy) = handsOf(job)
        val sprite = endpointItem[job.request.endpoint] ?: "bag"
        throws += Thrown(sprite, hx, hy, Layout.BIN_X + 1f, Layout.BIN_Y + 6f, (0.55f / speedBoost()).coerceAtLeast(0.15f), 18f, 2, job.request.id) { binPuff() }
    }

    private fun binShelfItem(slot: Int) {
        val item = shelf[slot] ?: return
        shelf[slot] = null
        if (!item.landed || throws.size > 60) return
        val (sx, sy) = Layout.shelfSlot(slot)
        throws += Thrown(item.sprite, sx, sy, Layout.BIN_X + 1f, Layout.BIN_Y + 6f, (0.4f / speedBoost()).coerceAtLeast(0.12f), 10f, 1, item.reqId) { binPuff() }
    }

    private fun binPuff() {
        if (puffs.size < 60) puffs += Puff(Layout.BIN_X, Layout.BIN_Y + 9f, 0.8f, "smoke")
    }

    private fun annoy(pod: Pod, amount: Float, why: String) {
        podAnger[pod] = ((podAnger[pod] ?: 0f) + amount).coerceAtMost(2.5f)
        annoyWhy[pod] = why
    }

    /**
     * Adds a popup in the first free line at or above its spot. All popups rise at the same speed, so one placed clear
     * of the others stays clear. With no free line nearby, a cosmetic popup is dropped; an [important] one goes in anyway.
     */
    private fun addPopup(p: Popup, important: Boolean = false) {
        fun width(q: Popup) = q.text.length * (if (q.font == Font.SMALL) 3.6f else 4.6f)
        val y0 = p.y
        for (i in 0 until if (important) 7 else 4) {
            p.y = y0 + i * 7f
            val clash = popups.any { o -> abs(o.y - p.y) < 6.5f && o.x < p.x + width(p) + 2f && p.x < o.x + width(o) + 2f }
            if (!clash) {
                popups += p
                return
            }
        }
        if (important) {
            p.y = y0
            popups += p
        }
    }

    private fun popupAt(sv: StationView, text: String, color: Color, force: Boolean = false) {
        if (!force && sv.popupCooldown > 0f) return
        if (popups.size > 80) return
        sv.popupCooldown = 0.5f
        val (px, py) = when (sv.place) {
            Place.COUNTER -> 150f to 200f + rnd.nextInt(60)
            // the left part only: the right end of that line has the cost readout
            Place.KITCHEN -> sv.x + 4f + rnd.nextInt(26) to sv.y + 60f
            Place.DINING -> 20f + rnd.nextInt(70) to 290f
            Place.RESTROOM -> sv.x + 2f + rnd.nextInt(14) to sv.y + 40f
        }
        addPopup(Popup(text, px, py, color), important = force)
    }

    // =========================================================================================
    // Controls
    // =========================================================================================

    fun selectNext(delta: Int) {
        val n = views.size + 1
        selected = ((selected + 1 + delta) % n + n) % n - 1
    }

    fun toggleIncident(kind: Incident) {
        val svc = selectedView.service
        sim.setIncident(svc, if (svc.incident == kind) null else kind)
    }

    fun clearIncident(everywhere: Boolean = false) {
        if (everywhere) sim.setIncidentEverywhere(null) else sim.setIncident(selectedView.service, null)
    }

    /** Failure mode [index] (0-based, as numbered in the menu) on the selected station, or on all of them. */
    fun applyFailure(index: Int, everywhere: Boolean) {
        val incident = Incident.entries.getOrNull(index) ?: return
        if (everywhere) sim.setIncidentEverywhere(incident) else toggleIncident(incident)
        failureMenu = false
    }

    /** While paused: advance the world by 100 ms of simulated time. */
    fun step() {
        if (!paused) return
        paused = false
        // exactly 100 ms of simulated time, animated in small frames so flights and customers keep up
        val total = (0.1 / speed).toFloat()
        val n = ceil(total / 0.05f).toInt().coerceAtLeast(1)
        repeat(n) { update(total / n) }
        paused = true
    }
    fun killPod() = sim.killPod(selectedView.service)

    /** Puts the selected station's dead letters (or everybody's) back on their streams. */
    fun redrive(everywhere: Boolean) {
        val targets = if (everywhere) sim.services.filter { sim.streamsOf(it).isNotEmpty() } else listOf(selectedView.service)
        var total = 0
        for (svc in targets) {
            val n = sim.redrive(svc)
            if (n == 0) continue
            total += n
            byService[svc]?.let { popupAt(it, "Redrive ×$n", Pal.GREEN, force = true) }
        }
        if (total == 0) {
            sim.log(Severity.INFO, if (everywhere) "No dead letters anywhere to redrive" else "${selectedView.service.name} has no dead letters to redrive")
        }
    }
    fun scaleUp() = sim.scaleUp(selectedView.service)
    fun scaleDown() = sim.scaleDown(selectedView.service)

    fun changeTraffic(delta: Double) {
        config.baseRps = (config.baseRps + delta).coerceIn(0.0, 80.0)
        loadDialTurnedAt = time // logged once it stops turning, not at every notch of a held key
    }

    /** When the load dial last moved (scene time), or -1 once that's in the log. */
    private var loadDialTurnedAt = -1f

    /** One notch of the load dial: 1 customer per second. */
    fun loadUp() = changeTraffic(1.0)
    fun loadDown() = changeTraffic(-1.0)

    private fun loadText() = if (config.baseRps % 1.0 == 0.0) "%.0f".format(config.baseRps) else "%.1f".format(config.baseRps)

    fun toggleTrace() {
        traceMode = !traceMode
        sim.log(Severity.INFO, if (traceMode) "Trace mode: every message carries its customer's face" else "Trace mode off")
    }

    /** Flips a setting; [price], if given, is what turning it on costs (nothing is free). */
    fun toggle(name: String, get: () -> Boolean, price: String? = null, set: (Boolean) -> Unit) {
        set(!get())
        val cost = if (get() && price != null) ". The price: $price" else ""
        sim.log(if (get()) Severity.GOOD else Severity.WARN, "$name ${if (get()) "Enabled" else "Disabled"}$cost")
    }

    fun click(px: Float, py: Float, shift: Boolean = false) {
        if (failureMenu) {
            val row = menuRowAt(px, py)
            if (row >= 0) applyFailure(row, shift) else failureMenu = false
            return
        }
        if (gateway.contains(px, py)) {
            selected = -1
            return
        }
        views.indexOfFirst { it.contains(px, py) }.takeIf { it >= 0 }?.let { selected = it }
    }

    /** How fast things move on screen (walking, flying, throwing): half pace at the default speed, faster when time runs faster. */
    private fun speedBoost(): Float = (speed / 0.25).toFloat().coerceIn(0.5f, 6f)

    // =========================================================================================
    // Update
    // =========================================================================================

    fun update(dt: Float) {
        time += dt
        introLeft = (introLeft - dt).coerceAtLeast(0f)
        if (loadDialTurnedAt >= 0f && time - loadDialTurnedAt > 0.4f) {
            loadDialTurnedAt = -1f
            sim.log(Severity.INFO, "Load dial set to ${loadText()} customers per second")
        }
        // Inspection mode: the whole world freezes so things can be hovered.
        if (paused) return
        animClock += dt
        for (svc in sim.services) for (pod in svc.pods) {
            if (pod.state == PodState.READY && pod.jobs.isEmpty()) idleSince.putIfAbsent(pod, animClock) else idleSince.remove(pod)
        }
        podAnger.replaceAll { _, v -> v - dt * 0.45f }
        podAnger.values.removeIf { it <= 0f }
        annoyWhy.keys.retainAll(podAnger.keys)
        if ((animClock % 2f) < dt) {
            podLooks.keys.removeIf { it.state == PodState.GONE }
            rookieLooks.keys.removeIf { it.state != PodState.STARTING }
            throwUntil.keys.removeIf { it.state == PodState.GONE }
            showWorkUntil.values.removeIf { it < animClock }
        }
        sim.advance(dt * 1000.0 * speed)
        log.tick()
        if (traceLooks.size > 1500) {
            val live = HashSet<Long>()
            customers.forEach { live += it.req.id }
            sim.activeRequests.forEach { live += it.id }
            flights.forEach { live += it.request.id }
            traceLooks.keys.retainAll(live)
        }
        watchTheBudget()
        hiScore = maxOf(hiScore, sim.score)

        tickerFlash = (tickerFlash - dt).coerceAtLeast(0f)
        shake = (shake - dt).coerceAtLeast(0f)
        for (s in views) {
            s.flash = (s.flash - dt).coerceAtLeast(0f)
            s.popupCooldown -= dt
        }
        gateway.flash = (gateway.flash - dt).coerceAtLeast(0f)
        gateway.popupCooldown -= dt

        val landed = ArrayList<() -> Unit>()
        flights.removeAll { f ->
            if (!f.aimed) aim(f)
            f.t += dt
            val done = f.t >= f.duration
            if (done) landed += f.onLand
            done
        }
        val due = ArrayList<() -> Unit>()
        later.removeAll { (at, act) -> (at <= animClock).also { if (it) due += act } }
        // after the loops: these send new flights
        landed.forEach { it() }
        due.forEach { it() }
        popups.removeAll { p ->
            p.life -= dt
            p.y += 14 * dt
            p.life <= 0
        }
        puffs.removeAll { p ->
            p.life -= dt
            p.y += 10 * dt
            p.x += sin(p.life * 6) * 0.2f
            p.life <= 0
        }

        throws.removeAll { t ->
            t.t += dt
            if (t.t >= t.dur) t.onLand()
            t.t >= t.dur
        }
        for (i in shelf.indices) {
            val item = shelf[i] ?: continue
            if (item.landed && animClock - item.at > 20f) shelf[i] = null // nobody came for it
        }
        updateMesses()
        updateRestroom()
        updateWaiting()
        updateCrew(dt)

        // Customers walk at a pace that keeps up with the simulation speed.
        customers += pending
        pending.clear()
        val lineIndex = HashMap<Long, Int>()
        sim.ingress.queue.forEachIndexed { i, j -> lineIndex[j.request.id] = i }
        for (c in customers) updateCustomer(c, dt, lineIndex)
        customers.removeAll { c ->
            if (c.removed) {
                releaseSeat(c)
                tracked -= c.req.id
                requestJobs.remove(c.req.id)?.forEach {
                    childJobs.remove(it.id)
                    refusedCalls.remove(it.id)
                }
            }
            c.removed
        }
    }

    /** Messes on tables and in stalls: cleaned (sparkle), or lost with their chore (flies). */
    private fun updateMesses() {
        fun settle(m: Mess, x: Float, y: Float, clear: () -> Unit): Boolean {
            val job = m.job
            if (job != null && job.state == JobState.DONE && m.lostAt < 0f) {
                if (job.outcome?.ok == true) {
                    clear()
                    if (puffs.size < 60) puffs += Puff(x + 1f, y + 1f, 0.8f, "sparkle")
                    return true
                }
                // Fire-and-forget: a rejected or crashed chore event is simply gone. Nobody is coming.
                m.lostAt = animClock
                lostEvents++
                if (popups.size < 80) addPopup(Popup("Lost", x - 4f, y + 6f, Pal.RED))
            }
            if (m.lostAt >= 0f && animClock - m.lostAt > 20f) clear() // somebody finally sighed and cleaned it
            return false
        }
        for (i in mess.indices) {
            val m = mess[i] ?: continue
            val (mx, my) = messPos(i)
            settle(m, mx, my) { clearMess(i) }
        }
        for (i in stallMess.indices) {
            val m = stallMess[i] ?: continue
            val (mx, my) = Layout.mopSpot(i)
            settle(m, mx - 3f, my + 8f) { clearStall(i) }
        }
    }

    /**
     * Floor-crew servers walk to wherever the simulation sent them: a congested station (into one of
     * its cook spots, or a till), a dirty table or stall, or back to the floor. Crossing between the
     * lobby and the kitchen goes through the gap at the end of the counter.
     */
    private fun updateCrew(dt: Float) {
        for ((i, m) in sim.crew.withIndex()) {
            val w = crewWalkers[m] ?: continue
            val pod = m.pod
            val (tx, ty) = crewTarget(i, m, pod)
            val lobbySide = w.x < Layout.PASS_X - 0.5f
            val targetLobby = tx < Layout.PASS_X - 0.5f
            val arrived = if (lobbySide != targetLobby && abs(w.x - Layout.PASS_X) > 0.5f) {
                moveTo(w, Layout.PASS_X, Layout.PASS_Y, dt, 1.3f)
                false
            } else {
                moveTo(w, tx, ty, dt, 1.3f)
            }
            if (arrived && pod == null) w.faceLeft = true // at the counter, facing the customers
            if (arrived && pod != null) {
                val target = choreOf(pod)
                w.faceLeft = when {
                    target == null -> pod.id % 2 == 0
                    target.stall -> false
                    else -> (target.seat / Layout.SEAT_COLS) % 2 == 0
                }
            }
        }
    }

    /** The mess the chore [pod] is working on, if any. */
    private fun choreOf(pod: Pod): Mess? = pod.jobs.firstOrNull { it.state == JobState.PROCESSING }?.let { messByJob[it.id] }

    /**
     * Where a free floor-crew server waits: behind the counter, at the first cashier windows the gateway isn't
     * using (or squeezed in by the pickup end if every window is staffed).
     */
    private fun crewHome(i: Int): Pair<Float, Float> {
        val slot = sim.ingress.activePods.coerceIn(1, Layout.MAX_WINDOWS) + i
        return if (slot < Layout.MAX_WINDOWS) cashierX to (Layout.windowY(slot) - 9f) else (cashierX + 4f) to (30f + (slot - Layout.MAX_WINDOWS) * 6f)
    }

    private fun crewTarget(i: Int, m: CrewMember, pod: Pod?): Pair<Float, Float> {
        val home = crewHome(i)
        if (pod == null || pod.state == PodState.GONE) return home
        val svc = pod.service
        if (svc.spec.crewOnly) {
            val mess = choreOf(pod) ?: return home
            return if (mess.stall) Layout.mopSpot(mess.seat) else wipeSpot(mess.seat)
        }
        val pods = svc.pods.filter { it.state != PodState.GONE }
        val idx = pods.indexOf(pod).coerceAtLeast(0)
        if (svc === sim.ingress) {
            val n = windows()
            return if (idx < n) cashierX to (Layout.windowY(idx) - 9f) else (cashierX + 4f) to (Layout.windowY(n - 1) - 30f)
        }
        val sv = byService[svc] ?: return home
        if (sv.place != Place.KITCHEN) return home
        return if (idx < 5) podX(sv, idx) to podY(sv) else (podX(sv, 4) + 5f) to podY(sv)
    }

    private fun crewRole(pod: Pod?): String = when {
        pod == null || pod.state == PodState.GONE -> "server"
        pod.service === sim.ingress -> "cashier"
        pod.service.spec.crewOnly -> "busser"
        else -> "chef"
    }

    private fun crewLook(m: CrewMember, role: String): Look {
        val base = crewLooks.getValue(m)
        return roleLooks.getOrPut("${m.id}:$role") { Folks.inRole(base, role) }
    }

    private fun updateRestroom() {
        val rv = restroom ?: return
        // every instance gets a stall (the function has a concurrency limit of three)
        stallOf.keys.removeIf { it.state == PodState.GONE }
        for (pod in rv.service.pods) {
            if (pod.state == PodState.GONE || pod in stallOf) continue
            val used = stallOf.values.toSet()
            (0 until Layout.STALLS).firstOrNull { it !in used }?.let { stallOf[pod] = it }
        }
        // the queue outside the door, in order of arrival
        wcQueue.clear()
        var n = 0
        for (c in customers.sortedBy { it.req.id }) {
            if (c.stage != Stage.RESTROOM) continue
            val job = lavatoryJob(c)
            if (job == null || job.state == JobState.QUEUED) wcQueue[c.req.id] = n++
        }
    }

    /** Customers holding an order number line up near the shelf in order of arrival. */
    private fun updateWaiting() {
        waitSlot.clear()
        approachRank.clear()
        var n = 0
        var m = 0
        for (c in customers.sortedBy { it.req.id }) {
            if (c.stage == Stage.NUMBER) waitSlot[c.req.id] = n++
            if (c.req.walkingIn) approachRank[c.req.id] = m++
        }
    }

    private fun lavatoryJob(c: Customer): Job? {
        val svc = restroom?.service ?: return null
        return requestJobs[c.req.id]?.lastOrNull { it.service === svc }
    }

    private fun moveTo(c: Walker, tx: Float, ty: Float, dt: Float, speedMul: Float = 1f): Boolean {
        val dx = tx - c.x
        val dy = ty - c.y
        val d = sqrt(dx * dx + dy * dy)
        val step = WALK_PX_PER_S * speedBoost() * speedMul * dt
        if (d <= step || d < 0.5f) {
            c.x = tx
            c.y = ty
            c.moving = false
            return true
        }
        c.x += dx / d * step
        c.y += dy / d * step
        c.moving = true
        if (abs(dx) > 0.5f) c.faceLeft = dx < 0
        c.walk += dt * 8 * speedBoost()
        return false
    }

    private fun windows() = sim.ingress.activePods.coerceIn(1, Layout.MAX_WINDOWS)

    private fun resolve(c: Customer) {
        val o = c.req.outcome ?: return
        // dine-in customers keep their table for after the pickup
        if (!(o.ok && c.dineIn)) releaseSeat(c)
        c.dwell = 0f
        if (o.ok && c.wc) {
            c.stage = Stage.EXIT
        } else if (o.ok) {
            c.stage = Stage.PICKUP
        } else {
            c.stage = Stage.ANGRY
            c.bubble = o.code.toString()
            voucherPopup(c)
        }
    }

    /** An angry customer leaves with a voucher, and the till is that much lighter. */
    private fun voucherPopup(c: Customer) {
        if (popups.size < 80) addPopup(Popup("−${sim.topology.pricing.voucher}¢", c.x + 6f, c.y + 20f, Pal.RED))
    }

    /** The window of the cashier who serves [c] (once the gateway has given them one), else one to head for. */
    private fun windowSpot(c: Customer, cashier: Pod? = c.req.rootJob?.pod): Pair<Float, Float> {
        val w = cashier?.let(::cashierWindow) ?: -1
        if (w >= 0) c.window = w else if (c.window < 0 || c.window >= windows()) c.window = (c.req.id % windows()).toInt()
        return 150f to Layout.windowY(c.window) - 8f
    }

    /**
     * Where a customer still walking in heads: the window of the cashier the gateway will give them (the least busy
     * one, once those walking in ahead have theirs), or the back of the line if every cashier will be full. Only a
     * guess, made again every frame: the simulation decides when they arrive.
     */
    private fun approachSpot(c: Customer): Pair<Float, Float> {
        val gw = sim.ingress
        val rank = approachRank[c.req.id] ?: 0
        val ahead = HashMap<Pod, Int>()
        fun load(p: Pod) = p.jobs.size + (ahead[p] ?: 0)
        var cashier: Pod? = null
        if (gw.queue.isEmpty()) {
            for (k in 0..rank) {
                cashier = gw.pods.filter { it.state == PodState.READY && load(it) + it.leaked < gw.spec.workersPerPod }.minByOrNull(::load)
                if (cashier == null) break
                ahead[cashier] = (ahead[cashier] ?: 0) + 1
            }
        }
        if (cashier != null) return windowSpot(c, cashier)
        val free = if (gw.queue.isEmpty()) gw.pods.sumOf { if (it.state == PodState.READY) (gw.spec.workersPerPod - it.jobs.size - it.leaked).coerceAtLeast(0) else 0 } else 0
        return Layout.lineSlot(gw.queue.size + (rank - free).coerceAtLeast(0))
    }

    /** A pace for [moveTo] that brings a customer walking in to ([tx], [ty]) just as their request reaches the counter. */
    private fun walkInPace(c: Customer, tx: Float, ty: Float): Float {
        val dist = if (c.stage == Stage.ENTER) (14f - c.x) + hypot(tx - 14f, ty - c.y) else hypot(tx - c.x, ty - c.y)
        val realLeft = ((c.req.arrivedAt - sim.now) / 1000.0 / speed).toFloat()
        if (realLeft < 0.05f) return 2.5f
        return (dist / realLeft / (WALK_PX_PER_S * speedBoost())).coerceIn(0.3f, 2.5f)
    }

    private fun updateCustomer(c: Customer, dt: Float, lineIndex: Map<Long, Int>) {
        val req = c.req
        // At the counter, or in line for it (once the request is there; until then they are still walking in).
        fun atCounter() = if (req.outcome == null && lineIndex.containsKey(req.id)) Stage.LINE else Stage.COUNTER
        when (c.stage) {
            Stage.ENTER -> {
                val pace = if (req.walkingIn) approachSpot(c).let { (tx, ty) -> walkInPace(c, tx, ty) } else 1f
                if (moveTo(c, 14f, c.y, dt, pace)) {
                    c.stage = when {
                        req.outcome?.code == 429 -> {
                            c.bubble = "429"
                            voucherPopup(c)
                            Stage.BOUNCED
                        }
                        req.walkingIn -> Stage.APPROACH
                        else -> atCounter()
                    }
                }
            }
            Stage.APPROACH -> if (req.walkingIn) {
                val (tx, ty) = approachSpot(c)
                moveTo(c, tx, ty, dt, walkInPace(c, tx, ty))
            } else {
                c.stage = atCounter()
            }
            Stage.LINE -> {
                val idx = lineIndex[req.id]
                if (idx != null) {
                    val (lx, ly) = Layout.lineSlot(idx)
                    moveTo(c, lx, ly, dt)
                } else if (req.outcome != null) {
                    resolve(c)
                } else {
                    c.stage = Stage.COUNTER
                }
            }
            Stage.COUNTER -> {
                val (wx, wy) = windowSpot(c)
                if (moveTo(c, wx, wy, dt)) {
                    c.dwell += dt * speedBoost()
                    if (c.dwell > 0.35f) {
                        if (req.outcome != null) {
                            resolve(c)
                        } else if (req.accepted) {
                            c.stage = Stage.NUMBER
                            if (popups.size < 80) addPopup(Popup("202 no.${orderNo(req)}", c.x - 20f, c.y + 27f, Pal.CYAN))
                        } else if (c.wc) {
                            c.stage = Stage.RESTROOM
                        } else if (req.endpoint.asyncOrder != null) {
                            // paying at the counter: stays put until the order number (202) comes
                        } else {
                            c.seat = freeSeat()
                            if (c.seat >= 0) seatTaken[c.seat] = c
                            c.stage = Stage.SEAT
                        }
                    }
                }
            }
            Stage.SEAT -> {
                if (c.seat >= 0) {
                    val (sx, sy) = Layout.seat(c.seat)
                    moveTo(c, sx, sy, dt)
                } else {
                    moveTo(c, 60f + (req.id % 70).toFloat(), 168f, dt)
                }
                if (req.outcome != null) {
                    resolve(c)
                } else if (req.accepted) {
                    releaseSeat(c)
                    c.stage = Stage.NUMBER
                }
            }
            Stage.NUMBER -> {
                if (req.outcome != null) return resolve(c)
                val (wx, wy) = Layout.waitSpot(waitSlot[req.id] ?: 0)
                moveTo(c, wx, wy, dt)
            }
            Stage.PICKUP -> if (moveTo(c, Layout.PICKUP_X, Layout.PICKUP_Y + (req.id % 6).toFloat(), dt)) {
                // grab the order off the shelf (waiting a moment if it is still in the air)
                val slot = shelf.indexOfFirst { it?.reqId == req.id }
                val item = if (slot >= 0) shelf[slot] else null
                c.dwell += dt * speedBoost()
                if (item != null && !item.landed && c.dwell < 1.5f) return
                if (item == null && c.dwell < 0.4f) return
                if (slot >= 0) shelf[slot] = null
                c.carry = item?.sprite ?: endpointItem[req.endpoint] ?: "bag"
                val o = req.outcome!!
                val paid = "+${sim.topology.pricing.pays(o.code, req.degraded, req.latencyMs)}¢"
                val (txt, col) = when {
                    o.code == 206 -> "$paid no ${missingDishes(req).joinToString("+")}" to Pal.ORANGE
                    o.code == 203 -> "$paid no ${missingDishes(req).joinToString("+").ifEmpty { "soda" }}" to Pal.ORANGE
                    req.latencyMs < sim.topology.pricing.fastMs -> paid to Pal.YELLOW
                    else -> paid to Pal.WHITE
                }
                if (popups.size < 80) addPopup(Popup(txt, c.x - 4, c.y + 18, col), important = o.code == 206)
                c.stage = if (c.dineIn) Stage.EAT else Stage.EXIT
            }
            Stage.EAT -> {
                if (c.seat < 0) {
                    c.seat = freeSeat()
                    if (c.seat >= 0) seatTaken[c.seat] = c
                }
                if (c.seat >= 0) {
                    val (sx, sy) = Layout.seat(c.seat)
                    moveTo(c, sx, sy, dt)
                } else {
                    moveTo(c, 60f + (req.id % 70).toFloat(), 168f, dt)
                }
                // The TableVacated event normally ends the meal; this is just a safety net.
                if (!c.eatUntil.isNaN() && sim.now > c.eatUntil + 1_000) {
                    releaseSeat(c)
                    c.stage = Stage.EXIT
                }
            }
            Stage.RESTROOM -> {
                if (req.outcome != null) return resolve(c)
                val job = lavatoryJob(c)
                val stall = job?.takeIf { it.state == JobState.PROCESSING }?.pod?.let { stallOf[it] }
                if (stall != null) {
                    if (moveTo(c, Layout.stallX(stall) + 6.5f, Layout.STALL_FEET_Y, dt)) {
                        c.stall = stall
                        c.stage = Stage.STALL
                    }
                } else {
                    val (wx, wy) = Layout.wcSpot((wcQueue[req.id] ?: 0).coerceAtMost(5))
                    moveTo(c, wx, wy, dt)
                }
            }
            Stage.STALL -> if (req.outcome != null) {
                c.stall = -1
                resolve(c)
            }
            Stage.ANGRY -> {
                c.stage = Stage.EXIT
            }
            Stage.BOUNCED -> {
                c.dwell += dt * speedBoost()
                if (c.dwell > 0.6f) c.stage = Stage.EXIT
            }
            Stage.EXIT -> {
                val angry = req.outcome?.ok == false
                val mul = if (angry) 1.6f else 1f
                if (c.x > 20f) {
                    moveTo(c, 18f, Layout.DOOR_Y + 8f, dt, mul)
                } else if (moveTo(c, -16f, Layout.DOOR_Y + 8f, dt, mul)) {
                    c.removed = true
                }
            }
        }
    }

    // =========================================================================================
    // Drawing
    // =========================================================================================

    fun draw(g: Gfx) {
        val sx = if (shake > 0 && !paused) (rnd.nextInt(3) - 1).toFloat() else 0f
        g.batch.transformMatrix = shakeMatrix.idt().translate(sx, 0f, 0f)
        g.rect(0, 0, VW, VH, Pal.NIGHT)
        if (logMode) {
            g.batch.transformMatrix = shakeMatrix.idt()
            log.draw(g, if (selected >= 0) selectedView.service else null)
            drawHud(g)
            drawHint(g)
            drawTicker(g)
            drawIntro(g)
            if (failureMenu) drawFailureMenu(g)
            if (showHelp) drawHelp(g)
            return
        }
        drawLobby(g)
        for (s in stations) drawStation(g, s)
        drawGateway(g)
        if (showGraph) drawGraph(g)
        if (schemaMode) drawGraph(g, onlyFor = selectedView.service)
        drawSelection(g)
        drawCustomers(g)
        val focus = selectedView.service
        for (f in flights) {
            if (f.t < 0f) continue // waiting to leave
            val t = (f.t / f.duration).coerceIn(0f, 1f)
            val (x, y) = flightPos(f)
            val involved = f.from === focus || f.to === focus
            val a = if (schemaMode && !involved) f.alpha * 0.2f else f.alpha
            g.sprite(f.sprite, x - g.width(f.sprite) / 2f, y - g.height(f.sprite) / 2f, alpha = a, tint = f.tint)
            if (traceMode) traceTag(g, f.request, x, y, a)
            // Label only mid-flight, so busy hubs don't drown in text at the endpoints.
            if (schemaMode && involved && t in 0.12f..0.88f) {
                val w = g.textWidth(f.label, Font.SMALL)
                val lx = (x - w / 2f).coerceIn(Layout.LOBBY_W + 2f, VW - w - 2f)
                g.rect(lx - 1, y + 5, w + 2f, 7f, Pal.BLACK, 0.75f * f.alpha)
                g.text(f.label, lx, y + 6, f.labelColor, Font.SMALL, alpha = f.alpha)
            }
        }
        for (t in throws) {
            val p = (t.t / t.dur).coerceIn(0f, 1f)
            val x = t.x0 + (t.x1 - t.x0) * p
            val y = t.y0 + (t.y1 - t.y0) * p + t.height * 4f * p * (1 - p)
            g.sprite(t.sprite, x, y, rotation = 360f * t.spins * p)
            if (traceMode && t.reqId >= 0) traceTag(g, t.reqId, x + 3f, y + 3f, 1f)
        }
        if (schemaMode) drawSchemaPanel(g)
        if (showGraph) drawMapLegend(g)
        for (p in puffs) g.sprite(p.sprite, p.x, p.y, alpha = (p.life / 1.2f).coerceIn(0f, 1f))
        for (p in popups) {
            val a = (p.life / 0.4f).coerceIn(0f, 1f)
            g.text(p.text, p.x, p.y, p.color, p.font, alpha = a, shadow = Pal.BLACK)
        }
        g.batch.transformMatrix = shakeMatrix.idt()
        drawHud(g)
        drawHint(g)
        drawTicker(g)
        drawIntro(g)
        if (failureMenu) drawFailureMenu(g)
        if (showHelp) drawHelp(g)
        else if (paused && !failureMenu) drawInspection(g)
    }

    /** Centre of a flying message: eased along the path with a little arc. */
    private fun flightPos(f: Flight): Pair<Float, Float> {
        val t = (f.t / f.duration).coerceIn(0f, 1f)
        val e = t * t * (3 - 2 * t)
        val x = f.x0 + (f.x1 - f.x0) * e
        val arc = 4f * t * (1 - t) * (14f + abs(f.x1 - f.x0) * 0.08f)
        return x to (f.y0 + (f.y1 - f.y0) * e + arc)
    }

    private fun blink(hz: Float = 2f) = ((time * hz).toInt() % 2) == 0

    private fun drawLobby(g: Gfx) {
        val top = Layout.MAIN_TOP
        // diner floor
        var ty = Layout.MAIN_Y
        while (ty < top) {
            var tx = 0
            while (tx < Layout.LOBBY_W) {
                g.rect(tx, ty, 10, 10, if (((tx + ty) / 10) % 2 == 0) Pal.TILE_A else Pal.TILE_B)
                tx += 10
            }
            ty += 10
        }
        // walls
        g.rect(0, top - 16, Layout.LOBBY_W, 16, Pal.MAROON)
        g.rect(0, top - 17, Layout.LOBBY_W, 1, Pal.RED)
        g.rect(0, Layout.MAIN_Y, 4, top - Layout.MAIN_Y, Pal.MAROON)
        // neon sign
        val neon = if (blink(0.7f) || sim.budget.fraction > 0.2) Pal.YELLOW else Pal.ORANGE
        g.text("Lil'Burg", 12f, top - 12f, neon, shadow = Pal.RED)
        g.sprite("burger", 64f, top - 13f)
        g.text("Open 24/7", 80f, top - 11f, if (blink(1f)) Pal.CYAN else Pal.BLUE, Font.SMALL)
        // door
        g.rect(0, Layout.DOOR_Y, 4, Layout.DOOR_H, Pal.NIGHT)
        g.rect(4, Layout.DOOR_Y, 2, Layout.DOOR_H, Pal.ORANGE, 0.6f)
        g.text("In/out", 6f, Layout.DOOR_Y + Layout.DOOR_H + 3f, Pal.LIGHT, Font.SMALL)
        // rate limiter bouncer or welcome mat
        if (config.rateLimiterEnabled) {
            val bouncing = customers.any { it.stage == Stage.BOUNCED }
            val a = animClock
            Folks.draw(
                g, bouncer, if (bouncing && ((a * 6).toInt() and 1) == 0) Legs.TAP else Legs.STAND,
                if (bouncing) (if (((a * 5).toInt() and 1) == 0) Arms.FIST_A else Arms.FIST_B) else Arms.CROSS,
                if (bouncing) Face.ANGRY else Face.NEUTRAL, 24f, Layout.DOOR_Y + Layout.DOOR_H + 2f,
                flip = ((a / 2.5f).toInt() and 1) == 1,
            )
            g.text("Limit %.0f/s".format(config.rateLimitRps), 38f, Layout.DOOR_Y + Layout.DOOR_H + 12f, Pal.RED, Font.SMALL)
        } else {
            g.rect(8, Layout.DOOR_Y + 2, 6, Layout.DOOR_H - 4, Pal.DGREEN, 0.6f)
        }
        // tables in the dining room (each one seats a row on either side)
        for (r in 0 until Layout.SEAT_ROWS) {
            val (_, y) = Layout.seat(r * Layout.SEAT_COLS)
            if (r % 2 == 0) {
                g.rect(10, y.toInt() + 15, 132, 3, Pal.WOOD)
                g.rect(10, y.toInt() + 14, 132, 1, Pal.WOOD_D)
            }
        }
        drawDining(g)
        drawRestroom(g)
        // queue rope between the order line rows
        g.text("Order line", 100f, 168f, Pal.LAVENDER, Font.SMALL, alpha = 0.7f)
        for (r in 0 until 5) {
            val ry = 147 - r * 14
            for (i in 0 until Layout.LINE_COLS - 1) g.rect(65 + i * 14, ry, 1, 5, Pal.YELLOW, 0.35f)
            g.rect(65, ry + 4, 71, 1, Pal.RED, 0.25f)
        }
        // counter
        g.rect(Layout.COUNTER_X, Layout.COUNTER_BOTTOM, Layout.COUNTER_W, Layout.COUNTER_TOP - Layout.COUNTER_BOTTOM, Pal.LIGHT)
        g.rect(Layout.COUNTER_X, Layout.COUNTER_BOTTOM, 2, Layout.COUNTER_TOP - Layout.COUNTER_BOTTOM, Pal.WHITE)
        g.rect(Layout.COUNTER_X + Layout.COUNTER_W - 2, Layout.COUNTER_BOTTOM, 2, Layout.COUNTER_TOP - Layout.COUNTER_BOTTOM, Pal.GREY)
        g.rect(Layout.COUNTER_X, Layout.COUNTER_BOTTOM, Layout.COUNTER_W, 20, Pal.YELLOW)
        drawPickupShelf(g)
    }

    /** The pass: three steel shelves the bagging cooks throw finished orders onto, and a bin. */
    private fun drawPickupShelf(g: Gfx) {
        g.text("Pickup", 136f, 23f, Pal.YELLOW, Font.SMALL, alpha = 0.8f)
        g.rect(161, 24, 1, 39, Pal.GREY)
        g.rect(188, 24, 1, 39, Pal.GREY)
        for (level in 0 until 3) {
            val y = 28 + level * 12
            g.rect(160, y, 30, 2, Pal.LIGHT)
            g.rect(160, y - 1, 30, 1, Pal.GREY)
        }
        // heat lamp glow over the top shelf
        g.rect(161, 54, 27, 9, Pal.ORANGE, 0.06f)
        g.rect(166, 63, 17, 2, Pal.GREY)
        for (i in shelf.indices) {
            val item = shelf[i] ?: continue
            if (!item.landed) continue
            val (x, y) = Layout.shelfSlot(i)
            val fade = (1f - (animClock - item.at - 18f) / 2f).coerceIn(0f, 1f)
            if (item.receipt) g.sprite("receipt", x + 5f, y, alpha = fade)
            g.sprite(item.sprite, x, y, alpha = fade)
        }
        if (traceMode) for (i in shelf.indices) {
            val item = shelf[i]?.takeIf { it.landed } ?: continue
            val (x, y) = Layout.shelfSlot(i)
            traceFace(g, item.reqId, x + 1f, y + 9f, 1f)
        }
        // the bin
        val bx = Layout.BIN_X
        val by = Layout.BIN_Y
        g.rect(bx + 1, by, 7f, 9f, Pal.GREY)
        g.rect(bx + 2, by + 1, 1f, 7f, Pal.LIGHT, 0.5f)
        g.rect(bx + 5, by + 1, 1f, 7f, Pal.LIGHT, 0.5f)
        g.rect(bx, by + 9, 9f, 1f, Pal.LIGHT)
    }

    private fun stationBorder(sv: StationView): Color = when {
        sv.flash > 0 && blink(8f) -> Pal.WHITE
        sv.service.incident != null -> Pal.RED
        sv.service.breaker.state == BreakerState.OPEN && config.circuitBreakersEnabled -> Pal.ORANGE
        else -> Pal.GREY
    }

    /** Share of the tables and stalls that are fit to use. */
    private fun tidiness(): Float = 1f - (mess.count { it != null } + stallMess.count { it != null }).toFloat() / (mess.size + stallMess.size)

    private fun drawDining(g: Gfx) {
        val dv = dining ?: return
        val svc = dv.service
        // leftovers on the tables
        for (i in mess.indices) {
            val m = mess[i] ?: continue
            val (mx, my) = messPos(i)
            drawMess(g, m, mx, my)
        }
        // the bus station: a cart with tubs, and the event backlog on a rail above it
        val cx = Layout.CART_X
        g.rect(cx, 279, 46, 2, Pal.LIGHT)
        g.rect(cx, 272, 46, 2, Pal.LIGHT)
        g.rect(cx + 1, 269, 1, 12, Pal.GREY)
        g.rect(cx + 44, 269, 1, 12, Pal.GREY)
        g.rect(cx, 268, 2, 2, Pal.INK)
        g.rect(cx + 44, 268, 2, 2, Pal.INK)
        for (k in 0..2) {
            g.rect(cx + 3 + k * 14, 281, 12, 4, Pal.GREY)
            g.rect(cx + 5 + k * 14, 284, 3, 1, Pal.WHITE)
            g.rect(cx + 9 + k * 14, 284, 3, 1, Pal.LIGHT)
        }
        g.rect(cx + 6, 274, 12, 3, Pal.BLUE, 0.7f) // a bucket of soapy water
        g.rect(cx + 8, 277, 8, 1, Pal.CYAN, 0.8f)
        g.rect(cx, 298, 30, 1, Pal.LIGHT)
        val q = svc.queue
        val shown = minOf(q.size, 4)
        for (i in 0 until shown) g.sprite(if (q[i].abandoned) "ticket_zombie" else "ticket", cx + 1f + i * 6f, 290f + if (i % 2 == 0) 0f else 1f)
        val lag = q.size
        g.text("Lag $lag", cx + 30f, 292f, if (lag >= svc.spec.queueCapacity) Pal.RED else if (lag > 4) Pal.ORANGE else Pal.LIGHT, Font.SMALL)
        // header panel
        val px = Layout.DINING_X
        val py = Layout.DINING_PANEL_Y
        val pw = Layout.DINING_W
        g.rect(px, py, pw, 20, Pal.PANEL)
        if (svc.incident != null) g.rect(px, py, pw, 20, Pal.RED, if (blink(1f)) 0.14f else 0.07f)
        g.frame(px, py, pw, 20, stationBorder(dv))
        g.text(svc.name, px + 3f, py + 11f, if (selected == dv.index) Pal.YELLOW else Pal.WHITE)
        val free = sim.crew.count { it.pod == null }
        g.text("Crew $free/${sim.crew.size} free", px + 78f, py + 12f, if (free == 0) Pal.ORANGE else Pal.PINK, Font.SMALL)
        val nx = svc.spec.nickname?.let { g.text("($it) ", px + 3f, py + 3f, Pal.LAVENDER, Font.SMALL) } ?: (px + 3f)
        val tidy = tidiness()
        val tc = when {
            tidy >= 0.9f -> Pal.GREEN
            tidy >= 0.6f -> Pal.ORANGE
            else -> Pal.RED
        }
        val tx = g.text("Tidy ${(tidy * 100).toInt()}%", nx, py + 3f, tc, Font.SMALL)
        // cozy meter
        val hearts = when {
            tidy >= 0.9f -> 3
            tidy >= 0.75f -> 2
            tidy >= 0.5f -> 1
            else -> 0
        }
        if (hearts == 0) {
            g.text("Gross!", tx + 4f, py + 3f, if (blink(3f)) Pal.RED else Pal.ORANGE, Font.SMALL)
        } else {
            for (k in 0 until 3) g.sprite("heart", tx + 4f + k * 8f, py + 2f, alpha = if (k < hearts) 1f else 0.2f)
        }
        drawIncidentFx(g, svc, cx + 8f, 272f)
        if (svc.incident == Incident.POWER_OUTAGE) {
            g.rect(px, Layout.DINING_Y, pw, Layout.DINING_H - 20, Pal.BLACK, 0.45f)
            g.textCentered("No power", px + pw / 2f, 236f, if (blink(1.5f)) Pal.YELLOW else Pal.ORANGE)
        }
    }

    private fun drawMess(g: Gfx, m: Mess, mx: Float, my: Float) {
        val a = if (m.lostAt >= 0f) (1f - (animClock - m.lostAt - 18f) / 2f).coerceIn(0f, 1f) else 1f
        when (m.kind) {
            0 -> { // crumpled wrapper and crumbs
                g.rect(mx + 1, my, 4f, 2f, Pal.WHITE, a)
                g.rect(mx + 2, my + 2, 2f, 1f, Pal.LIGHT, a)
                g.rect(mx, my, 1f, 1f, Pal.TAN, a)
                g.rect(mx + 6, my + 1, 1f, 1f, Pal.TAN, a)
            }
            1 -> { // knocked-over soda, dripping off the edge
                g.rect(mx, my, 5f, 2f, Pal.RED, a)
                g.rect(mx + 1, my + 1, 1f, 1f, Pal.WHITE, a)
                g.rect(mx + 5, my, 2f, 1f, Pal.DBROWN, a)
                g.rect(mx + 6, my - 3, 1f, 3f, Pal.DBROWN, a)
            }
            else -> { // ketchup crime scene
                g.rect(mx + 1, my, 3f, 3f, Pal.RED, a)
                g.rect(mx + 1, my + 3, 1f, 1f, Pal.YELLOW, a)
                g.rect(mx + 3, my + 3, 1f, 1f, Pal.YELLOW, a)
                g.rect(mx + 5, my, 2f, 1f, Pal.RED, a)
                g.rect(mx + 6, my + 1, 1f, 1f, Pal.RED, a)
            }
        }
        val age = animClock - m.since
        if (m.lostAt >= 0f || age > 6f) {
            // flies
            for (k in 0..1) {
                val t = animClock * (4.3f + k) + k * 2.1f + m.seat
                g.rect(mx + 3 + sin(t) * 4f, my + 6 + sin(t * 1.7f) * 2f + k * 2, 1f, 1f, Pal.LIGHT, a)
            }
        }
        if (m.lostAt >= 0f) {
            // stink lines
            for (k in 0..1) {
                val t = (animClock * 0.8f + k * 0.5f) % 1f
                g.rect(mx + 2 + k * 3 + sin(t * 9f), my + 4 + t * 8f, 1f, 1f, Pal.GREEN, 0.7f * (1 - t) * a)
            }
        }
    }

    private val wcTileA = Pal.hex("23303e")
    private val wcTileB = Pal.hex("1d2734")
    private val stallDoor = Pal.hex("6b5a8e")

    /** The restrooms: a serverless function. Nobody works here; stalls light up when somebody needs one. */
    private fun drawRestroom(g: Gfx) {
        val rv = restroom ?: return
        val svc = rv.service
        val x = rv.x
        val y = rv.y
        val w = rv.w
        val h = rv.h
        var ty = 0
        while (ty < h) {
            var tx = 0
            while (tx < w) {
                g.rect(x + tx, y + ty, minOf(6, w - tx), minOf(6, h - ty), if (((tx + ty) / 6) % 2 == 0) wcTileA else wcTileB)
                tx += 6
            }
            ty += 6
        }
        val lit = svc.pods.count { it.state == PodState.READY || it.state == PodState.DRAINING }
        if (lit == 0) g.rect(x, y, w, h, Pal.BLACK, 0.5f) // nobody here, lights off, meter off
        if (svc.incident != null) g.rect(x, y, w, h, Pal.RED, if (blink(1f)) 0.12f else 0.06f)
        g.frame(x, y, w, h, stationBorder(rv))
        g.rect(x + 1, y + h - 11, w - 2, 10, Pal.PANEL)
        g.text("lavatory-fn", x + 3f, y + h - 8f, if (selected == rv.index) Pal.YELLOW else Pal.WHITE, Font.SMALL)
        svc.spec.nickname?.let { g.text("($it)", x + 3f, y + h - 17f, Pal.LAVENDER, Font.SMALL) }
        val byStall = arrayOfNulls<Pod>(Layout.STALLS)
        for ((pod, i) in stallOf) if (pod.state != PodState.GONE) byStall[i] = pod
        for (i in 0 until Layout.STALLS) drawStall(g, svc, i, byStall[i])
        g.rect(Layout.stallX(Layout.STALLS) - 3, Layout.STALL_DOOR_Y - 4, 1, 27, Pal.GREY)
        // the floor sign: what it costs right now (only while an instance boots or works)
        val (txt, c) = when {
            svc.queue.isNotEmpty() -> "Queue ${svc.queue.size}/${svc.spec.queueCapacity}" to if (svc.queue.size >= svc.spec.queueCapacity) Pal.RED else Pal.ORANGE
            svc.costPerHour == 0.0 -> "\$0.00/hr" to Pal.GREEN
            else -> "\$${"%.2f".format(svc.costPerHour)}/hr" to Pal.LIGHT
        }
        g.text(txt, x + 3f, y + 4f, c, Font.SMALL)
        val extra = svc.activePods - Layout.STALLS
        if (extra > 0) g.text("+$extra", x + w - 12f, y + 4f, Pal.WHITE, Font.SMALL)
        drawIncidentFx(g, svc, x + 10f, y + 24f)
    }

    private fun drawStall(g: Gfx, svc: Service, i: Int, pod: Pod?) {
        val sx = Layout.stallX(i).toFloat()
        val dy = Layout.STALL_DOOR_Y.toFloat()
        g.rect(sx - 3, dy - 4, 1f, 27f, Pal.GREY) // partition
        val job = pod?.jobs?.firstOrNull { it.state == JobState.PROCESSING }
        val state = pod?.state
        val starting = state == PodState.STARTING
        val bulb = when {
            pod == null -> Pal.GREY
            starting -> if (rnd.nextInt(3) == 0) Pal.YELLOW else Pal.GREY // cold start: the tube flickers on
            state == PodState.CRASHED -> if (blink(3f)) Pal.RED else Pal.MAROON
            else -> Pal.YELLOW
        }
        g.rect(sx + 5, dy + 24, 3f, 2f, bulb)
        if (state == PodState.READY || state == PodState.DRAINING) g.rect(sx, dy, 13f, 23f, Pal.YELLOW, 0.06f)
        when {
            pod == null -> g.rect(sx, dy, 13f, 22f, Pal.GREY, 0.45f)
            starting -> {
                g.rect(sx, dy, 13f, 22f, stallDoor, 0.5f)
                g.bar(sx.toInt() + 1, dy.toInt() + 2, 11, 2, (sim.now - pod.stateSince) / svc.spec.coldStartMs, Pal.CYAN)
            }
            state == PodState.CRASHED -> {
                g.rect(sx, dy, 13f, 22f, stallDoor, 0.8f)
                // OUT OF ORDER: caution tape
                g.line(sx.toInt(), dy.toInt() + 4, sx.toInt() + 12, dy.toInt() + 16, Pal.YELLOW)
                g.line(sx.toInt(), dy.toInt() + 16, sx.toInt() + 12, dy.toInt() + 4, Pal.YELLOW)
                g.sprite("x", sx + 4f, dy + 8f)
            }
            job != null -> {
                g.rect(sx, dy, 13f, 22f, stallDoor)
                g.rect(sx + 1, dy + 1, 11f, 1f, Pal.WHITE, 0.25f)
                g.rect(sx + 10, dy + 11, 2f, 2f, Pal.RED) // OCCUPIED
                if (pod.frozen(sim.now)) g.rect(sx, dy, 13f, 22f, Pal.CYAN, 0.35f)
                // feet under the door, trousers round the ankles
                val look = customers.firstOrNull { it.req === job.request }?.look ?: Folks.customer(job.request.look)
                val fy = Layout.STALL_FEET_Y
                val tap = if (((animClock * 3 + i).toInt() and 1) == 0 && sim.now - job.startedAt > 2500) 1f else 0f
                g.rect(sx + 3, fy + 2, 1f, 2f, look.skin)
                g.rect(sx + 9, fy + 2, 1f, 2f, look.skin)
                g.rect(sx + 2, fy + 1, 9f, 1f, look.pants)
                g.rect(sx + 2, fy + tap, 3f, 1f, Pal.DBROWN)
                g.rect(sx + 8, fy, 3f, 1f, Pal.DBROWN)
            }
            else -> {
                // vacant: door swung open, porcelain in view
                g.rect(sx + 4, dy + 2, 6f, 3f, Pal.WHITE)
                g.rect(sx + 5, dy + 5, 4f, 5f, Pal.LIGHT)
                g.rect(sx + 4, dy + 1, 6f, 1f, Pal.LIGHT)
                g.rect(sx, dy, 3f, 22f, stallDoor)
                g.rect(sx + 10, dy + 11, 2f, 2f, Pal.GREEN) // VACANT
            }
        }
        val m = stallMess[i] ?: return
        // a puddle we don't talk about, flies once it has been a while (or nobody is coming)
        val a = if (m.lostAt >= 0f) (1f - (animClock - m.lostAt - 18f) / 2f).coerceIn(0f, 1f) else 1f
        val fy = Layout.WC_Y + 9f
        g.rect(sx + 2, fy, 9f, 2f, Pal.YELLOW, 0.45f * a)
        g.rect(sx + 4, fy - 1, 5f, 1f, Pal.YELLOW, 0.3f * a)
        val mopping = m.job?.state == JobState.PROCESSING
        if (mopping) {
            // WET FLOOR cone
            g.rect(sx - 1, fy - 3, 5f, 1f, Pal.YELLOW)
            g.rect(sx, fy - 2, 3f, 3f, Pal.YELLOW)
            g.rect(sx + 1, fy + 1, 1f, 2f, Pal.YELLOW)
        }
        if (m.lostAt >= 0f || animClock - m.since > 6f) {
            for (k in 0..1) {
                val t = animClock * (4.1f + k) + k * 1.7f + i
                g.rect(sx + 6 + sin(t) * 4f, dy + 25 + sin(t * 1.7f) * 2f + k * 2, 1f, 1f, Pal.LIGHT, a)
            }
            for (k in 0..1) {
                val t = (animClock * 0.8f + k * 0.5f) % 1f
                g.rect(sx + 4 + k * 4 + sin(t * 9f), fy + 2 + t * 8f, 1f, 1f, Pal.GREEN, 0.7f * (1 - t) * a)
            }
        }
    }

    private fun drawGateway(g: Gfx) {
        val svc = sim.ingress
        val sel = selected < 0
        val n = windows()
        val pods = svc.pods.filter { it.state != PodState.GONE }
        // the gateway's cashiers, then a register at each window where a floor-crew server waits (see crewHome)
        val tills = (n + sim.crew.size).coerceAtMost(Layout.MAX_WINDOWS)
        for (i in 0 until tills) {
            val wy = Layout.windowY(i)
            g.sprite("till", Layout.COUNTER_X - 1f, wy + 4f)
            val pod = if (i < n) pods.getOrNull(i) else null
            if (pod != null && pod.crew == null) drawWorker(g, "cashier", pod, svc, cashierX, wy - 9f, wy + 19f)
        }
        val extra = pods.size - n
        if (extra > 0) g.text("+$extra", 182f, Layout.windowY(n - 1) - 24f, Pal.WHITE, Font.SMALL)
        // gateway status block
        val x = 179f
        g.text("API", x, 330f, if (sel) Pal.YELLOW else Pal.WHITE, Font.SMALL)
        g.text("GW", x + 1, 324f, if (sel) Pal.YELLOW else Pal.WHITE, Font.SMALL)
        drawIncidentFx(g, svc, 182f, 296f)
        drawBreakerLight(g, svc, 192f, 324f, label = false) // no room for "CB" next to "GW"
    }

    /** Picks a title that fits: full name in the big font, then "-SVC", then the small font. */
    private fun stationTitle(g: Gfx, name: String, avail: Int): Pair<String, Font> {
        if (g.textWidth(name) <= avail) return name to Font.BIG
        val short = name.replace("-service", "-svc")
        if (g.textWidth(short) <= avail) return short to Font.BIG
        return name to Font.BOLD
    }

    private fun compact(n: Long): String = if (n < 10_000) n.toString() else "${n / 1000}K"

    /** The patties under the heat lamp: piled on the shelf of the lamp at ([ax], [ay]), four to a layer. */
    private fun drawStock(g: Gfx, sv: StationView, ax: Float, ay: Float) {
        val n = sv.stockShown
        val dim = if (sv.service.incident == Incident.POWER_OUTAGE) 0.5f else 1f
        for (i in 0 until n) {
            val px = ax + 2f + (i % 4) * 6f
            val py = ay + 7f + (i / 4) * 2f
            g.rect(px, py, 5f, 1f, Pal.DBROWN, dim)
            g.rect(px, py + 1f, 5f, 1f, Pal.BROWN, dim)
        }
    }

    /**
     * The station's first readout: workers busy out of those ready ("Busy 6/8"), colored as they fill up, red when
     * all are busy and work is [waiting]. The heat lamp shows its stock instead, as its lookups never keep anyone busy.
     */
    private fun busyLine(sv: StationView, waiting: Int): Pair<String, Color> {
        val svc = sv.service
        svc.spec.cache?.let { c ->
            val n = sv.stockShown
            return "Stock $n/${c.capacity}" to if (n == 0) Pal.ORANGE else Pal.LIGHT
        }
        val ready = svc.pods.filter { it.state == PodState.READY }
        val cap = svc.capacity
        if (cap == 0) {
            val starting = svc.pods.any { it.state == PodState.STARTING }
            return if (starting) "Starting up" to Pal.YELLOW else "Nobody working" to Pal.RED
        }
        val busy = ready.sumOf { it.processing + it.blocked }.coerceAtMost(cap)
        val color = when {
            busy >= cap && waiting > 0 -> Pal.RED
            busy >= cap -> Pal.ORANGE
            busy * 4 >= cap * 3 -> Pal.YELLOW
            else -> Pal.LIGHT
        }
        return "Busy $busy/$cap" to color
    }

    private fun drawStation(g: Gfx, sv: StationView) {
        val svc = sv.service
        val x = sv.x
        val y = sv.y
        val w = sv.w
        val right = (x + w - 3).toFloat()
        fun rightText(t: String, ty: Float, c: Color) = g.text(t, right - g.textWidth(t, Font.SMALL), ty, c, Font.SMALL)

        // floor
        var ty = 0
        while (ty < sv.h) {
            var tx = 0
            while (tx < w) {
                g.rect(x + tx, y + ty, minOf(8, w - tx), minOf(8, sv.h - ty), if (((tx + ty) / 8) % 2 == 0) Pal.KTILE_A else Pal.KTILE_B)
                tx += 8
            }
            ty += 8
        }
        if (svc.incident != null) g.rect(x, y, w, sv.h, Pal.RED, if (blink(1f)) 0.10f else 0.05f)
        g.frame(x, y, w, sv.h, stationBorder(sv))
        // title bar
        g.rect(x + 1, y + sv.h - 11, w - 2, 10, Pal.PANEL)
        val avail = w - 24 - (if (svc.spec.external) 36 else 0)
        val (title, font) = stationTitle(g, svc.name, avail)
        val titleColor = if (selected == sv.index) Pal.YELLOW else Pal.WHITE
        g.text(title, x + 3f, y + sv.h - 8.3f, titleColor, font)
        if (svc.spec.external) g.text("3rd party", x + w - 22f - g.measure("3rd party", Font.SMALL), y + sv.h - 8f, Pal.LAVENDER, Font.SMALL)
        drawBreakerLight(g, svc, x + w - 9f, y + sv.h - 8f)
        // appliance
        val tint = when (svc.incident) {
            Incident.THROTTLED -> Pal.BLUE
            Incident.BAD_DEPLOY, Incident.POWER_OUTAGE -> Pal.GREY
            Incident.GC_PAUSE -> Pal.CYAN
            else -> Color.WHITE
        }
        g.sprite(svc.spec.kind.name, x + 4f, y + 72f, tint = tint)
        if (svc.spec.cache != null) drawStock(g, sv, x + 4f, y + 72f)
        drawIncidentFx(g, svc, x + 4f, y + 72f)
        // ticket rail = queue
        val railX = x + 36
        val railY = y + 90
        g.rect(railX, railY, w - 40, 1, Pal.LIGHT)
        val q = svc.queue
        val maxTickets = (w - 40 - 8) / 6
        val shown = minOf(q.size, maxTickets)
        for (i in 0 until shown) {
            val zombie = q[i].abandoned
            g.sprite(if (zombie) "ticket_zombie" else "ticket", railX + 1f + i * 6f, railY - 8f + if (i % 2 == 0) 0f else 1f)
            if (traceMode) traceFace(g, q[i].request.id, railX + 1f + i * 6f, railY + 2f + if (i % 2 == 0) 0f else 3f, if (zombie) 0.4f else 1f)
        }
        // then the stream backlog: messages waiting to be pulled (red: being delivered again)
        val backlog = streamBacklog(svc)
        val more = minOf(backlog.size, maxTickets - shown)
        for (j in 0 until more) {
            val i = shown + j
            val m = backlog[j]
            g.sprite("ticket", railX + 1f + i * 6f, railY - 8f + if (i % 2 == 0) 0f else 1f, tint = if (m.deliveries > 0) Pal.RED else STREAM_TINT)
            if (traceMode) traceFace(g, m.request.id, railX + 1f + i * 6f, railY + 2f + if (i % 2 == 0) 0f else 3f, if (m.stale) 0.4f else 1f)
        }
        val hidden = (q.size - shown) + (backlog.size - more)
        if (hidden > 0) rightText("+$hidden", railY - 6f, Pal.RED)
        // Left: how many of the workers are busy (at the heat lamp: the stock). Right: what waits for them, the
        // stream lag and the queue, the queue only when there is one (it's empty until every worker is busy).
        val streams = sim.streamsOf(svc)
        val lag = streams.sumOf { it.lag }
        val (busyText, busyColor) = busyLine(sv, waiting = q.size + lag)
        g.text(busyText, railX + 1f, y + 74f, busyColor, Font.SMALL)
        val busyEnd = railX + 1f + g.textWidth(busyText, Font.SMALL)
        var waitRight = right
        /** Right-aligned after what's already there; [short] instead when [t] would run into the busy count. */
        fun waitText(t: String, short: String, c: Color) {
            val text = if (waitRight - g.textWidth(t, Font.SMALL) < busyEnd + 4f) short else t
            val tw = g.textWidth(text, Font.SMALL)
            g.text(text, waitRight - tw, y + 74f, c, Font.SMALL)
            waitRight -= tw + 4f
        }
        if (streams.isNotEmpty()) {
            val maxBacklog = streams.sumOf { it.spec.maxBacklog }
            waitText("Lag $lag", "Lag $lag", if (lag >= maxBacklog * 3 / 4) Pal.RED else if (lag > 0) STREAM_TINT else Pal.LIGHT)
            // the dead-letter queue, under the lag (the stream stations' nicknames are short)
            val dead = streams.sumOf { it.deadLetters.size }
            if (dead > 0) rightText("DLQ $dead", y + 67f, Pal.RED)
        }
        if (q.isNotEmpty()) {
            val cap = svc.spec.queueCapacity
            waitText(if (streams.isEmpty()) "Queue ${q.size}/$cap" else "Q ${q.size}", "Q ${q.size}", if (q.size >= cap) Pal.RED else Pal.ORANGE)
        }
        // what it costs right now
        if (!svc.spec.crewOnly) rightText(costText(svc), y + 60f, if (svc.costPerHour > 0) MONEY else Pal.GREY)
        // what it is in burger-joint terms
        if (svc.incident == null) svc.spec.nickname?.let { g.text("($it)", railX + 1f, y + 67f, Pal.LAVENDER, Font.SMALL) }
        // cooks = pods
        val pods = svc.pods.filter { it.state != PodState.GONE }
        val maxShown = 5
        for ((i, pod) in pods.take(maxShown).withIndex()) {
            if (pod.crew == null) drawWorker(g, sv.cookKind, pod, svc, podX(sv, i), podY(sv), podDotY(sv))
        }
        if (pods.size > maxShown) rightText("+${pods.size - maxShown}", y + 40f, Pal.WHITE)
        // readouts
        val st = svc.stats.snapshot(sim.now)
        val errColor = when {
            st.errorRate > 0.2 -> Pal.RED
            st.errorRate > 0.02 -> Pal.ORANGE
            else -> Pal.GREEN
        }
        val rps = if (st.perSecond >= 10) "%.0f".format(st.perSecond) else "%.1f".format(st.perSecond)
        val err = if (st.errorRate >= 0.1) "%.0f%%".format(st.errorRate * 100) else "%.1f%%".format(st.errorRate * 100)
        var cx = g.text("RPS $rps   Err ", x + 3f, y + 18f, Pal.LIGHT, Font.SMALL)
        g.text(err, cx, y + 18f, errColor, Font.SMALL)
        rightText("P99 ${st.p99.toInt()}", y + 18f, if (st.p99 > 1000) Pal.ORANGE else Pal.LIGHT)
        g.text("CPU", x + 3f, y + 11f, Pal.LIGHT, Font.SMALL)
        g.bar(x + 16, y + 11, 14, 5, svc.cpuUtil, utilColor(svc.cpuUtil))
        g.text("Thr", x + 33f, y + 11f, Pal.LIGHT, Font.SMALL)
        g.bar(x + 46, y + 11, 14, 5, svc.threadUtil, utilColor(svc.threadUtil))
        val maxPods = svc.spec.autoscale?.maxPods
        rightText(if (maxPods != null && !svc.spec.external) "Pods ${svc.activePods}/$maxPods" else "Pods ${svc.activePods}", y + 11f, Pal.LIGHT)
        cx = g.text("OK ${compact(svc.callsServed)}", x + 3f, y + 4f, Pal.GREEN, Font.SMALL)
        g.text("Fail ${compact(svc.callsFailed)}", x + 38f, y + 4f, if (svc.callsFailed > 0) Pal.RED else Pal.LIGHT, Font.SMALL)
        rightText("Wst ${compact(svc.wastedCalls)}", y + 4f, if (svc.wastedCalls > 0) Pal.LAVENDER else Pal.LIGHT)
        if (svc.incident == Incident.POWER_OUTAGE) {
            // lights out (with the occasional flicker)
            val flicker = ((time * 7).toInt() % 23) == 0
            g.rect(x + 1, y + 1, w - 2, sv.h - 12, Pal.BLACK, if (flicker) 0.3f else 0.65f)
            g.textCentered("No power", x + w / 2f, y + 56f, if (blink(1.5f)) Pal.YELLOW else Pal.ORANGE)
        }
    }

    /** Messages waiting on the streams [svc] consumes: those due for redelivery first, then oldest first. */
    private fun streamBacklog(svc: Service): List<StreamMessage> {
        val streams = sim.streamsOf(svc)
        if (streams.isEmpty()) return emptyList()
        return streams.flatMap { it.awaitingRedelivery } + streams.flatMap { it.pending }.sortedBy { if (it.deliveries > 0) -1.0 else it.publishedAt }
    }

    private fun utilColor(u: Double): Color = when {
        u > 0.85 -> Pal.RED
        u > 0.6 -> Pal.ORANGE
        else -> Pal.GREEN
    }

    private fun drawBreakerLight(g: Gfx, svc: Service, x: Float, y: Float, label: Boolean = true) {
        val c = when {
            !config.circuitBreakersEnabled -> Pal.GREY
            svc.breaker.state == BreakerState.CLOSED -> Pal.GREEN
            svc.breaker.state == BreakerState.HALF_OPEN -> if (blink(4f)) Pal.YELLOW else Pal.GREY
            else -> if (blink(3f)) Pal.RED else Pal.MAROON
        }
        if (label) g.text("CB", x - 9, y, Pal.LIGHT, Font.SMALL)
        g.rect(x + 1, y, 3f, 5f, c)
        g.rect(x, y + 1, 5f, 3f, c)
    }

    private fun drawIncidentFx(g: Gfx, svc: Service, ax: Float, ay: Float) {
        val incident = svc.incident ?: return
        fun cycle(speed: Float, i: Int, n: Int = 3) = (time * speed + i / n.toFloat()) % 1f
        when (incident) {
            Incident.CRASHLOOP -> for (i in 0..2) {
                // crumbs of stolen inventory raining down
                val t = cycle(0.9f, i)
                g.sprite("fries", ax + 4f + i * 8, ay + 18f - t * 16, alpha = 1 - t)
            }
            Incident.CERT_EXPIRED -> {
                g.rect(ax + 15f, ay + 6f, 12f, 10f, Pal.WHITE)
                g.rect(ax + 17f, ay + 12f, 8f, 1f, Pal.GREY)
                g.rect(ax + 17f, ay + 9f, 6f, 1f, Pal.GREY)
                if (blink(2f)) g.sprite("x", ax + 18.5f, ay + 8f)
            }
            Incident.POOL_LEAK -> for (i in 0..3) {
                val t = cycle(1.1f, i, 4)
                g.rect(ax + 4f + i * 6, ay - 1f - t * 8, 1f, 2f, Pal.BLUE, 1 - t)
            }
            Incident.GC_PAUSE -> for (i in 0..2) {
                val t = cycle(0.4f, i)
                g.text("*", ax + 6f + i * 8 + sin(t * 6) * 2, ay + 22f - t * 6, Pal.CYAN, Font.SMALL, alpha = 1 - t)
            }
            Incident.THROTTLED -> for (i in 0..2) {
                val t = cycle(0.6f, i)
                g.text("Z", ax + 18f + i * 3 + t * 5, ay + 6f + t * 12, Pal.CYAN, if (i == 0) Font.BIG else Font.SMALL, alpha = 1 - t)
            }
            Incident.BAD_DEPLOY -> {
                for (i in 0..2) {
                    val t = cycle(0.5f, i)
                    g.sprite("smoke", ax + 6f + i * 7 + sin(t * 6) * 2, ay + 14f + t * 14, alpha = 1 - t)
                }
                g.text("v2.0", ax + 1f, ay + 21f, Pal.PINK, Font.SMALL)
            }
            Incident.DNS -> for (i in 0..2) {
                val t = cycle(0.5f, i)
                g.text("?", ax + 5f + i * 9, ay + 10f + t * 12, if (i == 1) Pal.YELLOW else Pal.WHITE, alpha = 1 - t)
            }
            Incident.DISK_FULL -> {
                // the dumpster of log files keeps growing
                val pile = 3 + ((time * 2).toInt() % 4)
                for (i in 0 until pile) g.rect(ax + 18f + (i % 2) * 3, ay + 1f + i * 2, 6f, 2f, if (i % 2 == 0) Pal.WHITE else Pal.LIGHT)
                g.text("100%", ax + 1f, ay + 21f, Pal.RED, Font.SMALL)
            }
            Incident.POWER_OUTAGE -> for (i in 0..4) {
                if (rnd.nextInt(3) == 0) g.rect(ax + rnd.nextInt(28), ay + rnd.nextInt(20), 1f, 1f, Pal.YELLOW)
            }
        }
        g.text(incident.label, ax, ay - 6f, if (blink(2f)) Pal.RED else Pal.ORANGE, Font.SMALL)
    }

    // =========================================================================================
    // People: cooks (pods) and customers (requests), with moods you can read from across the room
    // =========================================================================================

    private val cashierX = Layout.COUNTER_X + 21f
    private fun podX(sv: StationView, i: Int) = sv.x + 12f + i * 20f
    private fun podY(sv: StationView) = sv.y + 25f
    private fun podDotY(sv: StationView) = sv.y + 52f

    private enum class PodMood { IDLE, WORK, WAIT, LAZY, NAP, SWAMPED, PANIC, ANGRY, SNACK, FROZEN }

    private enum class CustomerMood { CHILL, IMPATIENT, FUMING, FURIOUS, HAPPY, SAD }

    private fun podLook(kind: String, pod: Pod): Look =
        if (pod.state == PodState.STARTING) rookieLooks.getOrPut(pod) { Folks.cook("rookie", pod.id) }
        else podLooks.getOrPut(pod) { Folks.cook(kind, pod.id) }

    private fun podMood(svc: Service, pod: Pod): PodMood {
        val now = sim.now
        if (pod.frozen(now)) return PodMood.FROZEN
        if (svc.incident == Incident.CRASHLOOP && pod.state == PodState.READY && now - pod.stateSince > 800) return PodMood.SNACK
        val full = pod.jobs.size + pod.leaked >= svc.spec.workersPerPod
        val q = svc.queue.size
        val cap = svc.spec.queueCapacity
        // cross about failing downstream calls, or stuck waiting on one for ages
        val fedUp = (podAnger[pod] ?: 0f) > 0.6f
        val stuck = pod.processing == 0 && pod.jobs.any { it.state == JobState.BLOCKED && now - it.startedAt > 1500 }
        if (fedUp || stuck) return PodMood.ANGRY
        if (full && (q > 0 || cap == 0)) return if (cap > 0 && q * 2 >= cap) PodMood.PANIC else PodMood.SWAMPED
        if (pod.processing > 0 || (showWorkUntil[pod] ?: 0f) > animClock) return PodMood.WORK
        if (pod.jobs.isNotEmpty()) return PodMood.WAIT
        val idle = animClock - (idleSince[pod] ?: animClock)
        return when {
            idle > 7f -> PodMood.NAP
            idle > 2.5f -> PodMood.LAZY
            else -> PodMood.IDLE
        }
    }

    private fun redden(skin: Color, k: Float): Color = skinTmp.set(skin).lerp(Pal.RED, k.coerceIn(0f, 0.8f))

    private fun sweat(g: Gfx, x: Float, y: Float, a: Float, n: Int) {
        for (i in 0 until n) {
            val t = (a * 2.2f + i / n.toFloat()) % 1f
            val side = if (i % 2 == 0) 1 else -1
            val dx = side * (5f + t * 5f)
            val dy = t * 5f - t * t * 9f
            g.rect(x + dx, y + dy, 1f, 2f, Pal.CYAN, 1 - t)
            g.rect(x + dx, y + dy + 2, 1f, 1f, Pal.WHITE, (1 - t) * 0.8f)
        }
    }

    private fun steam(g: Gfx, x: Float, y: Float, a: Float) {
        for (side in intArrayOf(-1, 1)) for (k in 0..1) {
            val t = (a * 1.6f + k * 0.5f + (if (side > 0) 0.25f else 0f)) % 1f
            val sz = if (t < 0.45f) 2f else 3f
            g.rect(x + side * (7f + t * 3f) - sz / 2, y + t * 9f, sz, sz, Pal.WHITE, (1 - t) * 0.85f)
        }
    }

    private fun snooze(g: Gfx, noseX: Float, noseY: Float, dir: Int, a: Float) {
        // snot bubble breathing in and out
        val sz = 1f + ((0.5f + 0.5f * sin(a * 2.4f)) * 3f).toInt()
        g.rect(noseX + (if (dir < 0) -sz else 0f), noseY - sz / 2, sz, sz, Pal.CYAN, 0.55f)
        if (sz > 2) g.rect(noseX + (if (dir < 0) -2f else 1f), noseY, 1f, 1f, Pal.WHITE, 0.9f)
        for (i in 0..2) {
            val t = (a * 0.45f + i / 3f) % 1f
            g.text("Z", noseX + dir * (1f + t * 6f) - 1, noseY + 6f + t * 10f, Pal.LIGHT, Font.SMALL, alpha = 1 - t)
        }
    }

    /** Comic-strip swearing. */
    private val grawlix = listOf("#$!", "%*!", "$#?", "*%!", "#!!")

    private fun bubble(g: Gfx, text: String, x: Float, y: Float, fg: Color, font: Font = Font.SMALL) {
        val w = g.textWidth(text, font)
        val bx = x.coerceIn(2f, VW - w - 4f)
        g.rect(bx - 2, y - 2, w + 4f, font.h + 4f, Pal.WHITE)
        g.rect(x.coerceIn(bx, bx + w), y - 3, 2f, 1f, Pal.WHITE)
        g.text(text, bx, y, fg, font)
    }

    private fun drawWorker(
        g: Gfx,
        kind: String,
        pod: Pod,
        svc: Service,
        cx: Float,
        by: Float,
        dotY: Float,
        walker: Walker? = null,
        lookOverride: Look? = null,
    ) {
        val now = sim.now
        val tool = toolFor(svc.spec.kind)
        val throwing = (throwUntil[pod] ?: 0f) > animClock && pod.state == PodState.READY
        val flip = when {
            throwing -> true // facing the pickup shelf
            walker != null -> walker.faceLeft
            else -> pod.id % 2 == 0
        }
        val dir = if (flip) -1 else 1
        val a = animClock + (pod.id % 7) * 0.31f
        fun alt(hz: Float) = ((a * hz).toInt() and 1) == 0
        val look = lookOverride ?: podLook(kind, pod)
        if (pod.crew != null && pod.state == PodState.STARTING) {
            // a floor-crew server changing roles: on the way over, then into the gear
            val moving = walker?.moving == true
            val stride = moving && (walker!!.walk.toInt() and 1) == 1
            Folks.draw(
                g, look, if (moving) (if (stride) Legs.STRIDE else Legs.PASS) else Legs.STAND,
                if (moving) (if (stride) Arms.SWING_A else Arms.SWING_B) else Arms.STRETCH,
                if (moving) Face.FOCUS else Face.HAPPY, cx, by + if (moving && !stride) 1f else 0f, flip, headDy = if (moving && !stride) 1 else 0,
            )
            val switchMs = sim.topology.crew?.switchMs ?: 1_000.0
            g.bar((cx - 6).toInt(), (by - 3).toInt(), 12, 2, (now - pod.stateSince) / switchMs, Pal.PINK)
            if (!svc.spec.crewOnly) g.text("Help", cx - 7f, dotY + 1f, Pal.PINK, Font.SMALL)
            return
        }
        when (pod.state) {
            PodState.CRASHED -> {
                // flat on the floor, X-eyed
                Folks.draw(
                    g, look, Legs.STAND, Arms.DOWN, Face.DEAD, cx, by - 5f, flip, alpha = 0.9f,
                    rotation = if (flip) -90f else 90f, pivotX = cx, pivotY = by + 7f,
                )
                g.sprite("skull", cx - 2f, by + 15f, alpha = if (blink(2f)) 1f else 0.4f)
                if (svc.incident == Incident.POWER_OUTAGE) {
                    g.text("Off", cx - 5f, by + 21f, Pal.GREY, Font.SMALL)
                } else if (!pod.restartAt.isNaN() && pod.restartAt > now) {
                    val left = ((pod.restartAt - now) / 1000).coerceAtLeast(0.0)
                    g.text("%.0fs".format(ceil(left)), cx - 4f, by + 21f, if (pod.restarts > 1) Pal.RED else Pal.LIGHT, Font.SMALL)
                }
                return
            }
            PodState.STARTING -> {
                // the new hire, nose in the manual
                Folks.draw(g, look, Legs.STAND, Arms.BOOK, Face.FOCUS, cx, by, flip, alpha = if (blink(3f)) 0.95f else 0.45f)
                val p = ((now - pod.stateSince) / svc.spec.coldStartMs)
                g.bar((cx - 6).toInt(), (by - 3).toInt(), 12, 2, p, Pal.CYAN)
                g.text("Boot", cx - 7f, dotY + 1f, Pal.CYAN, Font.SMALL)
                return
            }
            else -> Unit
        }
        val mood = podMood(svc, pod)
        var legs = Legs.STAND
        var arms = Arms.DOWN
        var face = Face.NEUTRAL
        var hdx = 0
        var hdy = 0
        var jx = 0f
        var skin = look.skin
        var build = look.build
        var tint: Color? = null
        val slow = if (svc.incident == Incident.THROTTLED) 0.2f else 1f
        when (mood) {
            PodMood.FROZEN -> {
                arms = Arms.WORK_A
                face = Face.PANIC
                tint = Pal.CYAN
            }
            PodMood.SNACK -> {
                // eating the stock: the belly grows with uptime until the OOM killer comes
                if ((now - pod.stateSince) > 2200) build = Build.ROUND
                arms = if (alt(3f)) Arms.EAT else Arms.DOWN
                face = if (alt(3f)) Face.CHEW else Face.HAPPY
            }
            PodMood.ANGRY -> {
                legs = if (alt(5f)) Legs.STAND else Legs.TAP
                arms = if (alt(4f)) Arms.FIST_A else Arms.FIST_B
                face = Face.ANGRY
                skin = redden(look.skin, 0.35f + 0.2f * (podAnger[pod] ?: 0.5f).coerceAtMost(1.5f))
                jx = if (alt(14f)) 1f else 0f
            }
            PodMood.PANIC -> {
                legs = if (alt(10f)) Legs.STRIDE else Legs.PASS
                arms = if (alt(8f)) Arms.FLAIL_A else Arms.FLAIL_B
                face = Face.PANIC
                jx = if (alt(12f)) -1f else 1f
                hdy = if (alt(10f)) 1 else 0
            }
            PodMood.SWAMPED -> {
                legs = if (alt(7f)) Legs.STRIDE else Legs.PASS
                arms = if (alt(6f)) Arms.FLAIL_A else Arms.FLAIL_B
                face = Face.PANIC
                hdy = if (alt(7f)) 1 else 0
            }
            PodMood.WORK -> {
                // each station's own job, at its own pace: shaking the fry basket is quicker than lifting a crate
                val hz = tool.hz * slow
                arms = if (kind == "busser") (if (alt(6f * slow)) Arms.WIPE_A else Arms.WIPE_B)
                else if (alt(hz)) Arms.WORK_A else Arms.WORK_B
                face = Face.FOCUS
                hdy = if (alt(hz)) 0 else -1
            }
            PodMood.WAIT -> {
                legs = if (alt(4f)) Legs.STAND else Legs.TAP
                arms = Arms.CROSS
                face = Face.SIDEEYE
            }
            PodMood.LAZY -> if (pod.id % 2 == 0) {
                arms = Arms.PHONE
                face = Face.BORED
                hdx = 1
            } else if ((a % 4f) < 1.3f) {
                arms = Arms.STRETCH
                face = Face.YAWN
                hdy = 1
            } else {
                arms = Arms.HIPS
                face = Face.BORED
                hdx = -1
            }
            PodMood.NAP -> {
                face = Face.SLEEP
                hdx = 1
                hdy = -1
            }
            PodMood.IDLE -> {
                face = if ((a % 3.3f) < 0.15f) Face.SLEEP else Face.NEUTRAL
                hdx = if (sin(a * 1.7f) > 0.75f) 1 else 0
            }
        }
        val draining = pod.state == PodState.DRAINING
        if (draining) {
            arms = if (alt(3f)) Arms.FIST_A else Arms.FIST_B
            face = Face.HAPPY
        }
        if (walker != null && walker.moving && mood != PodMood.FROZEN) {
            val stride = (walker.walk.toInt() and 1) == 1
            legs = if (stride) Legs.STRIDE else Legs.PASS
            arms = if (stride) Arms.SWING_A else Arms.SWING_B
            if (face == Face.SLEEP || face == Face.YAWN) face = Face.NEUTRAL
            hdx = 0
            hdy = if (stride) 0 else 1
        }
        if (throwing) {
            arms = Arms.THROW
            face = Face.HAPPY
        }
        Folks.draw(g, look, legs, arms, face, cx + jx, by, flip, hdx, hdy, skin, tint, if (draining) 0.55f else 1f, build, tool = tool)
        val headX = cx + jx + dir * (hdx + look.tilt)
        val chin = by + Folks.chinY(build) + hdy
        when (mood) {
            PodMood.FROZEN -> {
                g.frame((cx - 8).toInt(), by.toInt() - 1, 17, 27, Pal.CYAN, 0.7f)
                g.text("GC", cx - 3f, chin + 2f, Pal.WHITE, Font.SMALL)
            }
            PodMood.SNACK -> if (alt(3f)) g.sprite("fries", headX + dir * 6f - 2f, chin - 3f)
            PodMood.ANGRY -> {
                steam(g, headX, chin + 4f, a)
                if ((a % 2.2f) < 1.1f) bubble(g, grawlix[((a / 2.2f).toInt() + pod.id) % grawlix.size], cx - 8f, dotY + 7f, Pal.RED, Font.BIG)
            }
            PodMood.PANIC -> {
                sweat(g, headX, chin + 6f, a, 3)
                if (blink(4f)) g.text("!!", cx - 4f, dotY + 7f, Pal.RED)
            }
            PodMood.SWAMPED -> sweat(g, headX, chin + 6f, a, 2)
            PodMood.WAIT -> g.text(".".repeat(((a * 3).toInt() % 3) + 1), headX + dir * 8f - 2f, chin + 6f, Pal.ORANGE, Font.SMALL)
            PodMood.NAP -> snooze(g, headX + dir * 6f, chin + 2f, dir, a)
            else -> Unit
        }
        if (draining) g.text("Bye", cx - 5f, dotY + 7f, Pal.LIGHT, Font.SMALL)
        // worker slots (threads)
        val workers = svc.spec.workersPerPod
        val x0 = cx - 6f
        if (workers <= 8) {
            for (i in 0 until workers) {
                val job = pod.jobs.getOrNull(i)
                val c = when {
                    job == null && i < pod.jobs.size + pod.leaked -> Pal.RED
                    job == null -> Pal.GREY
                    job.abandoned -> Pal.LAVENDER
                    job.state == JobState.PROCESSING -> Pal.YELLOW
                    else -> Pal.ORANGE
                }
                g.rect(x0 + (i % 4) * 3f, dotY + (i / 4) * 3f, 2f, 2f, c)
            }
        } else {
            val w = 13
            val processing = pod.processing
            val blocked = pod.blocked
            g.rect(x0, dotY, w.toFloat(), 3f, Pal.GREY)
            val p = (processing.toFloat() / workers * w)
            val b = (blocked.toFloat() / workers * w)
            if (pod.jobs.isNotEmpty()) {
                g.rect(x0, dotY, ceil(p), 3f, Pal.YELLOW)
                g.rect(x0 + ceil(p), dotY, ceil(b).coerceAtMost(w - ceil(p)), 3f, Pal.ORANGE)
            }
            if (pod.leaked > 0) {
                val l = ceil(pod.leaked.toFloat() / workers * w)
                g.rect(x0 + w - l, dotY, l, 3f, Pal.RED)
            }
        }
    }

    private fun traceLook(id: Long, lookSeed: Int): Look = traceLooks.getOrPut(id) { Folks.customer(lookSeed) }

    /** Trace mode: the customer's photo on an ID badge, tied to a flying message at ([x], [y]). */
    private fun traceTag(g: Gfx, req: Request, x: Float, y: Float, alpha: Float) {
        val face = when {
            req.outcome?.ok == false -> Face.ANGRY
            req.outcome != null -> Face.HAPPY
            sim.now - req.arrivedAt > req.endpoint.root.timeoutMs * 0.6 -> Face.SIDEEYE
            else -> Face.NEUTRAL
        }
        badge(g, traceLook(req.id, req.look), face, x, y, alpha)
    }

    private fun traceTag(g: Gfx, reqId: Long, x: Float, y: Float, alpha: Float) {
        val look = traceLooks[reqId] ?: return
        badge(g, look, Face.HAPPY, x, y, alpha)
    }

    private fun badge(g: Gfx, look: Look, face: Face, x: Float, y: Float, alpha: Float) {
        val bx = x - 13f // head centre
        val by = y + 1f // chin
        g.rect(bx + 6f, y, x - bx - 9f, 1f, look.shirt, alpha) // the string
        g.rect(bx - 7f, by - 2f, 14f, 15f, Pal.WHITE, 0.9f * alpha)
        g.rect(bx - 7f, by - 2f, 14f, 2f, look.shirt, alpha)
        Folks.drawHead(g, look, face, bx, by)
    }

    /** A tiny face (skin, hair, eyes, shirt collar) for things too small to carry a whole head. */
    private fun traceFace(g: Gfx, reqId: Long, x: Float, y: Float, alpha: Float) {
        val look = traceLooks[reqId] ?: return
        g.rect(x, y, 5f, 1f, look.shirt, alpha)
        g.rect(x + 1, y + 1, 3f, 3f, look.skin, alpha)
        g.rect(x + 1, y + 4, 3f, 1f, if (look.hair == Hair.BALD || look.hair == Hair.NONE) look.skin else look.hairColor, alpha)
        g.rect(x + 1, y + 2, 1f, 1f, Pal.INK, alpha)
        g.rect(x + 3, y + 2, 1f, 1f, Pal.INK, alpha)
    }

    /** The floor crew: free servers loiter by the chore board; busy ones are drawn wherever they work. */
    private fun drawCrew(g: Gfx) {
        for ((m, w) in crewWalkers.entries.sortedByDescending { it.value.y }) {
            val pod = m.pod?.takeIf { it.state != PodState.GONE }
            val role = crewRole(pod)
            val look = crewLook(m, role)
            if (pod != null) {
                drawWorker(g, role, pod, pod.service, w.x, w.y, w.y + 27f, w, look)
                continue
            }
            // on the floor, free: waiting to be needed
            val a = animClock + m.id * 0.53f
            val stride = w.moving && (w.walk.toInt() and 1) == 1
            val idle = !w.moving
            val (arms, face) = when {
                !idle -> (if (stride) Arms.SWING_A else Arms.SWING_B) to Face.NEUTRAL
                m.id % 3 == 0 -> Arms.PHONE to Face.BORED
                (a % 5f) < 1.2f -> Arms.STRETCH to Face.YAWN
                else -> Arms.HIPS to Face.NEUTRAL
            }
            Folks.draw(
                g, look, if (w.moving) (if (stride) Legs.STRIDE else Legs.PASS) else Legs.STAND, arms, face,
                w.x, w.y + if (w.moving && !stride) 1f else 0f, if (idle) m.id % 2 == 0 else w.faceLeft,
                headDy = if (w.moving && !stride) 1 else 0,
            )
        }
    }

    private fun patience(c: Customer): Float {
        val r = c.req
        val limit = if (r.accepted) r.endpoint.patienceMs else r.endpoint.root.timeoutMs
        return ((sim.now - r.arrivedAt) / limit).toFloat()
    }

    /** The number on an asynchronous order's ticket. */
    private fun orderNo(r: Request) = r.id % 100

    private fun customerMood(c: Customer): CustomerMood {
        val o = c.req.outcome
        if (o != null) return when {
            !o.ok -> if (c.stage == Stage.EXIT || c.stage == Stage.BOUNCED || c.stage == Stage.ANGRY) CustomerMood.FURIOUS else CustomerMood.FUMING
            o.code == 203 || o.code == 206 -> CustomerMood.SAD
            else -> CustomerMood.HAPPY
        }
        val p = patience(c)
        return when {
            p < 0.3f -> CustomerMood.CHILL
            p < 0.6f -> CustomerMood.IMPATIENT
            else -> CustomerMood.FUMING
        }
    }

    private fun drawCustomers(g: Gfx) {
        drawCrew(g)
        val gross = dining != null && tidiness() < 0.6f
        // painter's order: higher on screen first
        customers.sortByDescending { it.y }
        for (c in customers) {
            if (c.stage == Stage.STALL) continue // behind a stall door (see the feet)
            val look = c.look
            val mood = customerMood(c)
            val a = animClock + (c.req.id % 11) * 0.37f
            fun alt(hz: Float) = ((a * hz).toInt() and 1) == 0
            val walking = c.moving
            val stride = walking && (c.walk.toInt() and 1) == 1
            var legs = if (walking) (if (stride) Legs.STRIDE else Legs.PASS) else Legs.STAND
            var arms = if (walking) (if (stride) Arms.SWING_A else Arms.SWING_B) else Arms.DOWN
            var face = Face.NEUTRAL
            var skin = look.skin
            var hdx = 0
            val hdy = if (walking && !stride) 1 else 0 // bobble head
            var jx = 0f
            val bob = if (walking && !stride) 1f else 0f
            when (mood) {
                CustomerMood.CHILL -> if (!walking) {
                    if ((c.req.look and 3) == 0) {
                        arms = Arms.PHONE
                        face = Face.BORED
                        hdx = 1
                    } else {
                        face = if ((a % 3.7f) < 0.15f) Face.SLEEP else Face.NEUTRAL
                    }
                }
                CustomerMood.IMPATIENT -> {
                    face = Face.SIDEEYE
                    if (!walking) {
                        arms = Arms.CROSS
                        legs = if (alt(3f)) Legs.STAND else Legs.TAP
                    }
                }
                CustomerMood.FUMING -> {
                    val k = ((patience(c) - 0.6f) / 0.4f).coerceIn(0f, 1f)
                    face = Face.ANGRY
                    skin = redden(look.skin, 0.15f + 0.45f * k)
                    if (!walking) {
                        arms = Arms.HIPS
                        legs = if (alt(6f)) Legs.STAND else Legs.TAP
                        jx = if (k > 0.5f && alt(14f)) 1f else 0f
                    }
                }
                CustomerMood.FURIOUS -> {
                    face = Face.ANGRY
                    skin = redden(look.skin, 0.6f)
                    arms = if (alt(5f)) Arms.FIST_A else Arms.FIST_B
                    if (!walking) legs = if (alt(6f)) Legs.STAND else Legs.TAP
                    jx = if (alt(14f)) 1f else 0f
                }
                CustomerMood.HAPPY -> face = Face.HAPPY
                CustomerMood.SAD -> face = Face.SAD
            }
            if (!walking) when (c.stage) {
                // the restroom queue dance
                Stage.RESTROOM -> {
                    val urgent = patience(c) > 0.3f
                    legs = if (alt(if (urgent) 7f else 4f)) Legs.STRIDE else Legs.PASS
                    arms = Arms.CROSS
                    face = if (urgent) Face.PANIC else Face.SIDEEYE
                    jx = if (urgent && alt(9f)) 1f else 0f
                }
                Stage.EAT -> if (c.seat >= 0) {
                    arms = if (alt(2.5f)) Arms.EAT else Arms.DOWN
                    face = if (alt(2.5f)) Face.CHEW else Face.HAPPY
                }
                Stage.SEAT -> if (gross && mood == CustomerMood.CHILL) face = Face.SIDEEYE
                else -> Unit
            }
            Folks.draw(g, look, legs, arms, face, c.x + jx, c.y + bob, c.faceLeft, hdx, hdy, skin)
            val dir = if (c.faceLeft) -1 else 1
            val headX = c.x + jx + dir * (hdx + look.tilt)
            val chin = c.y + bob + Folks.chinY(look.build) + hdy
            c.carry?.let { g.sprite(it, c.x + dir * 6f - 3f, c.y + bob + maxOf(0f, look.build.neck - 12f)) }
            if (c.stage == Stage.RESTROOM && !walking && patience(c) > 0.3f) sweat(g, headX, chin + 6f, a, 2)
            when (mood) {
                CustomerMood.IMPATIENT -> if (!walking) sweat(g, headX, chin + 6f, a * 0.5f, 1)
                CustomerMood.FUMING -> {
                    steam(g, headX, chin + 4f, a)
                    if (c.stage != Stage.NUMBER && patience(c) > 0.8f && blink(3f)) g.text("!", headX - 1f, chin + 15f, Pal.RED)
                }
                CustomerMood.FURIOUS -> {
                    steam(g, headX, chin + 4f, a)
                    bubble(g, c.bubble ?: c.req.outcome?.code?.toString() ?: "!", c.x - 6f, chin + 16f, Pal.RED)
                }
                CustomerMood.HAPPY -> if (c.stage == Stage.EXIT && c.req.latencyMs < 600 && (a % 1.6f) < 0.8f) {
                    val t = (a % 1.6f) / 0.8f
                    g.sprite("heart", headX + dir * 4f, chin + 12f + t * 6f, alpha = 1 - t)
                }
                else -> Unit
            }
            // holding an order number: the ticket, going from calm to frantic
            if (c.stage == Stage.NUMBER && !walking) {
                val p = patience(c)
                val fg = if (p > 0.8f) (if (blink(3f)) Pal.RED else Pal.MAROON) else if (p > 0.5f) Pal.ORANGE else Pal.BLACK
                bubble(g, "${orderNo(c.req)}", headX - 5f, chin + 16f, fg)
            }
        }
    }

    private fun drawSelection(g: Gfx) {
        val sv = selectedView
        if (!blink(3f)) return
        val c = Pal.YELLOW
        val x = sv.x - 1
        val y = sv.y - 1
        val w = sv.w + 2
        val h = sv.h + 2
        val l = 8
        g.rect(x, y, l, 2, c); g.rect(x, y, 2, l, c)
        g.rect(x + w - l, y, l, 2, c); g.rect(x + w - 2, y, 2, l, c)
        g.rect(x, y + h - 2, l, 2, c); g.rect(x, y + h - l, 2, l, c)
        g.rect(x + w - l, y + h - 2, l, 2, c); g.rect(x + w - 2, y + h - l, 2, l, c)
    }

    /** What kind of dependency a line on the map is: how the caller suffers when the other end fails. */
    private enum class Coupling(val tag: String, val color: Color) {
        WAITS("waits", Pal.CYAN),
        OPTIONAL("waits, optional", Pal.CYAN),
        ON_MISS("waits on a miss", Pal.CYAN),
        SHARED_DB("shared DB", Pal.YELLOW),
        THIRD_PARTY("3rd party", Pal.PINK),
        CACHE("cache", Pal.GREEN),
        STREAM("stream", STREAM_TINT),
        EVENT("event", Pal.LAVENDER),
        DEDUPE("dedupe DB", Pal.YELLOW),
    }

    /** One line on the map: a pair of stations and every way the first depends on the second. */
    private class GraphEdge(val from: Service, val to: Service, val links: List<Link>, val couplings: List<Coupling>) {
        val decoupled: Boolean get() = couplings.all { it == Coupling.STREAM || it == Coupling.EVENT }
    }

    /** Where a line's label was drawn this frame (also what you hover). */
    private class EdgeTag(val edge: GraphEdge, val x: Float, val y: Float, val w: Float, val h: Float) {
        fun overlaps(o: EdgeTag) = x < o.x + o.w + 1 && o.x < x + w + 1 && y < o.y + o.h + 1 && o.y < y + h + 1
    }

    private var edgeTags: List<EdgeTag> = emptyList()

    private val staticEdges: List<GraphEdge> by lazy {
        sim.topology.links.filter { it.from != CUSTOMER }
            .groupBy { it.from to it.to }
            .map { (pair, ls) ->
                val to = sim.service(pair.second)
                val cs = ls.map { l ->
                    when (l.kind) {
                        LinkKind.CALL -> when {
                            to.spec.external -> Coupling.THIRD_PARTY
                            to.spec.kind == StationKind.FRIDGE -> Coupling.SHARED_DB
                            else -> Coupling.WAITS
                        }
                        LinkKind.OPTIONAL -> Coupling.OPTIONAL
                        LinkKind.CACHE -> Coupling.CACHE
                        LinkKind.ON_MISS -> Coupling.ON_MISS
                        LinkKind.EVENT -> Coupling.EVENT
                        LinkKind.STREAM -> Coupling.STREAM
                    }
                }.distinct().sortedBy { it.ordinal }
                GraphEdge(sim.service(pair.first), to, ls, cs)
            }
    }

    private var dedupeEdges: List<GraphEdge> = emptyList()

    /** The map right now: the call graph, plus every stream consumer's idempotency check while I is on. */
    private fun graphEdges(): List<GraphEdge> {
        val store = sim.topology.dedupeStore
        if (!config.idempotentConsumers || store == null) return staticEdges
        if (dedupeEdges.isEmpty()) {
            val db = sim.service(store.service)
            dedupeEdges = sim.streams.map { it.consumer }.distinct().map { GraphEdge(it, db, emptyList(), listOf(Coupling.DEDUPE)) }
        }
        return staticEdges + dedupeEdges
    }

    private fun drawGraph(g: Gfx, onlyFor: Service? = null) {
        val phase = (time * 12).toInt()
        val tags = ArrayList<EdgeTag>()
        for (e in graphEdges()) {
            if (onlyFor != null && e.from !== onlyFor && e.to !== onlyFor) continue
            val a = byService[e.from] ?: continue
            val b = byService[e.to] ?: continue
            val to = e.to
            val err = to.stats.snapshot(sim.now).errorRate
            val c = when {
                to.incident != null || err > 0.2 -> Pal.RED
                !e.decoupled && to.breaker.state != BreakerState.CLOSED && config.circuitBreakersEnabled -> Pal.ORANGE
                else -> e.couplings.first().color
            }
            // calls: short dashes; streams: long dashes, drifting slower (messages wait on the way); events: dots
            val only = e.couplings.singleOrNull()
            val dash = when (only) {
                Coupling.STREAM -> 6
                Coupling.EVENT -> 1
                else -> 3
            }
            g.line(a.cx.toInt(), a.cy.toInt(), b.cx.toInt(), b.cy.toInt(), c, 0.8f, dash = dash, phase = if (only == Coupling.STREAM) -phase / 2 else -phase)
            tags += placeTag(g, e, a, b, tags)
        }
        for (t in tags) drawTag(g, t)
        edgeTags = tags
    }

    private fun tagText(e: GraphEdge) = e.couplings.joinToString(" + ") { it.tag }

    /** A label on the line from [a] to [b], slid along it until it doesn't cover another one. */
    private fun placeTag(g: Gfx, e: GraphEdge, a: StationView, b: StationView, placed: List<EdgeTag>): EdgeTag {
        val w = g.measure(tagText(e), Font.SMALL) + 3f
        val h = 7f
        var best: EdgeTag? = null
        var bestClashes = Int.MAX_VALUE
        // along the line first; failing that, just above or below it
        for (dy in floatArrayOf(0f, 8f, -8f)) for (t in floatArrayOf(0.5f, 0.4f, 0.6f, 0.3f, 0.7f, 0.22f, 0.78f, 0.15f, 0.85f)) {
            val x = a.cx + (b.cx - a.cx) * t
            val y = a.cy + (b.cy - a.cy) * t + dy
            val tag = EdgeTag(e, (x - w / 2f).coerceIn(1f, VW - w - 1f), y - h / 2f, w, h)
            val clashes = placed.count { it.overlaps(tag) }
            if (clashes == 0) return tag
            if (clashes < bestClashes) {
                best = tag
                bestClashes = clashes
            }
        }
        return best!!
    }

    private fun drawTag(g: Gfx, t: EdgeTag) {
        g.rect(t.x, t.y, t.w, t.h, Pal.BLACK, 0.85f)
        var x = t.x + 1.5f
        for ((i, c) in t.edge.couplings.withIndex()) {
            if (i > 0) x = g.text(" + ", x, t.y + 1.2f, Pal.GREY, Font.SMALL)
            x = g.text(c.tag, x, t.y + 1.2f, c.color, Font.SMALL)
        }
    }

    private fun drawMapLegend(g: Gfx) {
        val rows = listOf(
            Coupling.WAITS to "a call: a thread waits for the answer",
            Coupling.STREAM to "at least once: waits on the stream if it's down",
            Coupling.EVENT to "at most once: fire and forget, lost if it's down",
            Coupling.SHARED_DB to "everybody's database; can't autoscale",
            Coupling.CACHE to "a hit skips the work behind it",
            Coupling.THIRD_PARTY to "somebody else's computer, billed per call",
        )
        val x = 4f
        val lh = 7.6f
        val h = (rows.size + 2) * lh + 4f
        val y0 = 150f
        g.rect(x, y0, 190f, h, Pal.BLACK, 0.88f)
        g.frame(x.toInt(), y0.toInt(), 190, h.toInt(), Pal.GREY)
        var y = y0 + h - lh - 1f
        g.text("The map: how each line depends on the next", x + 3f, y, Pal.WHITE, Font.SMALL)
        for ((c, text) in rows) {
            y -= lh
            g.text(c.tag, x + 3f, y, c.color, Font.SMALL)
            g.text(text, x + 44f, y, Pal.LIGHT, Font.SMALL)
        }
        y -= lh
        g.text("Pause (Space) and hover a label: what breaks", x + 3f, y, Pal.GREY, Font.SMALL)
    }

    /** A line on the map: what kind of dependency it is, and what the caller suffers when the other end fails. */
    private fun linkTip(e: GraphEdge): Tip {
        val from = e.from.name
        val to = e.to.name
        val t = Tip(e.couplings.first().color)
        t.add(from to Pal.WHITE, "  →  " to Pal.GREY, to to Pal.WHITE, "   ${tagText(e)}" to e.couplings.first().color)
        val callLink = e.links.firstOrNull { it.kind != LinkKind.STREAM && it.kind != LinkKind.EVENT }
        val method = e.to.spec.api?.method ?: "Call"
        val transport = e.to.spec.api?.transport ?: "gRPC"
        for (c in e.couplings) {
            when (c) {
                Coupling.WAITS, Coupling.SHARED_DB, Coupling.THIRD_PARTY, Coupling.ON_MISS, Coupling.OPTIONAL -> {
                    callLink?.let {
                        t.add(
                            "$method via $transport" to Pal.LAVENDER,
                            "  Timeout ${ms(it.timeoutMs)}, retries ${it.retries}" to Pal.LIGHT,
                        )
                    }
                }
                else -> Unit
            }
            val why = when (c) {
                Coupling.WAITS ->
                    "Coupled in time: $from holds a thread until $to answers. If $to is down, $from fails too (unless a retry " +
                        "or the breaker saves it); if $to is slow, $from runs out of threads, and the slowness travels on up."
                Coupling.OPTIONAL -> "Optional: if $to fails, $from carries on without it, and the customer gets a 203 (degraded)."
                Coupling.ON_MISS ->
                    "Only on a cache miss: $from waits for $to then. If the cache goes, every order ends up here at once."
                Coupling.SHARED_DB ->
                    "Shared data: $to is everybody's database, and it can't autoscale. When it slows down, " +
                        "every station that touches it slows down with it."
                Coupling.THIRD_PARTY ->
                    "Somebody else's computer: you can't fix it or add cooks. Only wait, retry (each try is billed, " +
                        "${money(sim.topology.pricing.perExternalCall)} a call) or give up."
                Coupling.CACHE ->
                    "A cache: a hit skips the slow work behind it. If $to fails, every lookup is a miss: a stampede on whatever is behind it."
                Coupling.STREAM -> {
                    val names = e.links.mapNotNull { it.stream }.distinct()
                    val sts = names.map { sim.stream(it) }
                    val tries = sts.joinToString(", ") { "${it.spec.maxDeliver} on ${it.name}" }
                    "Decoupled in time by ${names.joinToString(" and ")}: if $to is down, messages wait on the stream (lag) " +
                        "and $from carries on. At least once: a slow ack means a duplicate, and after the last try ($tries) " +
                        "a message is dead-lettered."
                }
                Coupling.EVENT ->
                    "Fire and forget, at most once: $from never hears back. If $to is down, the events are lost, " +
                        "and nobody notices at once."
                Coupling.DEDUPE ->
                    "The idempotency check (I is on): every delivery records its message id in $to before it can be acked. " +
                        "No database, no acks: the stream backs up and dead-letters, and $to has more work to do."
            }
            t.wrap(why, Pal.WHITE)
        }
        val st = e.to.stats.snapshot(sim.now)
        t.add(
            "$to now: " to Pal.LIGHT,
            "%.1f RPS  Err %.1f%%  P99 %dms".format(st.perSecond, st.errorRate * 100, st.p99.toInt()) to if (st.errorRate > 0.2) Pal.RED else Pal.WHITE,
            (e.to.incident?.let { "  ${it.label}" } ?: "") to Pal.RED,
        )
        return t
    }

    private fun clock(): String {
        val s = (sim.now / 1000).toLong()
        return "T+%02d:%02d".format(s / 60, s % 60)
    }

    /** Says when the error budget runs out (the SLO is breached), and when enough of it has been earned back. */
    private fun watchTheBudget() {
        val slo = "${(sim.topology.sloTarget * 100).toInt()}%"
        if (!budgetSpent && sim.budget.points <= 0.0) {
            budgetSpent = true
            shake = maxOf(shake, 0.4f)
            sim.log(Severity.BAD, "Error budget spent: the $slo SLO is breached and the pager goes off. Fix things (0), or N for a fresh shift")
        } else if (budgetSpent && sim.budget.fraction >= 0.2) {
            budgetSpent = false
            sim.log(Severity.GOOD, "The error budget is back to ${(sim.budget.fraction * 100).toInt()}%: within the $slo SLO again")
        }
    }

    private fun drawHud(g: Gfx) {
        g.rect(0, Layout.MAIN_TOP, VW, VH - Layout.MAIN_TOP, Pal.PANEL)
        g.rect(0, Layout.MAIN_TOP, VW, 1, Pal.MAROON)
        val y1 = 350.5f
        val y2 = 342f
        // a label in the body font, then its value in the chunky one
        fun stat(label: String, value: String, x: Float, y: Float, c: Color): Float {
            val vx = if (label.isEmpty()) x else g.text(label, x, y, Pal.LAVENDER, Font.SMALL) + 2.5f
            return g.text(value, vx, y, c) + 10f
        }
        var x = g.text("1UP", 4f, y1, if (blink(2f)) Pal.RED else Pal.MAROON) + 8f
        x = stat("Score", "%06d".format(sim.score), x, y1, Pal.WHITE)
        x = stat("Hi-score", "%06d".format(hiScore), x, y1, Pal.YELLOW)
        x = g.text("SLO budget", x, y1, Pal.LAVENDER, Font.SMALL) + 3f
        val lives = ceil(sim.budget.points / (sim.budget.maxPoints / 5)).toInt()
        for (i in 0 until 5) {
            val alive = i < lives
            val warn = lives <= 1 && blink(4f)
            g.sprite(if (alive && !warn) "burger" else "burger_ghost", x + i * 11, y1 - 1)
        }
        // the exact budget left, as a little upright gauge after the burgers
        val gx = x + 56f
        val f = sim.budget.fraction.toFloat().coerceIn(0f, 1f)
        g.rect(gx, y1 - 1, 2f, 8f, Pal.GREY)
        g.rect(gx, y1 - 1, 2f, 8f * f, if (f > 0.4f) Pal.GREEN else Pal.RED)
        x += 68f
        x = stat("", clock(), x, y1, Pal.LIGHT)
        x = stat("Speed", "×" + (if (speed < 1) "1/${(1 / speed).roundToInt()}" else "%.0f".format(speed)), x, y1, Pal.CYAN)
        val flagX = x

        // the keys for the overlays, right-aligned in two rows; the money goes just left of them
        fun keysRight(items: List<Pair<String, Boolean>>, y: Float): Float {
            var w = 0f
            for ((k, _) in items) w += g.keyHintWidth(listOf(k.substringBefore(' ')), k.substringAfter(' ')) + 5f
            val left = VW - 3f - w + 5f
            var kx = left
            for ((k, on) in items) kx = g.keyHint(listOf(k.substringBefore(' ')), k.substringAfter(' '), kx, y, if (on) Pal.YELLOW else Pal.LIGHT) + 5f
            return left
        }
        val keysLeft = keysRight(listOf("F1 Help" to false, "E Logs" to logMode, "S Schema" to schemaMode), y1)
        keysRight(listOf("G Map" to showGraph, "T Trace" to traceMode), y2)
        val moneyLeft = drawMoney(g, keysLeft - 10f, y1, y2)

        val flag = when {
            sim.spikeActive -> "Tour bus!" to if (blink(4f)) Pal.ORANGE else Pal.RED
            paused && blink(2f) -> "Inspecting" to Pal.YELLOW
            else -> null
        }
        if (flag != null && flagX + g.measure(flag.first) < moneyLeft - 6f) g.text(flag.first, flagX, y1, flag.second)

        val st = sim.requestStats.snapshot(sim.now)
        val ok = 1 - st.errorRate
        x = stat("RPS", "%.1f".format(st.perSecond), 4f, y2, Pal.WHITE)
        x = stat("Load", loadText(), x, y2, Pal.WHITE)
        x = g.keyCap("+", x - 6f, y2) + 1f
        x = g.keyCap("−", x, y2) + 9f
        x = stat("OK", "%.1f%%".format(ok * 100), x, y2, if (ok >= sim.topology.sloTarget) Pal.GREEN else Pal.RED)
        x = stat("P50", "${st.p50.toInt()} ms", x, y2, Pal.WHITE)
        x = stat("P99", "${st.p99.toInt()} ms", x, y2, if (st.p99 > 2500) Pal.RED else if (st.p99 > 1500) Pal.ORANGE else Pal.WHITE)
        x = stat("In flight", "${sim.activeRequests.size}", x, y2, Pal.WHITE)
        // the failures by status code, as many as fit before the money
        val codes = sim.failuresByCode.entries.sortedByDescending { it.value }.map { "${it.key}×${it.value}" }
        val room = moneyLeft - 8f
        for ((i, c) in codes.withIndex()) {
            val more = if (i < codes.size - 1) g.measure("  …", Font.SMALL) else 0f
            if (x + g.measure(c, Font.SMALL) + more > room) {
                g.text("…", x, y2, Pal.RED, Font.SMALL)
                break
            }
            x = g.text(c, x, y2, Pal.RED, Font.SMALL) + 4f
        }
    }

    /** Where the money block sits on the HUD (left, right), for its tooltip. */
    private var moneyBox = 0f to 0f

    /** Column widths of the money block: they only grow, so the block doesn't jitter as the figures change. */
    private val moneyColW = FloatArray(3)

    /**
     * Lifetime revenue, costs and profit along the top row; under each figure, its average per hour over the last
     * minute. Right-aligned to [right]; returns its left edge.
     */
    private fun drawMoney(g: Gfx, right: Float, y1: Float, y2: Float): Float {
        class Col(val label: String, val total: Double, val perHour: Double, val totalColor: Color, val rateColor: Color)
        val cols = listOf(
            Col(
                "Revenue", sim.revenue, sim.revenuePerHour,
                if (sim.revenue < 0) Pal.RED else Pal.GREEN, if (sim.revenuePerHour < 0) Pal.RED else Pal.GREEN,
            ),
            Col("Costs", sim.bill, sim.costsPerHour, Pal.ORANGE, Pal.ORANGE),
            Col(
                "Profit", sim.profit, sim.profitPerHour,
                if (sim.profit < 0) Pal.RED else Pal.YELLOW, if (sim.profitPerHour < 0) Pal.RED else Pal.YELLOW,
            ),
        )
        val gap = 9f
        val rates = cols.map { "${money(it.perHour, cents = false)}/hr" }
        for ((i, c) in cols.withIndex()) {
            val need = g.measure(c.label, Font.SMALL) + 2.5f + maxOf(g.measure(money(c.total)), g.measure(rates[i], Font.SMALL))
            moneyColW[i] = maxOf(moneyColW[i], need)
        }
        val left = right - moneyColW.sum() - gap * (cols.size - 1)
        var cx = left
        for ((i, c) in cols.withIndex()) {
            val vx = g.text(c.label, cx, y1, Pal.LAVENDER, Font.SMALL) + 2.5f
            g.text(money(c.total), vx, y1, c.totalColor)
            g.text(rates[i], vx, y2, c.rateColor, Font.SMALL)
            cx += moneyColW[i] + gap
        }
        moneyBox = left to right
        return left
    }

    private fun moneyTip(): Tip {
        val t = Tip(MONEY)
        fun rate(d: Double) = "${money(d, cents = false)}/hr"
        t.add("The till: " to Pal.YELLOW, "lifetime, and per hour over the last minute" to Pal.WHITE)
        val p = sim.topology.pricing
        val rc = if (sim.revenue < 0) Pal.RED else Pal.GREEN
        t.add("Revenue " to Pal.LAVENDER, money(sim.revenue) to rc, " so far, " to Pal.LIGHT, rate(sim.revenuePerHour) to rc)
        t.add(
            "  Sales ${money(sim.sales / 100.0)} (${sim.succeeded} served)   Vouchers " to Pal.LIGHT,
            "−${money(sim.vouchers / 100.0)}" to Pal.RED, " (${sim.failed} angry)" to Pal.LIGHT,
        )
        t.wrap(
            "A served customer pays ${p.fastOrder}¢ when the order takes under ${p.fastMs.toInt()} ms, ${p.slowOrder}¢ when slower, " +
                "${p.degradedOrder}¢ without the soda, ${p.partialOrder}¢ for a partial order. Every angry customer gets a " +
                "${p.voucher}¢ voucher: an unhappy customer costs more than a happy one brings in.",
            Pal.GREY,
        )
        t.add(
            "Costs " to Pal.LAVENDER, money(sim.bill) to Pal.ORANGE, " so far, " to Pal.LIGHT, rate(sim.costsPerHour) to Pal.ORANGE,
            "  (right now ${rate(sim.billPerHour)})" to Pal.LIGHT,
        )
        val own = sim.services.filter { !it.spec.external && !it.spec.serverless }.sumOf { it.cost }
        val fn = sim.services.filter { it.spec.serverless }.sumOf { it.cost }
        val fees = sim.services.filter { it.spec.external }.sumOf { it.cost }
        t.add(
            "  Pods ${money(own)}   Floor crew ${money(sim.crewCost)}   Serverless ${money(fn)}   Third-party fees ${money(fees)}" to Pal.LIGHT,
        )
        val pc = if (sim.profit < 0) Pal.RED else Pal.YELLOW
        val prc = if (sim.profitPerHour < 0) Pal.RED else Pal.YELLOW
        t.add("Profit " to Pal.LAVENDER, money(sim.profit) to pc, " so far, " to Pal.LIGHT, rate(sim.profitPerHour) to prc)
        val margin = if (sim.revenuePerHour > 0) " Margin over the last minute: %.0f%%.".format(sim.profitPerHour / sim.revenuePerHour * 100) else ""
        t.wrap("The score is the profit, in cents.$margin", Pal.GREY)
        return t
    }

    private fun drawHint(g: Gfx) {
        g.rect(0, Layout.HINT_Y - 1, VW, 10, Pal.PANEL)
        val y = Layout.HINT_Y + 1f
        val sv = selectedView
        var x = g.text("▶ ", 3f, y, Pal.YELLOW, Font.SMALL)
        x = g.text(sv.service.name, x, y, Pal.YELLOW, Font.BOLD)
        sv.service.spec.nickname?.let { x = g.text(" ($it)", x, y, Pal.LAVENDER, Font.SMALL) }
        x += 7f
        val menu = if (failureMenu) Pal.RED else Pal.LIGHT
        x = g.keyHint(listOf("F"), "Fail", x, y, menu) + 5f
        x = g.keyHint(listOf("0"), "Fix", x, y, Pal.LIGHT) + 5f
        x = g.keyHint(listOf("K"), "Kill", x, y, Pal.LIGHT) + 5f
        x = g.keyHint(listOf("↑", "↓"), "Pods", x, y, Pal.LIGHT) + 5f
        x = g.keyHint(listOf("Space"), "Inspect", x, y, if (paused) Pal.YELLOW else Pal.LIGHT) + 5f
        if (sim.streamsOf(sv.service).any { it.deadLetters.isNotEmpty() }) g.keyHint(listOf("X"), "Redrive", x, y, Pal.RED)
        val toggles = listOf(
            "R" to ("Retry" to config.retriesEnabled),
            "C" to ("CB" to config.circuitBreakersEnabled),
            "A" to ("HPA" to config.autoscalingEnabled),
            "L" to ("Limit" to config.rateLimiterEnabled),
            "D" to ("Deadline" to config.deadlinePropagation),
            "M" to ("Monkey" to config.chaosMonkey),
            "W" to ("Crew" to config.crewHelps),
            "I" to ("Idem" to config.idempotentConsumers),
            "J" to ("Partial" to config.partialOrders),
            "Q" to ("Bulkhead" to config.bulkheadsEnabled),
        )
        // on: green, off: grey
        var w = 0f
        for ((k, t) in toggles) w += g.keyCapWidth(k) + 2f + g.measure(t.first, Font.SMALL) + 4f
        x = VW - 3f - w + 4f
        for ((k, t) in toggles) {
            val (label, on) = t
            x = g.keyCap(k, x, y, if (on) Pal.GREEN else Pal.GREY, if (on) Pal.NAVY else Pal.BLACK) + 2f
            x = g.text(label, x, y, if (on) Pal.GREEN else Pal.GREY, Font.SMALL) + 4f
        }
    }

    private fun drawTicker(g: Gfx) {
        g.rect(0, 0, VW, Layout.TICKER_H, Pal.BLACK)
        if (paused) {
            g.rect(0, 0, VW, Layout.TICKER_H, Pal.NAVY)
            var x = g.text("Inspection mode", 3f, 2.5f, if (blink(1.5f)) Pal.YELLOW else Pal.ORANGE) + 10f
            x = g.text("Time is frozen: hover over anything.", x, 2.5f, Pal.WHITE, Font.BOLD) + 12f
            x = g.keyHint(listOf("Space"), "Resume", x, 2.5f, Pal.LIGHT) + 8f
            x = g.keyHint(listOf("Enter"), "Step 100 ms", x, 2.5f, Pal.LIGHT) + 8f
            g.keyHint(listOf("Click"), "Select", x, 2.5f, Pal.LIGHT)
            return
        }
        val e = lastLog
        if (e == null) {
            var x = g.text("Welcome to Lil'Burg!", 3f, 2.5f, Pal.YELLOW) + 12f
            x = g.keyHint(listOf("+", "−"), "Load", x, 2.5f, Pal.LIGHT) + 8f
            x = g.keyHint(listOf("←", "→"), "Station", x, 2.5f, Pal.LIGHT) + 8f
            x = g.keyHint(listOf("T"), "Trace", x, 2.5f, Pal.LIGHT) + 8f
            x = g.keyHint(listOf("Space"), "Inspect", x, 2.5f, Pal.LIGHT) + 8f
            g.keyHint(listOf("F1"), "Help", x, 2.5f, Pal.LIGHT)
            return
        }
        val c = when (e.severity) {
            Severity.INFO -> Pal.LIGHT
            Severity.GOOD -> Pal.GREEN
            Severity.WARN -> Pal.ORANGE
            Severity.BAD -> Pal.RED
        }
        val s = (e.timeMs / 1000).toLong()
        val stamp = "%02d:%02d".format(s / 60, s % 60)
        if (tickerFlash > 0 && blink(8f)) g.rect(0, 0, VW, Layout.TICKER_H, c, 0.25f)
        val x = g.text(stamp, 3f, 2.5f, Pal.GREY, Font.BOLD)
        g.text(e.message, x + 6, 2.5f, c, Font.BOLD)
    }

    private fun drawBanner(g: Gfx, title: String, sub: String, color: Color) {
        g.rect(150, 150, 340, 60, Pal.BLACK, 0.85f)
        g.frame(150, 150, 340, 60, color)
        g.textCentered(title, VW / 2f, 182f, color, scale = 3, shadow = Pal.MAROON)
        g.textCentered(sub, VW / 2f, 160f, Pal.WHITE)
    }

    /** The first thing a shift shows: how to change the traffic and how to let the chaos monkey loose. */
    private fun drawIntro(g: Gfx) {
        if (introLeft <= 0f || showHelp || failureMenu) return
        val a = (introLeft / 0.6f).coerceAtMost(1f)
        val w = 250f
        val h = 66f
        val cx = (Layout.LOBBY_W + VW) / 2f
        val x = cx - w / 2f
        val y = 168f
        g.rect(x, y, w, h, Pal.BLACK, 0.9f * a)
        g.frame(x.toInt(), y.toInt(), w.toInt(), h.toInt(), Pal.YELLOW, a)
        g.textCentered("Your shift starts!", cx, y + h - 13f, Pal.YELLOW, alpha = a, shadow = Pal.MAROON)
        var ly = y + h - 26f
        for ((keys, label) in STARTER_KEYS) {
            g.keyHint(keys, label, x + 16f, ly, Pal.WHITE, alpha = a)
            ly -= 11f
        }
        g.textCentered("F1: all the other keys. Any key closes this.", cx, y + 4f, Pal.GREY, Font.SMALL, alpha = a)
    }

    private val helpCook = Look(
        Build.REGULAR, Outfit.CHEF, HeadShape.BIGNOSE, Hair.NONE, Hat.TOQUE_SQUASH, Extra.NONE, Stache.HANDLEBAR,
        Pal.WHITE, Pal.GREY, Folks.SKINS[1], Folks.HAIRS[1], 0,
    )

    private fun drawHelp(g: Gfx) {
        val left = 24
        val bottom = 20
        val top = 338
        g.rect(left, bottom, VW - 2 * left, top - bottom, Pal.BLACK, 0.95f)
        g.frame(left, bottom, VW - 2 * left, top - bottom, Pal.YELLOW)
        g.textCentered("How to run an enterprise burger joint", VW / 2f, top - 12f, Pal.YELLOW, shadow = Pal.RED)
        g.keyHint(listOf("F1"), "Close", VW - left - 32f, top - 11f, Pal.LIGHT)

        var y = top - 25f
        g.text("What you see", 36f, y, Pal.CYAN, Font.BOLD)
        y -= 12f
        val legend = listOf(
            "customer" to "A customer is one request. Gets impatient, fumes as the client timeout nears, storms out on errors. A number bubble: got a 202, waiting for pickup.",
            "cook" to "A cook is one pod.  Phone or nap: idle (over-provisioned).  Sweat: swamped.  Steam: a downstream call is failing.",
            "dots" to "Dots above a cook are worker threads: yellow busy, orange blocked on a call, purple wasted, red leaked.",
            "ticket" to "Tickets on the rail are requests queued for a free worker. Grey: the caller has already given up.",
            "stream" to "Orange tickets are a durable stream (async, at-least-once), pulled when a cook is free. Red: delivered again.",
            "patty" to "Flying items are RPC calls (tickets out) and responses (food back).  Burnt: a 500.  X: a 503 or 504.",
            "heart" to "The CB light is the circuit breaker: green closed, blinking yellow half-open, red open (failing fast).",
            "burger" to "Burgers in the HUD are what is left of the error budget for a ${(sim.topology.sloTarget * 100).toInt()}% SLO.",
            "server" to "Pink shirts are the floor crew: shared spare capacity. They help congested stations, otherwise do the chores.",
            "tp" to "The restrooms are serverless: no staff. Stalls light up on demand (cold start) and go dark when idle (\$0/hr).",
        )
        for ((icon, text) in legend) {
            when (icon) {
                "customer" -> Folks.drawHead(g, Folks.customer(5), Face.HAPPY, 46f, y - 6)
                "cook" -> Folks.drawHead(g, helpCook, Face.FOCUS, 46f, y - 6)
                "server" -> {
                    g.rect(41f, y - 7, 10f, 3f, Pal.PINK)
                    Folks.drawHead(g, Folks.cook("server", 1007), Face.HAPPY, 46f, y - 6)
                }
                "dots" -> {
                    g.rect(40f, y + 1, 2f, 2f, Pal.YELLOW); g.rect(43f, y + 1, 2f, 2f, Pal.ORANGE)
                    g.rect(46f, y + 1, 2f, 2f, Pal.LAVENDER); g.rect(49f, y + 1, 2f, 2f, Pal.GREY)
                }
                "stream" -> g.sprite("ticket", 41f, y - 2, tint = STREAM_TINT)
                else -> g.sprite(icon, 40f, y - 1)
            }
            g.text(text, 60f, y, Pal.WHITE, Font.SMALL)
            y -= 11.4f
        }

        y -= 3f
        val kx = g.text("Keys", 36f, y, Pal.CYAN, Font.BOLD)
        g.text("   The selected station is the yellow one; most keys act on it.", kx, y, Pal.GREY, Font.SMALL)
        y -= 11f
        val keys = listOf(
            (listOf("+", "−") to "Load: customers per second") to (listOf("U") to "Tour bus: 4× traffic for 8 s"),
            (listOf("←", "→", "Tab") to "Select a station (or click it)") to (listOf("W") to "Floor crew may open a till"),
            (listOf("↑", "↓") to "Hire / send home a cook (pod)") to (listOf("R", "C", "A") to "Retries / circuit breakers / autoscaler"),
            (listOf("Space", "P") to "Pause and inspect: hover anything") to (listOf("L") to "Ingress rate limiter (the bouncer)"),
            (listOf("Enter") to "Step 100 ms while paused") to (listOf("D") to "Deadlines: drop stale work, refuse late calls"),
            (listOf("T") to "Trace: the customer's face on every message") to (listOf("I", "J", "Q") to "Idempotent / partial orders / bulkheads"),
            (listOf("S") to "Schema inspector: the message contracts") to (listOf("M") to "Chaos monkey"),
            (listOf("F") to "Failure modes menu: 9 ways to break") to (listOf("G") to "Map: how each station depends on the next"),
            (listOf("1-9") to "Break the selected station (with Shift: all)") to (listOf(",", ".") to "Slower / faster time"),
            (listOf("0") to "Fix the selected station (with Shift: all)") to (listOf("X") to "Redrive its dead letters (with Shift: all)"),
            (listOf("Z", "B") to "Shortcuts: throttle / bad deploy") to (listOf("F1", "H", "N", "Esc") to "Help / new shift / quit"),
            (listOf("K") to "Kill a pod") to (listOf("E") to "Enterprise logs + dead letters (Shift+E: level)"),
        )
        for ((l, r) in keys) {
            for ((col, entry) in listOf(36f to l, 330f to r)) {
                var cx = col
                for (k in entry.first) cx = g.keyCap(k, cx, y) + 1f
                g.text(entry.second, col + 48f, y, Pal.LIGHT, Font.SMALL)
            }
            y -= 8.4f
        }

        y -= 4f
        g.text("Things to try", 36f, y, Pal.CYAN, Font.BOLD)
        y -= 9.5f
        val tries = listOf(
            "Kill the only barista (hot-drinks, K): a pink server runs in to help, and the tables wait meanwhile.",
            "DNS failure vs cert expired on the bank-api: slow failure vs fast failure.  Power out the patty-cache.",
            "Leak the order-service pool, then pause and hover the red slots.  Turn the load down: the restrooms go dark.",
            "Throttle the fryer (Z): fries outlast the 2 s ack deadline and get made twice. I makes the repeats harmless.",
            "Bad-deploy the fryer (B), then E: fries dead-letter, customers get the rest and a refund. Fix it (0), then redrive (X).",
        )
        for (t in tries) {
            g.text("•", 40f, y, Pal.ORANGE, Font.SMALL)
            g.text(t, 47f, y, Pal.ORANGE, Font.SMALL)
            y -= 8.4f
        }
    }

    /** A text cursor that writes coloured runs top-down and word-wraps long ones (continuing indented). */
    private class Pen(val g: Gfx, val left: Float, var y: Float, val right: Float, val bottom: Float) {
        private var x = left
        private var lineLeft = left
        var clipped = false

        fun run(text: String, c: Color, font: Font = Font.SMALL) {
            if (clipped) return
            for (m in WORD_PIECE.findAll(text)) {
                var piece = m.value
                var w = g.measure(piece, font)
                if (x + w > right && x > lineLeft + 12f && piece.isNotBlank()) {
                    newline()
                    x = lineLeft + 6f
                    if (clipped) return
                    piece = piece.trimStart()
                    w = g.measure(piece, font)
                }
                g.text(piece, x, y, c, font)
                x += w
            }
        }

        fun newline(extra: Float = 0f) {
            x = left
            y -= TIP_LH + extra
            if (y < bottom) clipped = true
        }

        /** One line of runs; [indent] is in steps of about a character. */
        fun line(vararg runs: Pair<String, Color>, indent: Int = 0, font: Font = Font.SMALL) {
            if (clipped) return
            lineLeft = left + indent * 3f
            x = lineLeft
            for ((t, c) in runs) run(t, c, font)
            newline()
        }
    }

    private fun drawSchemaPanel(g: Gfx) {
        val px = 0
        val py = Layout.MAIN_Y
        val pw = Layout.LOBBY_W - 2
        val ph = Layout.MAIN_TOP - Layout.MAIN_Y
        g.rect(px, py, pw, ph, Pal.PANEL)
        g.frame(px, py, pw, ph, Pal.CYAN)
        val hy = Layout.MAIN_TOP - 11f
        val hx = g.text("Schema", 5f, hy, Pal.YELLOW, shadow = Pal.RED)
        g.text(" inspector", hx, hy, Pal.CYAN, Font.BOLD)
        val keysW = g.keyHintWidth(listOf("S"), "Close") + 5f + g.keyHintWidth(listOf("←", "→"), "Station")
        val kx = g.keyHint(listOf("S"), "Close", pw - 4f - keysW, hy, Pal.LIGHT) + 5f
        g.keyHint(listOf("←", "→"), "Station", kx, hy, Pal.LIGHT)

        val sv = selectedView
        val svc = sv.service
        val api = svc.spec.api
        val pen = Pen(g, 6f, Layout.MAIN_TOP - 24f, pw - 4f, py + 4f)
        pen.line(
            svc.name to Pal.WHITE, (svc.spec.nickname?.let { " ($it)" } ?: "") to Pal.LIGHT,
            (if (svc.spec.external) "  (3rd party)" else "") to Pal.LAVENDER,
            font = Font.BOLD,
        )
        if (api == null) {
            pen.line("No contract declared." to Pal.RED)
            return
        }
        pen.line("Via " to Pal.LAVENDER, api.transport to Pal.ORANGE, "  ${api.qualifiedName}" to Pal.LIGHT)
        pen.line("rpc " to Pal.LAVENDER, api.method to Pal.YELLOW, "(" to Pal.GREY, api.request.name to Pal.CYAN, ")" to Pal.GREY, font = Font.MONO)
        pen.line("returns " to Pal.LAVENDER, api.response.name to Pal.GREEN, indent = 4, font = Font.MONO)
        pen.newline(1f)

        fun message(arrow: String, kind: String, m: Message, color: Color) {
            pen.line("$arrow $kind " to Pal.LAVENDER, m.name to color, " {" to Pal.GREY)
            for (f in m.fields) {
                pen.line(
                    "%2d ".format(f.tag) to Pal.GREY,
                    f.typeLabel to Pal.ORANGE,
                    " ${f.name}" to Pal.WHITE,
                    indent = 2,
                    font = Font.MONO,
                )
                if (f.enumValues.isNotEmpty()) pen.line(f.enumValues.joinToString(" | ") to Pal.LAVENDER, indent = 8, font = Font.MONO)
                Schemas.shared.firstOrNull { it.name == f.type }?.let { nested ->
                    pen.line("= {${nested.fields.joinToString(", ") { it.name + if (it.repeated) "[]" else "" }}}" to Pal.GREY, indent = 8, font = Font.MONO)
                }
            }
            pen.line("}" to Pal.GREY, font = Font.MONO)
        }
        message(">", "Request", api.request, Pal.CYAN)
        message("<", "Response", api.response, Pal.GREEN)
        pen.line("< On error " to Pal.LAVENDER, "Status" to Pal.RED, " {code, reason, retryable}" to Pal.GREY)
        pen.newline(1f)
        pen.line("Envelope on every call: " to Pal.LAVENDER, Schemas.ENVELOPE.fields.joinToString(" ") { it.name } to Pal.LIGHT)
        pen.newline(1f)

        val callers = edges.filter { it.second === svc }.map { it.first.name }.distinct()
        val callees = edges.filter { it.first === svc }.map { it.second }.distinct()
        pen.line("Called by: " to Pal.LAVENDER, (if (svc === sim.ingress) "Customers (public)" else callers.joinToString(", ")) to Pal.CYAN)
        if (callees.isNotEmpty()) {
            pen.line(
                "Calls: " to Pal.LAVENDER,
                callees.joinToString(", ") { "${it.name}.${it.spec.api?.method ?: "?"}" } to Pal.CYAN,
            )
        }
        val pulls = sim.streamsOf(svc)
        if (pulls.isNotEmpty()) {
            pen.line("Pulls: " to Pal.LAVENDER, pulls.joinToString(", ") { "${it.name} (${it.spec.api?.request?.name ?: "?"})" } to STREAM_TINT)
        }
        val pubs = sim.topology.links.filter { it.from == svc.name && it.kind == LinkKind.STREAM }.mapNotNull { it.stream }.distinct()
        if (pubs.isNotEmpty()) pen.line("Publishes: " to Pal.LAVENDER, pubs.joinToString(", ") { it } to STREAM_TINT)
        pen.newline(1f)

        val ex = lastExchange[svc]
        if (ex == null) {
            pen.line("Waiting for traffic..." to Pal.GREY)
            return
        }
        val s = (ex.at / 1000).toLong()
        val xApi = apiOf(ex.job) ?: api
        pen.line(
            (if (ex.job.message != null) "Last stream delivery " else "Last exchange on the wire ") to Pal.YELLOW,
            "T+%02d:%02d".format(s / 60, s % 60) to Pal.GREY,
        )
        val env = Schemas.envelope(ex.job).filter { it.first in setOf("trace_id", "span_id", "attempt", "deadline_ms") }
        pen.line("meta {" to Pal.LAVENDER, env.joinToString(", ") { "${it.first}: ${it.second}" } to Pal.LIGHT, "}" to Pal.LAVENDER, font = Font.MONO)
        val req = Schemas.sample(xApi.request, ex.job.request, ex.job.createdAt)
        pen.line("> " to Pal.CYAN, "${xApi.request.name} {" to Pal.CYAN, req.joinToString(", ") { "${it.first}: ${it.second}" } to Pal.WHITE, "}" to Pal.CYAN, font = Font.MONO)
        val o = ex.outcome
        if (o.ok) {
            val resp = Schemas.sample(xApi.response, ex.job.request, ex.at)
            pen.line(
                "< ${o.code} OK ${ex.latencyMs.toInt()}ms " to Pal.GREEN,
                "${xApi.response.name} {" to Pal.GREEN,
                resp.joinToString(", ") { "${it.first}: ${it.second}" } to Pal.WHITE,
                "}" to Pal.GREEN,
                font = Font.MONO,
            )
        } else {
            pen.line(
                "< ${o.code} ${ex.latencyMs.toInt()}ms Status {" to Pal.RED,
                "code: ${o.code}, reason: \"${o.reason}\", retryable: ${Schemas.retryable(o.code)}" to Pal.WHITE,
                "}" to Pal.RED,
                font = Font.MONO,
            )
        }
        if (ex.job.abandoned) pen.line("(caller had already given up: wasted work)" to Pal.LAVENDER)
        if (pen.clipped) g.text("…", pw - 10f, py + 3f, Pal.GREY, Font.SMALL)
    }

    // =========================================================================================
    // Failure menu
    // =========================================================================================

    private val menuX = 212
    private val menuY = 44
    private val menuW = 416
    private val menuH = 286
    private fun menuRowY(i: Int) = menuY + menuH - 46 - i * 25

    private fun menuRowAt(px: Float, py: Float): Int {
        if (px < menuX || px > menuX + menuW) return -1
        return Incident.entries.indices.firstOrNull { i -> py >= menuRowY(i) - 12 && py < menuRowY(i) + 13 } ?: -1
    }

    private fun drawFailureMenu(g: Gfx) {
        g.rect(menuX, menuY, menuW, menuH, Pal.BLACK, 0.94f)
        g.frame(menuX, menuY, menuW, menuH, Pal.RED)
        val svc = selectedView.service
        val x = g.text("Failure modes", menuX + 8f, menuY + menuH - 14f, Pal.RED, shadow = Pal.MAROON)
        g.text(" for ${svc.name}", x, menuY + menuH - 14f, Pal.YELLOW)
        var hx = menuX + 8f
        val hy = menuY + menuH - 26f
        hx = g.keyHint(listOf("1-9"), "Break it", hx, hy, Pal.LIGHT) + 7f
        hx = g.keyHint(listOf("Shift", "1-9"), "Break every station", hx, hy, Pal.LIGHT) + 7f
        hx = g.keyHint(listOf("0"), "Fix", hx, hy, Pal.LIGHT) + 7f
        hx = g.keyHint(listOf("Shift", "0"), "Fix all", hx, hy, Pal.LIGHT) + 7f
        g.keyHint(listOf("F"), "Close", hx, hy, Pal.LIGHT)
        val hovered = menuRowAt(mouseX, mouseY)
        for ((i, inc) in Incident.entries.withIndex()) {
            val ry = menuRowY(i).toFloat()
            val active = svc.incident == inc
            if (active || i == hovered) g.rect(menuX + 2f, ry - 12f, menuW - 4f, 24f, if (active) Pal.MAROON else Pal.NAVY, 0.7f)
            g.keyCap("${i + 1}", menuX + 8f, ry, Pal.CYAN)
            g.text(inc.label, menuX + 24f, ry, if (active) Pal.YELLOW else Pal.WHITE)
            g.text(inc.technical, menuX + 104f, ry + 1f, Pal.LAVENDER, Font.SMALL)
            g.text(inc.joke, menuX + 24f, ry - 9f, Pal.ORANGE, Font.SMALL)
            val elsewhere = sim.services.count { it.incident == inc }
            if (active) g.text("Active", menuX + menuW - 34f, ry - 9f, if (blink(2f)) Pal.RED else Pal.ORANGE, Font.SMALL)
            else if (elsewhere > 0) g.text("On $elsewhere", menuX + menuW - 34f, ry - 9f, Pal.GREY, Font.SMALL)
        }
        g.text("Shortcuts: Z throttled, B bad deploy, K kill a pod. The chaos monkey (M) picks from this list.",
            menuX + 8f, menuY + 4f, Pal.GREY, Font.SMALL)
    }

    // =========================================================================================
    // Inspection mode (paused): hover anything for details
    // =========================================================================================

    /**
     * One logical line of a tooltip: coloured runs, word-wrapped when drawn. Wrapped lines continue at the width
     * of [hang] (so bullets and indented items keep their indent).
     */
    private class TipLine(val runs: List<Pair<String, Color>>, val hang: String, val font: Font)

    private class Tip(val border: Color) {
        val lines = ArrayList<TipLine>()

        /** A line of coloured runs; if it wraps, it continues under its own indentation. */
        fun add(vararg segs: Pair<String, Color>) {
            val runs = segs.filter { it.first.isNotEmpty() }
            lines += TipLine(runs, runs.firstOrNull()?.first?.takeWhile { it == ' ' } ?: "", Font.SMALL)
        }

        /** Code (message payloads), in the monospace font. */
        fun code(vararg segs: Pair<String, Color>) {
            val runs = segs.filter { it.first.isNotEmpty() }
            lines += TipLine(runs, (runs.firstOrNull()?.first?.takeWhile { it == ' ' } ?: "") + "  ", Font.MONO)
        }

        /** A paragraph; with a [lead] (a bullet) it hangs after the bullet, else continues at [indent]. */
        fun wrap(text: String, c: Color, indent: String = "", lead: String = "") {
            lines += if (lead.isEmpty()) TipLine(listOf(text to c), indent, Font.SMALL) else TipLine(listOf("$lead $text" to c), "$lead ", Font.SMALL)
        }
    }

    /**
     * Something the mouse can point at. [tier] says how specific it is: 0 small things (messages, tickets,
     * thread dots, plates), 1 people, 2 fixtures, 3 a whole station. [key] identifies it from frame to frame.
     */
    private class Hover(
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val key: Any? = null,
        val tier: Int = 3,
        val tip: () -> Tip,
    ) {
        /** How far the point is from the box (0 inside it). */
        fun dist(px: Float, py: Float): Float {
            val dx = maxOf(x - px, 0f, px - (x + w))
            val dy = maxOf(y - py, 0f, py - (y + h))
            return sqrt(dx * dx + dy * dy)
        }

        fun centreDist(px: Float, py: Float): Float {
            val dx = px - (x + w / 2)
            val dy = py - (y + h / 2)
            return sqrt(dx * dx + dy * dy)
        }
    }

    /** What the pointer was on last time, so it stays put while the mouse wobbles in the gaps. */
    private var hoverKey: Any? = null

    private fun ms(v: Double) = "${v.toLong().coerceAtLeast(0)}ms"

    /** Simulated milliseconds as seconds: "1.5 s", "12 s". */
    private fun secs(v: Double) = "%.1f s".format(v / 1000.0).replace(".0 s", " s")
    private fun podName(svc: Service, pod: Pod) = podLabel(pod)
    private fun callerName(job: Job) = job.parent?.service?.name ?: "The customer"

    /**
     * What the mouse points at, forgivingly: whatever is right under it (the most specific thing, then the one
     * nearest its centre); else, in a gap, the target it was already on as long as it stays close; else the nearest
     * small target within a few pixels; else the station underneath.
     */
    private fun findHover(mx: Float, my: Float): Hover? {
        val near = hoverTargets(mx, my)
        val pick = near.filter { it.tier < 3 && it.dist(mx, my) == 0f }
            .minWithOrNull(compareBy<Hover>({ it.tier }, { it.centreDist(mx, my) }))
            ?: near.firstOrNull { it.tier < 3 && it.key != null && it.key == hoverKey }
            ?: near.filter { it.tier < 3 && it.dist(mx, my) <= HOVER_REACH[it.tier] }
                .minWithOrNull(compareBy<Hover>({ it.dist(mx, my) }, { it.tier }))
            ?: near.firstOrNull { it.tier == 3 && it.dist(mx, my) == 0f }
        hoverKey = pick?.key
        return pick
    }

    /** Every hover target within [HOVER_STICKY] pixels of the mouse. */
    private fun hoverTargets(mx: Float, my: Float): List<Hover> {
        val out = ArrayList<Hover>()
        if (!logMode && my >= Layout.MAIN_TOP && mx in moneyBox.first - 2f..moneyBox.second + 2f) {
            out += Hover(moneyBox.first, Layout.MAIN_TOP + 1f, moneyBox.second - moneyBox.first, VH - Layout.MAIN_TOP - 2f, "money", 2) { moneyTip() }
            return out
        }
        if (logMode || mx < 0 || my < Layout.MAIN_Y || my >= Layout.MAIN_TOP) return out
        // in schema mode the lobby is the inspector panel
        if (schemaMode && mx < Layout.LOBBY_W) return out
        fun add(x: Float, y: Float, w: Float, h: Float, key: Any?, tier: Int, tip: () -> Tip) {
            if (schemaMode && x + w / 2 < Layout.LOBBY_W) return
            val hv = Hover(x, y, w, h, key, tier, tip)
            if (hv.dist(mx, my) <= HOVER_STICKY) out += hv
        }
        for (f in flights) {
            if (f.t < 0f) continue
            val (fx, fy) = flightPos(f)
            add(fx - 5, fy - 5, 10f, 10f, f, 0) { flightTip(f) }
        }
        if (showGraph || schemaMode) for (t in edgeTags) add(t.x, t.y, t.w, t.h, t.edge, 0) { linkTip(t.edge) }
        for ((m, w) in crewWalkers) add(w.x - 7, w.y - 1, 14f, 26f, m, 1) { crewTip(m) }

        // the lobby
        for (c in customers) {
            if (c.stage == Stage.STALL) continue
            add(c.x - 7, c.y, 14f, 24f, c, 1) { customerTip(c) }
        }
        dining?.let { dv ->
            for (i in mess.indices) {
                val m = mess[i] ?: continue
                val (x, y) = messPos(i)
                add(x - 1, y - 2, 9f, 8f, m, 0) { messTip(m) }
            }
            val q = dv.service.queue
            for (i in 0 until minOf(q.size, 4)) {
                val job = q[i]
                add(Layout.CART_X + 1f + i * 6f, 290f, 5f, 8f, job, 0) { ticketTip(dv.service, job, i, q.size) }
            }
            add(dv.x.toFloat(), dv.y.toFloat(), dv.w.toFloat(), dv.h.toFloat(), dv, 3) { stationTip(dv) }
        }
        restroom?.let { rv ->
            for (i in 0 until Layout.STALLS) {
                val sx = Layout.stallX(i).toFloat()
                stallMess[i]?.let { m -> add(sx, Layout.WC_Y + 6f, 13f, 7f, m, 0) { messTip(m) } }
                add(sx, Layout.STALL_FEET_Y, 13f, 30f, "stall$i", 2) { stallTip(rv.service, i) }
            }
            add(rv.x.toFloat(), rv.y.toFloat(), rv.w.toFloat(), rv.h.toFloat(), rv, 3) { stationTip(rv) }
        }
        for (i in shelf.indices) {
            val item = shelf[i] ?: continue
            if (!item.landed) continue
            val (x, y) = Layout.shelfSlot(i)
            add(x - 1, y - 1, 10f, 11f, item, 0) { shelfTip(item) }
        }

        // the gateway's cashiers
        val cashiers = sim.ingress.pods.filter { it.state != PodState.GONE }
        for (i in 0 until windows()) {
            val pod = cashiers.getOrNull(i)?.takeIf { it.crew == null } ?: continue
            add(cashierX - 8f, Layout.windowY(i) - 9f, 16f, 26f, pod, 1) { podTip(sim.ingress, pod) }
        }
        add(gateway.x.toFloat(), gateway.y.toFloat(), gateway.w.toFloat(), gateway.h.toFloat(), gateway, 3) { stationTip(gateway) }

        // the kitchen
        for (sv in stations) {
            if (mx < sv.x - HOVER_STICKY || mx > sv.x + sv.w + HOVER_STICKY || my < sv.y - HOVER_STICKY || my > sv.y + sv.h + HOVER_STICKY) continue
            val svc = sv.service
            for ((i, pod) in svc.pods.filter { it.state != PodState.GONE }.take(5).withIndex()) {
                if (pod.crew != null) continue // hovered as floor crew
                val workers = svc.spec.workersPerPod
                if (workers <= 8 && pod.state != PodState.CRASHED && pod.state != PodState.STARTING) {
                    for (d in 0 until workers) {
                        val dx = podX(sv, i) - 6f + (d % 4) * 3f
                        val dy = podDotY(sv) + (d / 4) * 3f
                        add(dx - 0.5f, dy - 0.5f, 3f, 3f, pod to d, 0) { slotTip(svc, pod, d) }
                    }
                }
                add(podX(sv, i) - 8f, podY(sv) - 1, 16f, 27f, pod, 1) { podTip(svc, pod) }
            }
            val railX = sv.x + 36f
            val ty = sv.y + 90f - 8f
            val q = svc.queue
            val maxTickets = (sv.w - 40 - 8) / 6
            val shown = minOf(q.size, maxTickets)
            for (i in 0 until shown) {
                val job = q[i]
                add(railX + 1f + i * 6f, ty, 5f, 8f, job, 0) { ticketTip(svc, job, i, q.size) }
            }
            val backlog = streamBacklog(svc)
            for (j in 0 until minOf(backlog.size, maxTickets - shown)) {
                val m = backlog[j]
                add(railX + 1f + (shown + j) * 6f, ty, 5f, 8f, m, 0) {
                    messageTip(m, "On the stream, waiting to be pulled (lag position ${j + 1} of ${backlog.size})")
                }
            }
            // the "DLQ n" readout (right-aligned under the lag, see drawStation)
            if (sim.streamsOf(svc).any { it.deadLetters.isNotEmpty() }) {
                add(sv.x + sv.w - 32f, sv.y + 66f, 30f, 8f, "dlq:${svc.name}", 2) { dlqTip(svc) }
            }
            add(sv.x.toFloat(), sv.y.toFloat(), sv.w.toFloat(), sv.h.toFloat(), sv, 3) { stationTip(sv) }
        }
        return out
    }

    private fun flightTip(f: Flight): Tip {
        if (f.stock) {
            val t = Tip(Pal.GREEN)
            t.add("Patty for the heat lamp" to Pal.GREEN)
            t.add(f.from.name to Pal.WHITE, " → " to Pal.GREY, f.to.name to Pal.WHITE)
            t.wrap(
                "Cooked in the same batch as a burger's patty, after a miss. Under the lamp it keeps ${((f.to.spec.cache?.ttlMs ?: 0.0) / 1000).toInt()} s; " +
                    "the next lookups take it instead of going to the grill.",
                Pal.LIGHT,
            )
            return t
        }
        f.message?.let { m ->
            return if (f.outcome != null) {
                messageTip(m, "Dish done and acked: on its way to the pass (${sim.stream(m.request.trail!!.order.join).consumer.name})")
            } else {
                messageTip(m, "Published to stream ${m.stream.name}: on its way to the broker")
            }
        }
        val job = f.job!!
        val o = f.outcome
        val color = when {
            o == null -> Pal.CYAN
            o.ok -> Pal.GREEN
            else -> Pal.RED
        }
        val t = Tip(color)
        val api = job.service.spec.api
        t.add((if (job.async) "Event" else if (o == null) "Request" else if (o.ok) "Response" else "Error") + " in flight" to color)
        t.add(f.from.name to Pal.WHITE, " → " to Pal.GREY, f.to.name to Pal.WHITE)
        if (api != null) t.add("${api.method} via ${api.transport}" to Pal.LAVENDER)
        contractLines(t, job)
        val msg = when {
            o == null -> api?.request
            o.ok -> api?.response
            else -> null
        }
        if (msg != null) {
            t.code("${msg.name} {" to color)
            val at = if (o == null) job.createdAt else job.finishedAt
            for ((k, v) in Schemas.sample(msg, job.request, at)) {
                if (k == "value" && job.outcome == Outcome.MISS) continue // a miss comes back empty
                t.code("  $k: " to Pal.LIGHT, (if (k == "hit") (job.outcome != Outcome.MISS).toString() else v) to Pal.WHITE)
            }
            t.code("}" to color)
        } else if (o != null) {
            t.code("Status {" to color)
            t.code("  code: " to Pal.LIGHT, "${o.code}" to Pal.WHITE)
            t.code("  reason: " to Pal.LIGHT, "\"${o.reason}\"" to Pal.WHITE)
            t.code("  retryable: " to Pal.LIGHT, Schemas.retryable(o.code).toString() to Pal.WHITE)
            t.code("}" to color)
        }
        val env = Schemas.envelope(job).toMap().mapValues { it.value.trim('"') }
        t.add("Trace ${env["trace_id"]} span ${env["span_id"]} parent ${env["parent_span_id"]}" to Pal.GREY)
        if (job.async) t.add("Async event: no deadline, no reply, no retry" to Pal.GREY)
        else t.add("Attempt ${env["attempt"]}  Deadline ${env["deadline_ms"]}ms" to Pal.GREY)
        if (o != null) t.add("Answered after ${ms(job.finishedAt - job.createdAt)}" to Pal.LIGHT)
        if (o == Outcome.MISS) t.wrap("A miss: nothing under the heat lamp, so the caller goes to the grill.", Pal.LIGHT)
        if (job.abandoned) t.wrap("The caller already gave up. Nobody will read this.", Pal.LAVENDER)
        return t
    }

    private fun nick(svc: Service) = svc.spec.nickname?.let { " ($it)" } ?: ""

    /** The contract a job works under: a stream delivery carries the stream's message, not the service's RPC. */
    private fun apiOf(job: Job) = job.message?.stream?.spec?.api ?: job.service.spec.api

    private fun dishName(leg: Leg) = lilburg.app.dishName(sim, leg)

    /** The dishes an order went out with. */
    private fun shipped(r: Request): List<String> {
        val trail = r.trail ?: return emptyList()
        return trail.order.legs.filter { it !in trail.missing }.map(::dishName)
    }

    /** The dishes an order went out without. */
    private fun missingDishes(r: Request): List<String> = r.trail?.missing?.map(::dishName) ?: emptyList()

    /** What lands on the pickup shelf: the menu item, or what there is of it. */
    private fun shelfSprite(r: Request): String {
        val dishes = shipped(r)
        if (r.trail?.missing.isNullOrEmpty() || dishes.isEmpty()) return endpointItem[r.endpoint] ?: "bag"
        return when {
            "burger" in dishes && "fries" in dishes -> "meal"
            "burger" in dishes -> "burger"
            "fries" in dishes -> "fries"
            "soda" in dishes -> "cup"
            else -> "bag"
        }
    }

    /** A station's dead-letter queues: what is in them, why, and what became of each customer. */
    private fun dlqTip(svc: Service): Tip {
        val t = Tip(Pal.RED)
        val streams = sim.streamsOf(svc)
        t.add("Dead-letter queue" to Pal.RED, "  ${svc.name}" to Pal.WHITE)
        for (st in streams) {
            if (st.deadLettered == 0L) continue
            t.add(
                "${st.name}  " to STREAM_TINT, "${st.deadLetters.size} in the queue" to Pal.WHITE,
                "  (${st.deadLettered} ever, ${st.redriven} redriven; after ${st.spec.maxDeliver} tries each)" to Pal.LIGHT,
            )
        }
        val dead = streams.flatMap { it.deadLetters }.sortedByDescending { it.settledAt }
        for (m in dead.take(6)) {
            val what = if (m.kind == MessageKind.LEG) m.leg?.let(::dishName) ?: "dish" else if (m.kind == MessageKind.JOIN) "packing" else "refund"
            t.add(
                "ORD-${m.request.id} " to Pal.WHITE, what to Pal.LIGHT, "  ${m.deadReason}" to Pal.RED,
                "  ${ms(sim.now - m.settledAt)} ago" to Pal.GREY,
            )
            val (fate, c) = deadLetterFate(m)
            t.add("    $fate" to c)
        }
        if (dead.size > 6) t.add("…and ${dead.size - 6} more" to Pal.GREY)
        t.wrap(
            "Nothing retries these by itself: the broker gave up. X redrives them onto the stream again, " +
                "but fix the cause first, or they just die again. The log viewer (E) lists them too.",
            Pal.GREY,
        )
        return t
    }

    private fun kindName(m: StreamMessage) = when (m.kind) {
        MessageKind.LEG -> if (m.leg?.optional == true) "A dish (optional)" else "A dish"
        MessageKind.JOIN -> "The whole order, to pack"
        MessageKind.REFUND -> "A refund (compensation)"
    }

    /** One message on a durable stream: where it is, how often it was tried, and the stream's contract. */
    private fun messageTip(m: StreamMessage, where: String): Tip {
        val st = m.stream
        val spec = st.spec
        val api = spec.api
        val t = Tip(if (m.state == MessageState.DEAD) Pal.RED else STREAM_TINT)
        t.add("${api?.request?.name ?: "Message"} for ORD-${m.request.id}" to STREAM_TINT, "  No.${orderNo(m.request)}" to Pal.WHITE)
        t.add("Stream ${st.name}" to Pal.WHITE, " via ${api?.transport ?: "NATS JetStream"}" to Pal.LAVENDER)
        t.add(kindName(m) to Pal.LIGHT, "  Msg ${"%04x".format(m.id and 0xffff)}" to Pal.GREY)
        t.wrap(where, Pal.YELLOW)
        val cur = m.current
        when (m.state) {
            MessageState.PENDING -> t.add(
                (if (m.deliveries == 0) "Not delivered yet" else "Delivered ${m.deliveries}×, not acked: coming round again") to
                    if (m.deliveries > 0) Pal.ORANGE else Pal.LIGHT,
                "  Waiting ${ms(sim.now - m.publishedAt)}" to Pal.LIGHT,
            )
            MessageState.IN_FLIGHT -> {
                t.add("Delivery ${m.deliveries} of ${spec.maxDeliver} in progress" to Pal.YELLOW)
                if (cur != null) {
                    val due = cur.createdAt + spec.ackWaitMs - sim.now
                    t.add("ACK due in ${ms(due.coerceAtLeast(0.0))}" to if (due < 300) Pal.RED else Pal.LIGHT)
                }
            }
            MessageState.ACKED -> t.add("Acked after ${m.deliveries} deliver${if (m.deliveries == 1) "y" else "ies"}, ${ms(m.settledAt - m.publishedAt)} on the stream" to Pal.GREEN)
            MessageState.DEAD -> t.add("Dead-lettered after ${m.deliveries} tries: ${m.deadReason}" to Pal.RED)
        }
        val older = m.deliveryJobs.filter { it !== cur && it.state != JobState.DONE }
        if (older.isNotEmpty()) {
            t.add("An earlier delivery is still cooking: if both finish, that's a duplicate" to Pal.RED)
        }
        if (m.stale) t.wrap("The customer is gone. Any work on this is wasted" + (if (config.deadlinePropagation) " (deadlines on: it will be dropped unread)." else "."), Pal.LAVENDER)
        streamContract(t, m)
        return t
    }

    /** What the publisher, the broker and the consumer of a durable stream each promise. */
    private fun streamContract(t: Tip, m: StreamMessage) {
        val st = m.stream
        val spec = st.spec
        val api = spec.api
        t.add("Contract" to Pal.YELLOW, " (at-least-once delivery)" to Pal.GREY)
        t.add(" publisher " to Pal.LIGHT, (m.publisher?.let { it.name + nick(it) } ?: "The order aggregator") to Pal.WHITE, ":" to Pal.LIGHT)
        val pub = arrayListOf("Publishes and moves on: never waits for the consumer")
        api?.callerDuties?.let { pub += it }
        for (d in pub) t.wrap(d, Pal.LIGHT, indent = "    ", lead = "  •")
        t.add(" broker " to Pal.LIGHT, "Stream ${st.name}" to Pal.WHITE, ":" to Pal.LIGHT)
        val broker = arrayListOf(
            "Keeps it until it is acked, even if every consumer is down",
            "No ACK within ${ms(spec.ackWaitMs)}, or a failure: delivers it again",
            "After ${spec.maxDeliver} tries: the dead-letter queue",
            "At most ${spec.maxInFlight} in flight; full at ${spec.maxBacklog} waiting",
        )
        for (d in broker) t.wrap(d, Pal.LIGHT, indent = "    ", lead = "  •")
        t.add(" consumer " to Pal.LIGHT, (st.consumer.name + nick(st.consumer)) to Pal.WHITE, ":" to Pal.LIGHT)
        val con = arrayListOf("Pulls when it has a free hand, acks only when the work is done")
        con += if (config.idempotentConsumers) "Idempotent (I is on): a repeat delivery has no side effects" else "Must be idempotent: it may see the same message twice"
        api?.calleeDuties?.let { con += it }
        for (d in con) t.wrap(d, Pal.LIGHT, indent = "    ", lead = "  •")
    }

    /**
     * The semantic contract of one call: what the caller promises (its deadline, its retries and
     * idempotency, whether it can live without the answer) and what the callee promises back.
     */
    private fun contractLines(t: Tip, job: Job) {
        val callee = job.service
        val caller = job.parent?.service
        val api = callee.spec.api
        val call = job.call
        t.add("Contract" to Pal.YELLOW, " (what each side promises)" to Pal.GREY)
        t.add(" caller " to Pal.LIGHT, (caller?.let { it.name + nick(it) } ?: "The customer") to Pal.WHITE, ":" to Pal.LIGHT)
        val mine = ArrayList<String>()
        if (job.async) {
            mine += "Publishes and moves on: won't wait or retry"
        } else {
            mine += if (caller == null) "Waits ${ms(call.timeoutMs)}, then walks out (client timeout)" else "Gives up after ${ms(call.timeoutMs)} (timeout)"
            if (call.retries > 0 && config.retriesEnabled) mine += "May retry ${call.retries}×: same request, same idempotency key"
            else if (call.retries > 0) mine += "Would retry ${call.retries}× (retries are off)"
            else mine += "No retries: one shot"
            if (call.optional) mine += "Can live without it: ships degraded if this fails"
            if (config.deadlinePropagation && caller != null) mine += "Passes its deadline down (stale work gets dropped)"
        }
        api?.callerDuties?.let { mine += it }
        for (d in mine) t.wrap(d, Pal.LIGHT, indent = "    ", lead = "  •")
        t.add(" callee " to Pal.LIGHT, (callee.name + nick(callee)) to Pal.WHITE, ":" to Pal.LIGHT)
        val theirs = ArrayList<String>()
        if (job.async) theirs += "Gets to it when it can (consumer lag is allowed)"
        else if (api != null) theirs += "Answers with ${api.response.name} or an honest error code"
        api?.calleeDuties?.let { theirs += it }
        for (d in theirs) t.wrap(d, Pal.LIGHT, indent = "    ", lead = "  •")
    }

    private fun jobLines(t: Tip, job: Job) {
        job.message?.let { m ->
            t.add("${m.stream.spec.api?.request?.name ?: "Message"} for ORD-${job.request.id}" to STREAM_TINT)
            t.add("Pulled from stream ${m.stream.name}: delivery ${job.attempt + 1} of ${m.stream.spec.maxDeliver}" to Pal.LIGHT)
            when (job.state) {
                JobState.PROCESSING -> t.add("Cooking for ${ms(sim.now - job.startedAt)}" to Pal.YELLOW)
                JobState.BLOCKED -> t.add("Waiting on downstream calls for ${ms(sim.now - job.startedAt)}" to Pal.ORANGE)
                else -> Unit
            }
            if (m.current === job) {
                val due = job.createdAt + m.stream.spec.ackWaitMs - sim.now
                t.add("ACK due in ${ms(due.coerceAtLeast(0.0))}" to if (due < 300) Pal.RED else Pal.LIGHT)
            } else if (m.state == MessageState.ACKED) {
                t.add("Already acked elsewhere: this one is a duplicate" to Pal.RED)
            } else {
                t.add("The broker gave up waiting and handed it out again" to Pal.ORANGE)
            }
            if (job.abandoned) t.wrap("The customer already left. This is wasted work.", Pal.LAVENDER)
            return
        }
        val api = job.service.spec.api
        t.add("${api?.request?.name ?: "Request"} for ORD-${job.request.id}" to Pal.WHITE)
        t.add("From ${callerName(job)}  Attempt ${job.attempt + 1}" to Pal.LIGHT)
        val pod = job.pod
        when (job.state) {
            JobState.PROCESSING -> {
                t.add("Cooking for ${ms(sim.now - job.startedAt)}" to Pal.YELLOW)
                if (pod != null && pod.frozen(sim.now)) t.add("Frozen by GC for another ${ms(pod.frozenUntil - sim.now)}" to Pal.CYAN)
            }
            JobState.BLOCKED -> {
                t.add("Blocked for ${ms(sim.now - job.startedAt)}, waiting on:" to Pal.ORANGE)
                val kids = childJobs[job.id]?.filter { it.state != JobState.DONE }
                if (kids == null) t.add("  (downstream calls)" to Pal.GREY)
                else if (kids.isEmpty()) t.add("  (between calls / backing off for a retry)" to Pal.GREY)
                else kids.forEach { k ->
                    t.add("  → ${k.service.name} " to Pal.WHITE, spanStatus(k).first to spanStatus(k).second)
                }
            }
            JobState.QUEUED -> t.add("Queued for ${ms(sim.now - job.createdAt)}" to Pal.LIGHT)
            JobState.DONE -> t.add("Done: ${job.outcome?.code} ${job.outcome?.reason}" to Pal.LIGHT)
        }
        val left = job.createdAt + job.call.timeoutMs - sim.now
        if (job.async) t.add("Fire-and-forget event: nobody is waiting on it" to Pal.LIGHT)
        else if (job.abandoned) t.wrap("The caller already gave up. This is wasted work.", Pal.LAVENDER)
        else t.add("Caller gives up in ${ms(left)}" to if (left < 300) Pal.RED else Pal.LIGHT)
    }

    private fun ticketTip(svc: Service, job: Job, pos: Int, of: Int): Tip {
        job.message?.let { return messageTip(it, "Being delivered to ${svc.name}") }
        val t = Tip(Pal.WHITE)
        t.add("Queued ticket at ${svc.name}" to Pal.YELLOW)
        t.add("Position ${pos + 1} of $of, no free cook yet" to Pal.LIGHT)
        jobLines(t, job)
        contractLines(t, job)
        return t
    }

    private fun slotTip(svc: Service, pod: Pod, slot: Int): Tip {
        val t = Tip(Pal.YELLOW)
        t.add("Thread ${slot + 1} of ${svc.spec.workersPerPod}" to Pal.YELLOW, " on ${podName(svc, pod)}" to Pal.LIGHT)
        val job = pod.jobs.getOrNull(slot)
        when {
            job != null -> {
                jobLines(t, job)
                job.message?.let { streamContract(t, it) }
            }
            slot < pod.jobs.size + pod.leaked -> t.wrap(
                "Leaked: borrowed by a request that never gave it back. Only a restart (K) or a fix (0) returns it.", Pal.RED,
            )
            else -> t.add("Idle. Ready for the next ticket." to Pal.GREEN)
        }
        return t
    }

    /** Why a cook looks the way they do, when it isn't plain: cross, swamped or panicking. */
    private fun moodWhy(svc: Service, pod: Pod): Pair<String, Color>? = when (podMood(svc, pod)) {
        PodMood.ANGRY -> {
            val stuck = pod.jobs.filter { it.state == JobState.BLOCKED && sim.now - it.startedAt > 1500 }.maxByOrNull { sim.now - it.startedAt }
            val on = stuck?.let { j -> childJobs[j.id]?.lastOrNull { it.state != JobState.DONE } }
            when {
                pod.processing == 0 && stuck != null && on != null ->
                    "Cross: stuck ${secs(sim.now - stuck.startedAt)} waiting on ${station(on.service)} for ORD-${stuck.request.id}, nothing to do meanwhile" to Pal.RED
                pod.processing == 0 && stuck != null ->
                    "Cross: stuck ${secs(sim.now - stuck.startedAt)} waiting on a call for ORD-${stuck.request.id}" to Pal.RED
                else -> "Cross: " + (annoyWhy[pod] ?: "calls keep failing") to Pal.RED
            }
        }
        PodMood.PANIC -> "Panicking: every thread busy and the queue more than half full (${svc.queue.size}/${svc.spec.queueCapacity})" to Pal.RED
        PodMood.SWAMPED -> (if (svc.spec.queueCapacity == 0) "Swamped: every thread busy, and no queue: the next call is refused"
        else "Swamped: every thread busy, ${svc.queue.size} waiting in the queue") to Pal.ORANGE
        else -> null
    }

    private fun podTip(svc: Service, pod: Pod): Tip {
        val t = Tip(Pal.LIGHT)
        val now = sim.now
        t.add("Pod " to Pal.LAVENDER, podName(svc, pod) to Pal.WHITE)
        pod.crew?.let { t.add("Floor-crew server #${it.id} on loan" to Pal.PINK) }
        when (pod.state) {
            PodState.READY -> t.add("Ready, up for %.1fs".format((now - pod.stateSince) / 1000) to Pal.GREEN)
            PodState.STARTING -> t.add("Cold start %.0f%%".format((now - pod.stateSince) / svc.spec.coldStartMs * 100) to Pal.CYAN)
            PodState.DRAINING -> t.add("Draining: finishing ${pod.jobs.size} orders, then clocking out" to Pal.LIGHT)
            PodState.CRASHED -> {
                t.add("Crashed: ${pod.lastCrash ?: "Unknown"}" to Pal.RED)
                when {
                    svc.incident == Incident.POWER_OUTAGE -> t.add("Waiting for the power to come back" to Pal.ORANGE)
                    !pod.restartAt.isNaN() -> t.add(
                        "Restart in %.1fs".format((pod.restartAt - now) / 1000) to Pal.ORANGE,
                        (if (pod.restarts > 1) "  CrashLoopBackOff" else "") to Pal.RED,
                    )
                }
            }
            PodState.GONE -> t.add("Gone" to Pal.GREY)
        }
        val w = svc.spec.workersPerPod
        val free = (w - pod.jobs.size - pod.leaked).coerceAtLeast(0)
        t.add(
            "Threads: " to Pal.LIGHT, "${pod.processing} cooking " to Pal.YELLOW, "${pod.blocked} waiting " to Pal.ORANGE,
            (if (pod.leaked > 0) "${pod.leaked} leaked " else "") to Pal.RED, "$free free" to Pal.GREEN,
        )
        if (pod.frozen(now)) t.add("Stop-the-world GC: frozen ${ms(pod.frozenUntil - now)} more" to Pal.CYAN)
        moodWhy(svc, pod)?.let { (text, color) -> t.wrap(text, color) }
        if (config.bulkheadsEnabled) {
            val held = sim.topology.links.filter { it.from == svc.name && it.bulkhead > 0 }.distinctBy { it.to }
                .filter { pod.waitingOn(it.to) > 0 }
            if (held.isNotEmpty()) t.add(
                "Bulkheads: " to Pal.CYAN,
                held.joinToString("  ") { "${it.to.removeSuffix("-service")} ${pod.waitingOn(it.to)}/${it.bulkhead}" } to Pal.LIGHT,
            )
        }
        if (pod.restarts > 0) t.add("Restarts ${pod.restarts}, last: ${pod.lastCrash}" to Pal.LIGHT)
        for (job in pod.jobs.take(6)) {
            val (st, c) = spanStatus(job)
            t.add("  ORD-${job.request.id} " to Pal.WHITE, st to c, (if (job.abandoned) " wasted" else "") to Pal.LAVENDER)
        }
        if (pod.jobs.size > 6) t.add("  +${pod.jobs.size - 6} more" to Pal.GREY)
        return t
    }

    /** The bulkheads on the calls a station makes: how many threads wait on each station called, of how many allowed. */
    private fun bulkheadLines(t: Tip, svc: Service) {
        val limits = sim.topology.links.filter { it.from == svc.name && it.bulkhead > 0 }.distinctBy { it.to }
        if (limits.isEmpty()) return
        if (!config.bulkheadsEnabled) {
            t.add("Bulkheads off (Q): " to Pal.GREY, "one slow station can take every thread" to Pal.LIGHT)
            return
        }
        val ready = svc.pods.filter { it.state == PodState.READY }
        t.add("Bulkheads, threads waiting:" to Pal.CYAN)
        for (l in limits) {
            val waiting = ready.sumOf { it.waitingOn(l.to) }
            val allowed = l.bulkhead * ready.size
            t.add(
                "  ${l.to} " to Pal.WHITE,
                "$waiting/$allowed" to if (allowed > 0 && waiting >= allowed) Pal.RED else Pal.LIGHT,
                "  (${l.bulkhead} a cook)" to Pal.GREY,
            )
        }
        if (svc.bulkheadRejections > 0) t.add("Failed fast when full: ${svc.bulkheadRejections}" to Pal.ORANGE)
    }

    /** A cache's stock: what's in it, how lookups have fared, and what got thrown out. */
    private fun stockLines(t: Tip, svc: Service, c: CacheSpec) {
        val keeps = "keeps ${secs(c.ttlMs)}"
        val oldest = svc.oldestStockedAt?.let { "  oldest ${secs(sim.now - it)} ($keeps)" } ?: "  ($keeps)"
        t.add("Under the lamp ${svc.stock}/${c.capacity}" to (if (svc.stock == 0) Pal.ORANGE else Pal.WHITE), oldest to Pal.LIGHT)
        val lookups = svc.cacheHits + svc.cacheMisses
        val ratio = if (lookups == 0L) "-" else "${svc.cacheHits * 100 / lookups}%"
        t.add("Hits ${svc.cacheHits}  Misses ${svc.cacheMisses}  Hit ratio $ratio" to Pal.WHITE)
        t.add(
            "Stale ${svc.expired}  " to Pal.LIGHT,
            "Binned ${svc.binned}  " to if (svc.binned > 0) Pal.ORANGE else Pal.LIGHT,
            "Lost ${svc.lost}" to if (svc.lost > 0) Pal.RED else Pal.LIGHT,
        )
        t.wrap(
            "Only the grill fills it: every miss has it cook a batch, one for the burger that asked and the rest for under the lamp. " +
                "It opens empty (a cold cache), a restart empties it, and while it's empty every burger goes to the grill at once.",
            Pal.LAVENDER, indent = "   ",
        )
    }

    private fun stationTip(sv: StationView): Tip {
        val svc = sv.service
        val spec = svc.spec
        val t = Tip(if (svc.incident != null) Pal.RED else Pal.CYAN)
        t.add(
            svc.name to Pal.YELLOW, (spec.nickname?.let { " ($it)" } ?: "") to Pal.WHITE,
            (if (spec.external) "  (3rd party)" else "") to Pal.LAVENDER,
        )
        spec.purpose?.let { t.wrap(it, Pal.WHITE) }
        // a station only fed by streams takes no RPC calls (its RPC contract is in the schema inspector)
        val called = sim.topology.links.any { it.to == svc.name && it.kind != LinkKind.STREAM }
        if (called) spec.api?.let { t.add("RPC ${it.method} via ${it.transport}" to Pal.LAVENDER) }
        val scale = spec.autoscale?.takeIf { !spec.external }
        val helpers = svc.crewHere
        t.add(
            "Pods ${svc.readyPods} ready / ${svc.activePods}" to Pal.WHITE,
            when {
                spec.crewOnly -> "   No staff of its own: floor crew only"
                spec.serverless -> "   Serverless 0-${scale?.maxPods ?: 1}, no regular staff"
                scale != null -> "   HPA ${scale.minPods}-${scale.maxPods} @ ${(scale.targetUtilization * 100).toInt()}%"
                else -> "   Fixed size"
            } to Pal.LIGHT,
        )
        if (spec.serverless) {
            t.wrap(
                "Instances start on demand (${ms(spec.coldStartMs)} cold start) and are removed after ${ms(spec.idleTimeoutMs)} idle. " +
                    "Scaled to zero, it costs nothing, but the next visitor waits for the lights.",
                Pal.CYAN, indent = "   ",
            )
        }
        if (helpers > 0 && !spec.crewOnly) {
            t.add("Floor crew helping here: $helpers (slower than the regulars)" to Pal.PINK)
        }
        if (sv.place == Place.DINING) {
            val dirty = mess.count { it != null }
            val stalls = stallMess.count { it != null }
            val free = sim.crew.count { it.pod == null }
            t.add("Chore events: bus_table, clean_stall.  Consumer lag ${svc.queue.size}" to Pal.CYAN)
            t.add(
                "Tidy ${(tidiness() * 100).toInt()}%  Dirty tables $dirty  Dirty stalls $stalls" to Pal.WHITE,
                "  Lost $lostEvents" to if (lostEvents > 0) Pal.RED else Pal.LIGHT,
            )
            t.add("Floor crew: $helpers on chores, $free free of ${sim.crew.size}" to Pal.PINK)
            t.wrap(
                "Chores come first: every mess gets a free server, and nothing pulls them off it. Past about 13 customers " +
                    "a second the four of them can't keep up, and the messes wait.",
                Pal.LAVENDER,
            )
        }
        t.add("Threads ${spec.workersPerPod}/pod  Usable ${svc.capacity}  Queue ${svc.queue.size}/${spec.queueCapacity}" to Pal.LIGHT)
        bulkheadLines(t, svc)
        spec.cache?.let { c -> stockLines(t, svc, c) }
        for (st in sim.streamsOf(svc)) {
            t.add(
                "Pulls ${st.name}" to STREAM_TINT,
                "  Lag ${st.lag}/${st.spec.maxBacklog}  In flight ${st.inFlight.size}/${st.spec.maxInFlight}" to Pal.WHITE,
            )
            t.add(
                "  Acked ${st.acked}  Redelivered ${st.redelivered} (no ACK ${st.ackTimeouts})" to Pal.LIGHT,
                "  Dupes ${st.duplicates}" to if (st.duplicates > st.deduped) Pal.RED else Pal.LIGHT,
                "  DLQ ${st.deadLettered}" to if (st.deadLettered > 0) Pal.RED else Pal.LIGHT,
            )
            if (st.inFlight.size >= st.spec.maxInFlight && st.lag > 0) {
                t.wrap("At the in-flight limit (${st.spec.maxInFlight} partitions): more cooks won't help, they'd just wait.", Pal.ORANGE, indent = "   ")
            }
        }
        t.add("Latency median ${spec.latency.medianMs.toInt()} P99 ${spec.latency.p99Ms.toInt()}ms  Base err %.1f%%".format(spec.errorRate * 100) to Pal.LIGHT)
        val st = svc.stats.snapshot(sim.now)
        t.add("Last 10s: %.1f RPS  Err %.1f%%  P50 %d  P99 %dms".format(st.perSecond, st.errorRate * 100, st.p50.toInt(), st.p99.toInt()) to Pal.WHITE)
        val b = svc.breaker
        t.add(
            "Circuit breaker " to Pal.LIGHT,
            (if (config.circuitBreakersEnabled) b.state.name.replace('_', '-') else "Disabled") to when (b.state) {
                BreakerState.CLOSED -> Pal.GREEN
                BreakerState.HALF_OPEN -> Pal.YELLOW
                BreakerState.OPEN -> Pal.RED
            },
            "  Recent failures %.0f%%".format(b.failureRate * 100) to Pal.LIGHT,
        )
        t.add(
            "Served ${svc.callsServed}  Failed ${svc.callsFailed}  Wasted ${svc.wastedCalls}" to Pal.LIGHT,
            (if (svc.lostCalls > 0) "  Lost ${svc.lostCalls}" else "") to Pal.RED,
        )
        if (config.deadlinePropagation || svc.shedCalls > 0) {
            t.add(
                "Refused as too late ${svc.shedCalls}" to if (svc.shedCalls > 0) Pal.ORANGE else Pal.LIGHT,
                "  (about ${svc.shedInVain} would have made it)" to if (svc.shedInVain > 0) Pal.RED else Pal.LIGHT,
                "  Expects ${svc.workEstimateMs.toInt()}ms a call" to Pal.LIGHT,
            )
        }
        costLines(t, svc)
        svc.incident?.let {
            t.add("!! ${it.label}" to Pal.RED)
            t.wrap(it.technical, Pal.LAVENDER, indent = "   ")
            t.wrap(it.joke, Pal.ORANGE, indent = "   ")
        }
        collaboratorLines(t, svc)
        return t
    }

    /** The station's running cost, short enough for its panel. */
    private fun costText(svc: Service) = "${money(svc.costPerHour, cents = false)}/h"

    /** What the station costs: how it is billed, the rate now, and the total so far. */
    private fun costLines(t: Tip, svc: Service) {
        val p = sim.topology.pricing
        val spec = svc.spec
        when {
            spec.crewOnly -> t.add("Cost: nothing of its own. The floor crew is paid ${money(p.crewPerHour)}/hr each, busy or not." to MONEY)
            spec.external -> t.add(
                "Cost ${money(p.perExternalCall)} a call, retries included: " to MONEY,
                "${svc.billedCalls} calls, ${money(svc.cost)}" to Pal.WHITE,
            )
            spec.serverless -> t.add(
                "Cost ${money(p.serverlessPerHour)}/hr per instance, only while it boots or works: " to MONEY,
                "now ${money(svc.costPerHour)}/hr, ${money(svc.cost)} so far" to Pal.WHITE,
            )
            else -> {
                val per = p.podPerHour * spec.costFactor
                val pods = svc.pods.count { it.crew == null && it.state != PodState.GONE }
                t.add(
                    "Cost $pods pod${if (pods == 1) "" else "s"} × ${money(per)}/hr" to MONEY,
                    (if (spec.costFactor != 1.0) " (a ${"%.1f".format(spec.costFactor).removeSuffix(".0")}× instance)" else "") to Pal.LIGHT,
                    " = ${money(svc.costPerHour)}/hr, ${money(svc.cost)} so far" to Pal.WHITE,
                )
                t.add("Billed while they exist: starting, idle or crashed. Floor-crew helpers are on the crew's wage." to Pal.GREY)
            }
        }
    }

    /** Its nearest neighbours in the call graph, and what passes between them. */
    private fun collaboratorLines(t: Tip, svc: Service) {
        val links = sim.topology.links
        val incoming = links.filter { it.to == svc.name }
        val outgoing = links.filter { it.from == svc.name }
        if (incoming.isEmpty() && outgoing.isEmpty()) return
        t.add("Works with" to Pal.YELLOW)
        fun who(name: String) = if (name == CUSTOMER) "Customers" else name + nick(sim.service(name))
        /** How a pair of services works together, over every endpoint that links them. */
        fun rpc(ls: List<Link>): String {
            val api = sim.service(ls.first().to).spec.api
            val method = api?.method ?: "Call"
            val kinds = ls.map { it.kind }.toSet()
            return when {
                LinkKind.EVENT in kinds -> "${api?.request?.name ?: "Event"} events"
                LinkKind.CACHE in kinds -> "Cache lookup first"
                LinkKind.ON_MISS in kinds -> "$method on a cache miss"
                kinds == setOf(LinkKind.OPTIONAL) -> "$method (optional)"
                LinkKind.OPTIONAL in kinds -> "$method (optional in some orders)"
                else -> method
            }
        }
        fun what(all: List<Link>): String {
            val streams = all.filter { it.kind == LinkKind.STREAM }.mapNotNull { it.stream }.distinct()
            val viaStream = if (streams.isEmpty()) null else streams.joinToString(", ") { "Stream ${it}" }
            val ls = all.filter { it.kind != LinkKind.STREAM }
            if (ls.isEmpty()) return viaStream!!
            return listOfNotNull(rpc(ls), viaStream).joinToString(" + ")
        }
        for ((from, ls) in incoming.groupBy { it.from }) {
            t.add("  ← " to Pal.CYAN, who(from) to Pal.WHITE, ": ${what(ls)}" to Pal.LIGHT)
        }
        for ((to, ls) in outgoing.groupBy { it.to }) {
            t.add("  → " to Pal.CYAN, who(to) to Pal.WHITE, ": ${what(ls)}" to Pal.LIGHT)
        }
        if (svc.spec.crewOnly) t.add("  Staffed by: " to Pal.CYAN, "The floor crew" to Pal.PINK)
    }

    /** A floor-crew server: who they are, which hat they are wearing right now and why. */
    private fun crewTip(m: CrewMember): Tip {
        val t = Tip(Pal.PINK)
        val pod = m.pod?.takeIf { it.state != PodState.GONE }
        t.add("Server #${m.id}" to Pal.PINK, "  Floor crew" to Pal.WHITE)
        val since = "%.1fs".format((sim.now - m.since) / 1000)
        when {
            pod == null -> t.add("Free, waiting by the cashiers for $since" to Pal.GREEN)
            pod.state == PodState.STARTING -> t.add(
                "Changing roles: " + (if (pod.service.spec.crewOnly) "Grabbing a rag for " else "Putting on the gear for ") to Pal.CYAN,
                pod.service.name to Pal.WHITE,
            )
            pod.service.spec.crewOnly -> {
                val chore = choreOf(pod)
                t.add(
                    when {
                        chore == null && pod.jobs.isEmpty() -> "On chore duty, checking the board"
                        chore == null -> "Doing a chore"
                        chore.stall -> "Cleaning stall ${chore.seat + 1}"
                        else -> "Bussing table ${chore.seat + 1}"
                    } + " ($since on chores)" to Pal.YELLOW,
                )
            }
            pod.state == PodState.DRAINING -> t.add("Finishing up at ${pod.service.name}, then back to the floor" to Pal.LIGHT)
            pod.state == PodState.CRASHED -> t.add("Knocked out at ${pod.service.name}" to Pal.RED)
            else -> t.add("Helping at " to Pal.YELLOW, pod.service.name + nick(pod.service) to Pal.WHITE, " for $since" to Pal.YELLOW)
        }
        if (pod != null && pod.state != PodState.STARTING && !pod.service.spec.crewOnly) {
            val slow = sim.topology.crew?.helperSlowdown ?: 1.0
            t.add("Not a specialist here: works %.1f× slower".format(slow) to Pal.LIGHT)
            t.add("Threads: ${pod.processing} cooking ${pod.blocked} waiting" to Pal.LIGHT)
        }
        t.wrap(
            "The floor crew belongs to no station. Chores come first: every dirty table and stall gets a server. Only " +
                "with the dining room clean and a long line at the counter do they open a till, and the next mess calls " +
                "them back. The kitchen scales on its own (or with ↑/↓): they never help there.",
            Pal.LAVENDER,
        )
        if (!config.crewHelps) t.add("W: tills are off (chores only)" to Pal.ORANGE)
        return t
    }

    private val messNames = listOf("Crumbs", "Spilled soda", "Ketchup crime scene")

    private fun messTip(m: Mess): Tip {
        val t = Tip(if (m.lostAt >= 0f) Pal.RED else Pal.ORANGE)
        if (m.stall) {
            t.add("Dirty stall ${m.seat + 1}: " to Pal.YELLOW, "Do not ask" to Pal.WHITE)
            t.add("Used ${"%.1f".format(animClock - m.since)}s ago" to Pal.LIGHT)
        } else {
            t.add("Dirty table ${m.seat + 1}: " to Pal.YELLOW, messNames[m.kind] to Pal.WHITE)
            t.add("Left ${"%.1f".format(animClock - m.since)}s ago, nobody can sit here" to Pal.LIGHT)
        }
        val job = m.job
        when {
            job == null -> Unit
            m.lostAt >= 0f -> {
                t.add("Chore event lost: ${job.outcome?.code} ${job.outcome?.reason}" to Pal.RED)
                t.wrap(
                    "Fire-and-forget means nobody retries. Nobody is coming; somebody will sigh and clean it eventually. " +
                        "(real fix: an outbox, a durable topic, or a dead-letter queue.)",
                    Pal.LAVENDER,
                )
            }
            job.state == JobState.QUEUED -> {
                val pos = dining?.service?.queue?.indexOf(job) ?: -1
                t.add("On the chore board, waiting for a free server" to Pal.ORANGE, (if (pos >= 0) "  (lag ${pos + 1})" else "") to Pal.LIGHT)
                if (sim.crew.none { it.pod == null }) t.add("The whole floor crew is busy elsewhere" to Pal.PINK)
            }
            job.state == JobState.PROCESSING -> t.add(
                "Server #${job.pod?.crew?.id ?: "?"} is on it (${ms(sim.now - job.startedAt)})" to Pal.YELLOW,
            )
            else -> Unit
        }
        if (job != null) t.add("ORD-${job.request.id}  Event ${"%04x".format(job.id and 0xffff)}" to Pal.GREY)
        return t
    }

    private fun stallTip(svc: Service, stall: Int): Tip {
        val pod = stallOf.entries.firstOrNull { it.value == stall && it.key.state != PodState.GONE }?.key
        if (pod != null) {
            val t = podTip(svc, pod)
            val job = pod.jobs.firstOrNull { it.state == JobState.PROCESSING }
            if (job != null) t.add("Occupied by customer #${job.request.id} for ${ms(sim.now - job.startedAt)}" to Pal.ORANGE)
            else if (pod.state == PodState.READY) t.add("Vacant. Goes dark after ${ms(svc.spec.idleTimeoutMs - (sim.now - pod.idleSince))} idle" to Pal.GREEN)
            if (pod.state == PodState.CRASHED) t.add("Out of order" to Pal.RED)
            return t
        }
        val t = Tip(Pal.GREY)
        t.add("Stall ${stall + 1}: no instance" to Pal.YELLOW)
        t.wrap(
            "Scaled to zero: lights off, meter off. The next visitor triggers a ${ms(svc.spec.coldStartMs)} cold start.",
            Pal.LIGHT,
        )
        return t
    }

    private fun shelfTip(item: ShelfItem): Tip {
        val t = Tip(Pal.YELLOW)
        val req = (customers.firstOrNull { it.req.id == item.reqId })?.req
        t.add("Order up: ORD-${item.reqId}" to Pal.YELLOW, (req?.let { "  ${it.endpoint.name}" } ?: "") to Pal.WHITE)
        t.add("On the shelf for ${"%.1f".format(animClock - item.at)}s, receipt ${if (item.receipt) "Stapled" else "In the air"}" to Pal.LIGHT)
        t.add("Thrown here by fulfillment-service after PackOrder succeeded" to Pal.LAVENDER)
        if (req != null && req.outcome == null) t.wrap("The customer is still waiting for the rest of the call chain (persisting the order).", Pal.ORANGE)
        return t
    }

    private fun spanStatus(j: Job): Pair<String, Color> = when (j.state) {
        JobState.QUEUED -> "Queued ${ms(sim.now - j.createdAt)}" to Pal.LIGHT
        JobState.PROCESSING -> "Cooking ${ms(sim.now - j.startedAt)}" to Pal.YELLOW
        JobState.BLOCKED -> "Waiting ${ms(sim.now - j.createdAt)}" to Pal.ORANGE
        JobState.DONE -> {
            val o = j.outcome!!
            "${o.code} ${if (o.ok) "OK" else o.reason} ${ms(j.finishedAt - j.createdAt)}" to if (o.ok) Pal.GREEN else Pal.RED
        }
    }

    /** A station by name and what it is in the joint: "grill-service (Grill)". */
    private fun station(svc: Service) = svc.name + nick(svc)

    /** What a stream message is for: "the fries", or packing the order. */
    private fun dishOf(m: StreamMessage) = m.leg?.let { "the " + dishName(it) } ?: "packing the order"

    /** Where a dish on a stream is: waiting its turn, being made, or waiting to be delivered again. */
    private fun messageWhere(m: StreamMessage): String = when (m.state) {
        MessageState.PENDING -> if (m.deliveries > 0) "waiting to be redelivered on ${m.stream.name} (tried ${m.deliveries}×)"
        else "waiting its turn on ${m.stream.name} (${m.stream.lag} tickets waiting)"
        MessageState.IN_FLIGHT -> "being made at ${station(m.stream.consumer)}" + (if (m.deliveries > 1) ", try ${m.deliveries}" else "")
        MessageState.ACKED -> "done"
        MessageState.DEAD -> "dead-lettered on ${m.stream.name}" + (m.deadReason?.let { " ($it)" } ?: "")
    }

    /**
     * What a waiting customer is waiting on: the dish still on a stream, or the deepest span of their call that isn't
     * done yet (a queue, a cook at work, a cook backing off before a retry).
     */
    private fun holdUp(r: Request): String? {
        r.trail?.takeIf { r.accepted }?.let { trail ->
            val open = trail.messages.filter { it.state != MessageState.ACKED }
            if (open.isEmpty()) return "nothing left to make: the order is being handed out"
            return open.joinToString("; ") { "${dishOf(it)}, ${messageWhere(it)}" }
        }
        var job = r.rootJob ?: return null
        while (job.state == JobState.BLOCKED) {
            job = childJobs[job.id]?.lastOrNull { it.state != JobState.DONE } ?: return "${station(job.service)} is between calls, backing off before a retry"
        }
        val svc = job.service
        return when (job.state) {
            JobState.QUEUED -> {
                val pos = svc.queue.indexOf(job)
                val place = if (pos >= 0) " (${pos + 1} of ${svc.queue.size})" else ""
                if (svc === sim.ingress) "the line at the counter$place: every cashier is busy"
                else "the queue at ${station(svc)}$place: every worker there is busy"
            }
            JobState.PROCESSING -> {
                val frozen = job.pod?.takeIf { it.frozen(sim.now) }?.let { ", frozen by a GC pause" } ?: ""
                "${station(svc)} is making it, ${secs(sim.now - job.startedAt)} so far$frozen"
            }
            else -> null
        }
    }

    /**
     * Why [r] failed, in plain words. A dish that never came, a full stream, or else the failed spans followed down to
     * where it went wrong: the station that refused, crashed, failed fast behind an open breaker, or was too slow.
     */
    private fun whyFailed(r: Request): String {
        val o = r.outcome ?: return "it isn't over yet"
        val trail = r.trail
        when {
            o.code == 429 -> return "the rate limiter turned them away at the door: more customers a second than it lets in."
            trail?.refusedBy != null -> return "${trail.refusedBy!!.name} was full (${trail.refusedBy!!.spec.maxBacklog} tickets waiting), " +
                "so ${station(trail.owner)} couldn't put the order through to the kitchen."
            o.reason == "Gave up waiting" && trail != null -> {
                val open = trail.messages.filter { it.state != MessageState.ACKED }
                val what = if (open.isEmpty()) "it was being packed" else open.joinToString("; ") { "${dishOf(it)} was ${messageWhere(it)}" }
                return "they waited ${secs(r.latencyMs)} after paying and gave up: $what. Refunded."
            }
            o.reason == "Dead-lettered" && trail != null -> {
                val dead = trail.messages.firstOrNull { it.state == MessageState.DEAD }
                return if (dead == null) "a dish was dead-lettered: every delivery failed." else
                    "${dishOf(dead)} failed every delivery on ${dead.stream.name} (${dead.deliveries} tries) and went to the dead-letter queue."
            }
        }
        var job = r.rootJob ?: return "${o.code} ${o.reason}."
        if (job.abandoned && job.outcome?.ok != false) return tooSlow("they", job)
        // Down the failed spans: the latest failed or timed-out call that wasn't retried successfully.
        while (true) {
            val kids = childJobs[job.id] ?: break
            val bad = kids.lastOrNull { k ->
                val failed = k.abandoned || k.outcome?.ok == false
                failed && kids.none { it.call === k.call && it.attempt > k.attempt }
            } ?: break
            if (bad.abandoned && bad.outcome?.ok != false) return tooSlow(station(job.service), bad)
            job = bad
        }
        val svc = job.service
        val reason = job.outcome?.reason ?: o.reason
        val counter = svc === sim.ingress
        return when (reason) {
            "Queue full" ->
                if (counter) "the line was full: every cashier busy and ${svc.spec.queueCapacity} already waiting."
                else "the queue at ${station(svc)} was full (${svc.spec.queueCapacity} waiting): every worker there was busy."
            "Conn refused" -> "nobody was working at ${station(svc)}: no cook ready" +
                (if (svc.incident == Incident.POWER_OUTAGE) ", the power was out." else ", so the call was refused.")
            "Bulkhead full" -> refusedCalls[job.id]?.let { to ->
                val limit = sim.topology.links.firstOrNull { it.from == svc.name && it.to == to.name }?.bulkhead ?: 0
                "${station(svc)} wouldn't tie up another thread waiting on ${station(to)}: its bulkhead allows $limit a cook, " +
                    "and they were all waiting already. It failed fast, keeping its other threads for orders that don't need ${station(to)}."
            } ?: "${station(svc)} failed fast: its bulkhead for the station it needed was full."
            "Circuit open" -> refusedCalls[job.id]?.let {
                "${station(svc)} didn't even try ${station(it)}: its circuit breaker was open after too many failures there, so it failed fast."
            } ?: "${station(svc)} failed fast: a circuit breaker was open."
            "Pod crashed" -> "the cook at ${station(svc)} crashed with the order in hand."
            "Timeout" -> "${station(svc)} gave up on a call that took too long."
            "Deadline exceeded", Outcome.TOO_LATE -> "the time left ran out at ${station(svc)}: no point making what nobody will wait for."
            "TLS handshake failed" -> "${station(svc)}'s certificate had expired: nobody could connect to it."
            "NXDOMAIN" -> "nobody could find ${station(svc)}: DNS didn't know its address."
            "No space left on device" -> "${station(svc)}'s disk was full: it couldn't write the order down."
            "Internal error" -> "${station(svc)} burnt it: an internal error" + (if (svc.incident == Incident.BAD_DEPLOY) " (a bad deploy)." else ".")
            else -> "${station(svc)} answered ${job.outcome?.code ?: o.code} $reason."
        }
    }

    /**
     * [caller] gave up on [slow]: what [slow] was still doing, followed down the calls it was waiting on to the one
     * holding everything up (or how late it finished, if it has since).
     */
    private fun tooSlow(caller: String, slow: Job): String {
        val gaveUp = "$caller gave up on ${station(slow.service)} after ${secs(slow.call.timeoutMs)}"
        if (slow.state == JobState.DONE) {
            return "$gaveUp: it finished ${secs(slow.finishedAt - slow.createdAt - slow.call.timeoutMs)} too late, for nobody."
        }
        var leaf = slow
        while (leaf.state == JobState.BLOCKED) leaf = childJobs[leaf.id]?.lastOrNull { it.state != JobState.DONE } ?: break
        val doing = when (leaf.state) {
            JobState.QUEUED -> "still in the queue, every worker busy"
            JobState.PROCESSING -> "still making it"
            JobState.BLOCKED -> "between calls, backing off before a retry"
            JobState.DONE -> "done"
        }
        return if (leaf === slow) "$gaveUp: it was $doing." else "$gaveUp: it was waiting on ${station(leaf.service)}, $doing there."
    }

    private fun customerTip(c: Customer): Tip {
        val r = c.req
        val o = r.outcome
        val t = Tip(if (o?.ok == false) Pal.RED else Pal.YELLOW)
        t.add("Customer #${r.id}  " to Pal.YELLOW, r.endpoint.name to Pal.WHITE)
        when {
            o == null && r.walkingIn -> t.add("Walking in: at the counter in ${ms((r.arrivedAt - sim.now).coerceAtLeast(0.0))}" to Pal.LIGHT)
            o == null && c.wc && c.stage == Stage.RESTROOM -> t.add("Waiting for a stall for ${ms(sim.now - r.arrivedAt)}" to Pal.ORANGE)
            o == null && r.accepted -> {
                t.add("202 accepted: order no.${orderNo(r)} in the kitchen" to Pal.CYAN)
                val left = r.arrivedAt + r.endpoint.patienceMs - sim.now
                t.add("Waiting ${ms(sim.now - r.acceptedAt)} since the 202, gives up in ${ms(left.coerceAtLeast(0.0))}" to if (left < 2_000) Pal.RED else Pal.ORANGE)
            }
            o == null -> t.add(
                when (r.phase) {
                    lilburg.sim.RequestPhase.IN_LINE -> "In line"
                    lilburg.sim.RequestPhase.ORDERING -> "Ordering at the counter"
                    else -> if (c.wc) "Getting the restroom key" else "Waiting for food"
                } + " for ${ms(sim.now - r.arrivedAt)}" to Pal.ORANGE,
            )
            o.ok && c.stage == Stage.EAT -> t.add("Eating in. Afterwards: a bus_table chore" to Pal.GREEN)
            o.ok && c.wc -> t.add("Used the restroom, done in ${ms(r.latencyMs)}" to Pal.GREEN)
            o.code == 206 -> t.add(
                "Got only the ${shipped(r).joinToString(" and ")} after ${ms(r.latencyMs)}: no ${missingDishes(r).joinToString(" or ")}, refunded" to Pal.ORANGE,
            )
            o.ok -> t.add((if (o.code == 203) "Served without soda (degraded)" else "Served, happy") + " in ${ms(r.latencyMs)}" to Pal.GREEN)
            else -> {
                t.add("Left angry: ${o.code} ${o.reason} after ${ms(r.latencyMs)}" to Pal.RED)
                t.wrap("Why: " + whyFailed(r), Pal.ORANGE)
            }
        }
        if (o == null && !r.walkingIn) {
            val mood = customerMood(c)
            if (mood == CustomerMood.IMPATIENT || mood == CustomerMood.FUMING) {
                val limit = if (r.accepted) r.endpoint.patienceMs else r.endpoint.root.timeoutMs
                val how = if (mood == CustomerMood.FUMING) "Fuming" else "Impatient"
                t.add("$how: ${secs(sim.now - r.arrivedAt)} gone of the ${secs(limit)} they'll wait" to if (mood == CustomerMood.FUMING) Pal.RED else Pal.ORANGE)
                holdUp(r)?.let { t.wrap("Holding them up: $it", Pal.ORANGE) }
            }
        }
        t.add("Trace %08x  Retries ${r.retries}  Cache hits ${r.cacheHits}".format(Schemas.traceId(r)) to Pal.GREY)
        r.trail?.let { trail ->
            t.add("On the streams:" to STREAM_TINT)
            for (m in trail.messages) {
                val (st, col) = when (m.state) {
                    MessageState.PENDING -> (if (m.deliveries > 0) "Waiting for redelivery" else "Waiting on the stream") to Pal.LIGHT
                    MessageState.IN_FLIGHT -> "Being made, try ${m.deliveries}" to Pal.YELLOW
                    MessageState.ACKED -> "Acked" + (if (m.deliveries > 1) " (try ${m.deliveries})" else "") to Pal.GREEN
                    MessageState.DEAD -> "Dead-lettered" to Pal.RED
                }
                t.add("  ${m.stream.name} " to Pal.WHITE, st to col)
            }
            if (!trail.joined && trail.legsLeft > 0 && r.outcome == null) t.add("  Packing waits for ${trail.legsLeft} more dish${if (trail.legsLeft > 1) "es" else ""}" to Pal.LIGHT)
        }
        val jobs = requestJobs[r.id]
        if (jobs == null) {
            t.add("(arrived before inspection started tracking)" to Pal.GREY)
            return t
        }
        t.add("Spans:" to Pal.LAVENDER)
        fun span(job: Job, depth: Int) {
            if (t.lines.size > 26) return
            val (st, c2) = spanStatus(job)
            t.add(
                "  " + "  ".repeat(depth) + job.service.name.removeSuffix("-service") + " " to Pal.WHITE,
                st to c2,
                (if (job.message != null) " (stream)" else "") to STREAM_TINT,
                (if (job.attempt > 0) (if (job.message != null) " redelivery ${job.attempt}" else " retry ${job.attempt}") else "") to Pal.ORANGE,
                (if (job.abandoned) " abandoned" else "") to Pal.LAVENDER,
            )
            childJobs[job.id]?.forEach { span(it, depth + 1) }
        }
        jobs.filter { it.parent == null }.forEach { span(it, 0) }
        if (t.lines.size > 26) t.add("  ..." to Pal.GREY)
        return t
    }

    /** A piece of tooltip text placed on a wrapped line. */
    private class Placed(val text: String, val color: Color, val x: Float, val font: Font)

    /** Lays out [tip]'s lines, word-wrapping each at [maxW] virtual pixels. The first line is the bold header. */
    private fun layoutTip(g: Gfx, tip: Tip, maxW: Float): List<List<Placed>> {
        val out = ArrayList<List<Placed>>()
        for ((n, line) in tip.lines.withIndex()) {
            val font = if (n == 0 && line.font == Font.SMALL) Font.BOLD else line.font
            val hang = g.measure(line.hang, font)
            var cur = ArrayList<Placed>()
            var x = 0f
            for ((text, c) in line.runs) {
                for (m in WORD_PIECE.findAll(text)) {
                    var piece = m.value
                    var w = g.measure(piece, font)
                    if (x + w > maxW && x > hang + 1f && piece.isNotBlank()) {
                        out += cur
                        cur = ArrayList()
                        x = hang
                        piece = piece.trimStart()
                        w = g.measure(piece, font)
                    }
                    cur += Placed(piece, c, x, font)
                    x += w
                }
            }
            out += cur
        }
        return out
    }

    private fun drawTip(g: Gfx, tip: Tip, mx: Float, my: Float) {
        val lines = layoutTip(g, tip, TIP_MAX_W)
        val pad = TIP_PAD
        val textW = lines.maxOfOrNull { l -> l.lastOrNull()?.let { it.x + g.measure(it.text, it.font) } ?: 0f } ?: 0f
        val w = ceil(textW + pad * 2)
        val room = Layout.MAIN_TOP - Layout.MAIN_Y - 4f
        val fit = minOf(lines.size, ((room - pad * 2 - TIP_CAP - TIP_DESC - TIP_HEAD_GAP) / TIP_LH).toInt() + 1)
        // the header gets a little extra room below it
        val h = ceil(pad * 2 + TIP_CAP + TIP_DESC + (fit - 1) * TIP_LH + if (fit > 1) TIP_HEAD_GAP else 0f)
        var tx = mx + 12
        var ty = my - h - 8
        if (tx + w > VW - 2) tx = mx - w - 12
        if (tx < 2) tx = 2f
        if (ty < Layout.MAIN_Y + 2) ty = my + 12
        if (ty + h > Layout.MAIN_TOP - 2) ty = Layout.MAIN_TOP - 2 - h
        if (ty < Layout.MAIN_Y + 2) ty = Layout.MAIN_Y + 2f
        g.rect(tx, ty, w, h, Pal.BLACK, 0.95f)
        g.frame(tx.toInt(), ty.toInt(), w.toInt(), h.toInt(), tip.border)
        var y = ty + h - pad - TIP_CAP
        for ((i, line) in lines.withIndex()) {
            if (i >= fit) break
            val cut = i == fit - 1 && fit < lines.size
            if (cut) g.text("…", tx + pad, y, Pal.GREY, Font.SMALL) else for (p in line) g.text(p.text, tx + pad + p.x, y, p.color, p.font)
            y -= TIP_LH + if (i == 0) TIP_HEAD_GAP else 0f
        }
    }

    private fun drawInspection(g: Gfx) {
        val hover = findHover(mouseX, mouseY) ?: return
        g.frame(hover.x.toInt() - 1, hover.y.toInt() - 1, hover.w.toInt() + 2, hover.h.toInt() + 2, Pal.YELLOW)
        drawTip(g, hover.tip(), mouseX, mouseY)
    }
}
