package lilburg.sim

/** The message contracts of Lil'Burg's services (what the flying tickets and food actually carry). */
object Contracts {
    val gateway = Api(
        "HTTP/JSON", "https://api.lilburg.example/v1", "POST /orders",
        message("PlaceOrderRequest") {
            string("customer_id")
            message("items", Schemas.LINE_ITEM, repeated = true)
            string("payment_token")
            string("loyalty_card", optional = true)
        },
        message("OrderReceipt") {
            string("order_id")
            message("total", Schemas.MONEY)
            timestamp("ready_at")
            bool("degraded")
        },
        callerDuties = listOf(
            "Sends a real payment token", "Waits up to 8 s for an answer, then walks out",
            "202 = take a number and wait at pickup (up to 15 s in all)", "Same order twice? Same customer_id + items",
        ),
        calleeDuties = listOf(
            "Answers every order: a receipt, 202 + order number, or a clear error", "Degraded=true if something was left out",
            "5xx means not charged: safe to order again", "A 202 order that never comes is refunded",
        ),
    )
    val auth = Api(
        "gRPC", "lilburg.identity.v1.Auth", "Authenticate",
        message("AuthRequest") {
            string("bearer_token")
            string("client_id")
        },
        message("Principal") {
            string("customer_id")
            string("scopes", repeated = true)
            timestamp("expires_at")
        },
        callerDuties = listOf("Sends the token, never logs it", "May reuse the answer until expires_at"),
        calleeDuties = listOf("Read-only: safe to retry", "401 = bad card, don't retry. 503 = try again"),
    )
    val order = Api(
        "gRPC", "lilburg.orders.v1.Orders", "CreateOrder",
        message("CreateOrderCommand") {
            string("customer_id")
            message("items", Schemas.LINE_ITEM, repeated = true)
            string("payment_token")
        },
        message("OrderCreated") {
            string("order_id")
            enum("status", "ACCEPTED", "COOKING", "READY")
            message("total", Schemas.MONEY)
        },
        callerDuties = listOf("One command per customer order", "Already authenticated the customer"),
        calleeDuties = listOf(
            "Charges each order exactly once, owns the order record",
            "Drinks: cooked while you wait (ready)", "Burgers: published to the kitchen streams, answers at once (accepted)",
        ),
    )
    val payment = Api(
        "gRPC", "lilburg.payments.v1.Payments", "Charge",
        message("ChargeRequest") {
            string("order_id")
            message("amount", Schemas.MONEY)
            string("payment_token")
        },
        message("ChargeResult") {
            string("charge_id")
            bool("approved")
            string("auth_code")
        },
        callerDuties = listOf("order_id is the idempotency key: same on every retry", "Only charges for a complete order"),
        calleeDuties = listOf("Same order_id = same charge (no double billing)", "Approved=false is an answer, not an error"),
    )
    val cache = Api(
        "RESP (Redis)", "patty-cache:6379", "Get",
        message("CacheGet") {
            string("key")
        },
        message("CacheEntry") {
            string("key")
            bytes("value", optional = true)
            int64("ttl_ms")
            bool("hit")
        },
        callerDuties = listOf("A miss and an error mean the same: go to the grill", "Never trusts it as the source of truth"),
        calleeDuties = listOf("Fast or nothing: answers in milliseconds", "May forget anything, any time", "Never serves a patty past its TTL"),
    )
    val grill = Api(
        "gRPC", "lilburg.kitchen.v1.Grill", "CookPatty",
        message("CookPattyRequest") {
            string("order_id")
            int32("patties")
            enum("doneness", "MEDIUM", "WELL_DONE", "CHARCOAL")
            bool("cheese")
        },
        message("PattyCooked") {
            string("patty_ids", repeated = true)
            float("core_temp_c")
            timestamp("cooked_at")
        },
        callerDuties = listOf("Says how many patties and how done", "Only calls on a heat lamp miss"),
        calleeDuties = listOf("Core temp 71 C or no patty at all", "Not idempotent: a retry may cook an extra patty"),
    )
    val fryer = Api(
        "gRPC", "lilburg.kitchen.v1.Fryer", "Fry",
        message("FryRequest") {
            string("order_id")
            enum("size", "SMALL", "MEDIUM", "LARGE")
            bool("salt")
        },
        message("FriesReady") {
            string("basket_id")
            float("crispiness")
        },
        callerDuties = listOf("Says the size up front"),
        calleeDuties = listOf("Crispy or not sent", "Salt only if asked"),
    )
    val drinks = Api(
        "gRPC", "lilburg.kitchen.v1.Fountain", "Pour",
        message("PourRequest") {
            string("order_id")
            enum("flavor", "COLA", "ORANGE", "ROOT_BEER")
            enum("size", "SMALL", "MEDIUM", "LARGE")
            bool("ice")
        },
        message("DrinkPoured") {
            string("cup_id")
            int32("ml")
        },
        callerDuties = listOf("Says flavor and size"),
        calleeDuties = listOf("Full cup, lid on, ice only if asked", "Pouring twice is harmless (just wasteful)"),
    )
    val db = Api(
        "Postgres wire", "inventory-db:5432/stock", "Execute",
        message("SqlQuery") {
            string("statement")
            string("params", repeated = true)
            enum("isolation", "READ_COMMITTED", "SERIALIZABLE")
        },
        message("ResultSet") {
            int64("rows_affected")
            message("rows", Schemas.ROW, repeated = true)
        },
        callerDuties = listOf("Uses parameters, never string-glued SQL", "Keeps transactions short"),
        calleeDuties = listOf("Committed means durable", "SERIALIZABLE: no half-written orders visible"),
    )
    val bank = Api(
        "HTTPS/JSON", "https://api.megabank.example/v2", "POST /authorizations",
        message("AuthorizationRequest") {
            string("merchant_id")
            message("amount", Schemas.MONEY)
            string("card_token")
        },
        message("Authorization") {
            string("id")
            enum("status", "APPROVED", "DECLINED", "REFER")
            string("network_ref")
        },
        callerDuties = listOf("Signs the request, respects the rate limit", "Same card_token + order on a retry"),
        calleeDuties = listOf("Third party: 99.9% SLA (allegedly)", "Refer = phone the bank, don't retry"),
    )
    val assembly = Api(
        "gRPC", "lilburg.kitchen.v1.Assembly", "AssembleBurger",
        message("AssembleBurgerRequest") {
            string("order_id")
            enum("bun", "SESAME", "BRIOCHE", "LETTUCE_WRAP")
            string("toppings", repeated = true)
            enum("sauce", "HOUSE", "MUSTARD", "NONE")
        },
        message("BurgerAssembled") {
            string("burger_id")
            string("patty_ids", repeated = true)
            int32("layers")
            bool("wrapped")
        },
        callerDuties = listOf("Sends toppings in stacking order"),
        calleeDuties = listOf("One wrapped burger per request", "Gets its own patty (heat lamp, else grill)"),
    )
    val hotDrinks = Api(
        "gRPC", "lilburg.kitchen.v1.Espresso", "Brew",
        message("BrewRequest") {
            string("order_id")
            enum("drink", "COFFEE", "LATTE", "TEA", "HOT_CHOCOLATE")
            enum("size", "SMALL", "MEDIUM", "LARGE")
            enum("milk", "NONE", "WHOLE", "OAT")
            int32("extra_shots")
        },
        message("DrinkBrewed") {
            string("cup_id")
            float("temp_c")
            bool("lid_on")
        },
        callerDuties = listOf("Says milk and shots up front"),
        calleeDuties = listOf("Served at 60-70 C, lid on", "Slow by design: two group heads"),
    )
    val fulfillment = Api(
        "gRPC", "lilburg.fulfillment.v1.Bagging", "PackOrder",
        message("PackOrderRequest") {
            string("order_id")
            message("items", Schemas.LINE_ITEM, repeated = true)
            bool("dine_in")
            int32("napkins")
        },
        message("OrderPacked") {
            string("bag_id")
            int32("item_count")
            bool("receipt_stapled")
            enum("pickup_shelf", "A", "B", "C")
        },
        callerDuties = listOf("Calls only after the payment is approved", "Lists every item that goes in the bag"),
        calleeDuties = listOf("Every item in the bag, receipt stapled", "Puts it on the pickup shelf", "Safe to retry: same order, same bag"),
    )

    // --- durable streams (NATS JetStream): the asynchronous kitchen ---------------------------------
    private val ACK = message("Ack") {
        string("stream")
        int64("seq")
    }

    private fun stream(subject: String, event: Message, publisher: List<String>, consumer: List<String>) =
        Api("NATS JetStream", "subject $subject", "Consume", event, ACK, publisher, consumer)

    val burgerTicket = stream(
        "kitchen.burgers",
        message("BurgerOrdered") {
            string("order_id")
            message("burger", Schemas.LINE_ITEM)
            string("special_requests", optional = true)
        },
        publisher = listOf("Publishes once the money is taken, then answers 202", "Never waits for the grill", "order_id is the message ID"),
        consumer = listOf("Acks only when the burger is built", "Not idempotent (unless I): a redelivery builds a second burger"),
    )
    val friesTicket = stream(
        "kitchen.fries",
        message("FriesOrdered") {
            string("order_id")
            enum("size", "SMALL", "MEDIUM", "LARGE")
            bool("salted")
        },
        publisher = listOf("Publishes once the money is taken, then answers 202", "order_id is the message ID"),
        consumer = listOf("Acks when the fries are out of the oil", "Not idempotent (unless I): a redelivery fries another batch"),
    )
    val drinkTicket = stream(
        "kitchen.drinks",
        message("DrinkOrdered") {
            string("order_id")
            enum("flavor", "COLA", "LEMON", "ROOT_BEER", "MYSTERY")
            bool("ice")
        },
        publisher = listOf("Optional: the meal ships without it if it dead-letters"),
        consumer = listOf("Acks when the cup is full and lidded", "A duplicate is just a spare soda"),
    )
    val packTicket = stream(
        "kitchen.pass",
        message("OrderReadyToPack") {
            string("order_id")
            message("dishes", Schemas.LINE_ITEM, repeated = true)
            string("missing", repeated = true)
            bool("dine_in")
        },
        publisher = listOf("Published when the last dish of the order is acked (the join)", "Lists anything dropped (no soda)"),
        consumer = listOf("Bags it, throws it on the shelf, calls the number", "Acks only when the bag is on the shelf"),
    )
    val refundTicket = stream(
        "payments.refunds",
        message("RefundRequested") {
            string("order_id")
            message("amount", Schemas.MONEY)
            enum("reason", "CUSTOMER_GAVE_UP", "DISH_DEAD_LETTERED", "STREAM_FULL")
        },
        publisher = listOf("Compensation: published when a paid order fails", "At least once: a refund must never be lost"),
        consumer = listOf("refund_id = order_id: must be idempotent", "Not idempotent (unless I): a duplicate refunds twice"),
    )

    /**
     * An event consumer with no staff of its own: chores pile up on the board and the floor crew works
     * through them whenever nobody needs them elsewhere. Nobody waits for the answer.
     */
    val chores = Api(
        "NATS core (at-most-once)", "subject lobby.chores", "DoChore",
        message("ChoreRequested") {
            enum("chore", "BUS_TABLE", "CLEAN_STALL")
            int32("where")
            string("order_id", optional = true)
            enum("mess", "CRUMBS", "SPILLED_SODA", "KETCHUP_CRIME_SCENE", "DO_NOT_ASK")
        },
        message("ChoreDone") {
            int32("where")
            float("cozy_score")
            string("done_by")
        },
        callerDuties = listOf("Publishes and moves on: no waiting, no retry, no ACK", "One event per vacated table or used stall"),
        calleeDuties = listOf("Works through the backlog when staff is free", "At-most-once: a crash or full board loses it", "No reply: nobody is waiting for one"),
    )

    /** Serverless: no staff on duty. The lights come on when someone walks in. */
    val lavatory = Api(
        "HTTPS (serverless)", "https://fn.lilburg.example/lavatory", "POST /invoke",
        message("LavatoryVisit") {
            string("key_code")
            enum("urgency", "RELAXED", "URGENT", "VERY_URGENT")
            bool("needs_paper")
        },
        message("VisitComplete") {
            int32("stall")
            int32("paper_left_pct")
            bool("hands_washed")
        },
        callerDuties = listOf("Paying customers only (card reader first)", "Waits out a cold start (lights on)"),
        calleeDuties = listOf("One visitor per stall", "Stateless: remembers nothing between visits", "Billed per visit, \$0 when idle"),
    )
}

/**
 * The reference architecture of Lil'Burg Inc., a burger chain that went "cloud native".
 *
 * ```
 *  customer ──> api-gateway ──> auth-service
 *                     └──────> order-service ──> payment-service ──> bank-api (3rd party)
 *                                order-service ──> inventory-db                  (persist order)
 *                                order-service ──> drinks-service / hot-drinks-service, fulfillment-service
 *                                                                (drink and coffee orders: synchronous, while you wait)
 *
 *  burger and combo orders: 202 + an order number, then asynchronous over durable streams (NATS JetStream)
 *                                order-service ══> kitchen.burgers ══> assembly-service ──> patty-cache ─(miss)─> grill ──> inventory-db
 *                                              ══> kitchen.fries   ══> fryer-service
 *                                              ══> kitchen.drinks  ══> drinks-service      (optional: degrade without soda)
 *                       (all dishes acked: the join) ══> kitchen.pass ══> fulfillment-service ──> customer served
 *       (a dish dead-lettered, or the customer gave up) ══> payments.refunds ══> payment-service ──> bank-api
 *
 *                  api-gateway ··> housekeeping                    (at-most-once event after dine-in orders: bus the table)
 *  walk-in ──> api-gateway ──> auth-service ──> lavatory-fn ··> housekeeping   (serverless; then: clean the stall)
 *
 *  floor crew (4 servers): help out at congested stations, otherwise do the housekeeping chores
 * ```
 *
 * Kitchen services are listed in the order the visualizer lays them out (4 x 3, row by row).
 * The dining room (with the chore board) and the lavatories live in the lobby.
 */
object Scenarios {
    /**
     * How slowly the kitchen works: every station's work time, and with it every internal timeout and ack deadline,
     * is this many times the "real" figure. A slower kitchen at a lower load is just as busy, but with fewer customers
     * and flying messages on screen, so congestion is easy to watch when you break something.
     */
    const val PACE = 2.0

    val lilBurg: Topology = topology("Lil'Burg Inc.") {
        ingress = "api-gateway"
        sloTarget = 0.99
        crew = CrewSpec(size = 4)
        // Idempotent consumers keep their processed-message ids in the one database everybody already uses.
        dedupeStore = DedupeStore("inventory-db", timeoutMs = 300.0 * PACE)

        service(
            ServiceSpec(
                "api-gateway", StationKind.COUNTER, pods = 2, workersPerPod = 32, queueCapacity = 64,
                latency = Latency(8.0 * PACE, 30.0 * PACE), autoscale = AutoscalePolicy(2, 6),
                api = Contracts.gateway, nickname = "Cashiers",
                purpose = "The front door. Takes every order, has the card checked, passes the ticket to the kitchen and gives the customer an answer (or an apology).",
            ),
        )
        // The kitchen is a grid: the front column is next to the customers, the back column holds the back end
        // (the bank, the fridge, the grill: what everything else ends up calling).
        // --- row 1: front office, ending at the bank ---
        service(
            ServiceSpec(
                "auth-service", StationKind.CARD_READER, pods = 2, workersPerPod = 6, queueCapacity = 20,
                latency = Latency(15.0 * PACE, 60.0 * PACE), errorRate = 0.001, autoscale = AutoscalePolicy(2, 6),
                api = Contracts.auth, nickname = "Card reader",
                purpose = "Proves customers are who they say: swipes the loyalty card, hands back who they are and what they may do. Every enterprise has one.",
            ),
        )
        service(
            ServiceSpec(
                "order-service", StationKind.TICKET_RAIL, pods = 2, workersPerPod = 8, queueCapacity = 30,
                latency = Latency(10.0 * PACE, 40.0 * PACE), autoscale = AutoscalePolicy(2, 4),
                api = Contracts.order, nickname = "Ticket rail",
                purpose = "The brain of the kitchen. Takes the money and records the order. Drinks it gets made while you wait; burgers and combos it puts on the kitchen streams and answers 202 with an order number. Eight threads a cook, and a thread waiting on a slow coffee is a thread nobody else gets, unless bulkheads (Q) are on.",
            ),
        )
        service(
            ServiceSpec(
                "payment-service", StationKind.REGISTER, pods = 2, workersPerPod = 8, queueCapacity = 20,
                latency = Latency(25.0 * PACE, 90.0 * PACE), autoscale = AutoscalePolicy(2, 6),
                api = Contracts.payment, nickname = "Register",
                purpose = "Takes the money: asks the bank to approve the charge and keeps the receipt. Never charges one order twice. Also works through the refunds stream when a paid order fails.",
            ),
        )
        service(
            ServiceSpec(
                "bank-api", StationKind.BANK, pods = 1, workersPerPod = 40, queueCapacity = 0,
                latency = Latency(160.0 * PACE, 900.0 * PACE), errorRate = 0.006, external = true,
                api = Contracts.bank, nickname = "The bank",
                purpose = "Somebody else's computer. Approves or declines cards. We can't hire cooks for it: only wait, retry or give up.",
            ),
        )
        // --- row 2: drinks and sides; the fridge at the back hands out frozen stock ---
        service(
            ServiceSpec(
                "hot-drinks-service", StationKind.COFFEE, pods = 1, workersPerPod = 2, queueCapacity = 10,
                latency = Latency(875.0 * PACE, 1_750.0 * PACE), errorRate = 0.003, coldStartMs = 6_000.0,
                autoscale = AutoscalePolicy(1, 2),
                api = Contracts.hotDrinks, nickname = "Espresso",
                purpose = "Brews coffee on two group heads, about 1.75 s a cup, two machines at most. Slow and small: past about 14 customers a second the coffee times out and the breaker opens.",
            ),
        )
        service(
            ServiceSpec(
                "drinks-service", StationKind.SODA, pods = 1, workersPerPod = 4, queueCapacity = 12,
                // eight taps at most, about 1.1 s a cup: past load 12 the drinks back up
                latency = Latency(550.0 * PACE, 1_100.0 * PACE), errorRate = 0.002, autoscale = AutoscalePolicy(1, 2),
                api = Contracts.drinks, nickname = "Soda taps",
                purpose = "Pours soda: while you wait for a drink order, from the kitchen.drinks stream for a combo. Optional in a combo: if it fails the meal ships without a drink (degraded). Two pods of four taps at most, about 1.1 s a cup: past about 12 customers a second the drinks back up.",
            ),
        )
        service(
            ServiceSpec(
                "fryer-service", StationKind.FRYER, pods = 2, workersPerPod = 3, queueCapacity = 16,
                latency = Latency(550.0 * PACE, 1_100.0 * PACE), errorRate = 0.003, coldStartMs = 5_000.0,
                // six baskets (the stream's in-flight limit) for nine cooks at most: past load 12 the fries back up
                autoscale = AutoscalePolicy(2, 3, targetUtilization = 0.55), fetchesFirst = true,
                api = Contracts.fryer,
                purpose = "Fries, from frozen fries the fridge hands over. Independent of the burger: pulls its own tickets from the kitchen.fries stream, at its own pace. Six baskets, about 1.1 s a batch: past about 12 customers a second the fries back up.",
            ),
        )
        service(
            ServiceSpec(
                "inventory-db", StationKind.FRIDGE, pods = 1, workersPerPod = 10, queueCapacity = 40,
                latency = Latency(12.0 * PACE, 70.0 * PACE), coldStartMs = 8_000.0,
                api = Contracts.db, nickname = "Walk-in fridge",
                purpose = "The one source of truth for stock and finished orders, and the frozen patties and fries the grill and fryer cook. Slow to start, hard to scale, everyone needs it.",
                crewCanHelp = false, costFactor = 4.0,
            ),
        )
        // --- row 3: the burger line, back to front: grill -> heat lamp -> bun station -> bagging, by the pickup counter ---
        service(
            ServiceSpec(
                "fulfillment-service", StationKind.BAGGING, pods = 2, workersPerPod = 4, queueCapacity = 20,
                latency = Latency(40.0 * PACE, 150.0 * PACE), errorRate = 0.002, autoscale = AutoscalePolicy(2, 6),
                api = Contracts.fulfillment, nickname = "Bagging",
                purpose = "Packs the order into a bag with the receipt and throws it onto the pickup shelf. For burgers and combos: pulls the order from the kitchen.pass stream once every dish is done, and calls the number.",
            ),
        )
        service(
            ServiceSpec(
                "assembly-service", StationKind.ASSEMBLY, pods = 2, workersPerPod = 3, queueCapacity = 16,
                latency = Latency(70.0 * PACE, 220.0 * PACE), errorRate = 0.002, coldStartMs = 4_000.0,
                autoscale = AutoscalePolicy(2, 6), fetchesFirst = true,
                api = Contracts.assembly, nickname = "Bun station",
                purpose = "Builds the burger: bun, patty, toppings, sauce, wrapper. Gets the patty itself. Pulls its tickets from the kitchen.burgers stream.",
            ),
        )
        service(
            ServiceSpec(
                "patty-cache", StationKind.HEAT_LAMP, pods = 1, workersPerPod = 16, queueCapacity = 40,
                latency = Latency(2.0 * PACE, 8.0 * PACE), coldStartMs = 1_500.0,
                api = Contracts.cache, nickname = "Heat lamp",
                purpose = "Patties the grill cooked in a batch, kept warm for 10 seconds. A hit skips the grill; a miss costs a trip to it, and the grill sends the rest of its batch here.",
                crewCanHelp = false, costFactor = 0.5, cache = CacheSpec(capacity = 12, ttlMs = 10_000.0),
            ),
        )
        service(
            ServiceSpec(
                "grill-service", StationKind.GRILL, pods = 2, workersPerPod = 2, queueCapacity = 16,
                latency = Latency(2_000.0 * PACE, 4_000.0 * PACE), errorRate = 0.004, coldStartMs = 5_000.0,
                autoscale = AutoscalePolicy(2, 8, targetUtilization = 0.8), fetchesFirst = true,
                api = Contracts.grill,
                purpose = "Fetches frozen patties from the fridge and cooks them, three at a time: one for the burger that asked, two for under the heat lamp. Slow (about 4 s a batch) and hot. Only called when the heat lamp has none ready, but in a rush that's all the time.",
            ),
        )

        // --- the lobby ---
        // No staff of its own: the floor crew does the chores whenever nobody needs them elsewhere.
        service(
            ServiceSpec(
                "housekeeping", StationKind.HOUSEKEEPING, pods = 0, workersPerPod = 1, queueCapacity = 30,
                latency = Latency(420.0 * PACE, 1_100.0 * PACE), crewOnly = true,
                api = Contracts.chores, nickname = "Chore board",
                purpose = "Keeps the dining room tidy and cozy and the stalls clean. A work queue with no staff of its own: the four floor-crew servers do the chores before anything else, and keep up to about 13 customers a second.",
            ),
        )
        service(
            ServiceSpec(
                "lavatory-fn", StationKind.RESTROOM, pods = 0, workersPerPod = 1, queueCapacity = 4,
                latency = Latency(700.0, 2_000.0), coldStartMs = 1_200.0, autoscale = AutoscalePolicy(0, 3),
                serverless = true, idleTimeoutMs = 6_000.0,
                api = Contracts.lavatory, nickname = "Restrooms",
                purpose = "The restrooms. Serverless: nobody on duty. The lights (an instance) come on when someone walks in, and go off when it's quiet. Every visit asks for a clean-up.",
            ),
        )

        // The burger: assembly grabs a patty from the heat lamp, or has the grill cook one, then builds it.
        fun StepsBuilder.patty() = cacheAside("patty-cache", timeoutMs = 40.0 * PACE, refill = 2) {
            call("grill-service", timeoutMs = 6_000.0 * PACE, retries = 1) {
                call("inventory-db", timeoutMs = 300.0 * PACE, retries = 1)
            }
        }

        // Bulkheads (Q, off by default): no more than half of an order-desk cook's 8 threads may wait on coffee, on
        // sodas or on bagging, the stations only some orders need, so a slow one can't starve the burgers. Payment
        // and the fridge get none: every order needs them, so when they're slow there is nothing to save.
        fun StepsBuilder.pay() = call("payment-service", timeoutMs = 1_400.0 * PACE, retries = 1) {
            call("bank-api", timeoutMs = 1_000.0 * PACE, retries = 2)
        }

        fun StepsBuilder.payAndBag() {
            pay()
            call("fulfillment-service", timeoutMs = 800.0 * PACE, retries = 1, bulkhead = 3)
        }

        // --- the asynchronous kitchen: durable streams, each pulled by one station ---
        // maxInFlight is the stream's partition count: hiring more cooks than that doesn't help.
        stream("kitchen.burgers", consumer = "assembly-service", maxInFlight = 16, ackWaitMs = 7_000.0 * PACE, api = Contracts.burgerTicket) {
            patty()
        }
        stream("kitchen.fries", consumer = "fryer-service", maxInFlight = 6, ackWaitMs = 1_500.0 * PACE, api = Contracts.friesTicket) {
            call("inventory-db", timeoutMs = 300.0 * PACE, retries = 1) // frozen fries from the fridge
        }
        stream("kitchen.drinks", consumer = "drinks-service", maxInFlight = 8, ackWaitMs = 2_000.0 * PACE, api = Contracts.drinkTicket)
        stream("kitchen.pass", consumer = "fulfillment-service", maxInFlight = 6, ackWaitMs = 1_500.0 * PACE, api = Contracts.packTicket)
        stream("payments.refunds", consumer = "payment-service", maxInFlight = 4, ackWaitMs = 3_000.0 * PACE, maxDeliver = 5, api = Contracts.refundTicket) {
            call("bank-api", timeoutMs = 1_000.0 * PACE, retries = 2)
        }

        // Burgers and combos: pay at the counter, get 202 and an order number, wait at the pickup counter
        // (15 s at most). About a third eat in; once they leave, the gateway publishes a BUS_TABLE chore.
        endpoint("POST /orders/combo", weight = 0.38, clientTimeoutMs = 4_000.0 * PACE, patienceMs = 15_000.0) {
            call("auth-service", timeoutMs = 250.0 * PACE, retries = 2)
            call("order-service", timeoutMs = 3_600.0 * PACE, bulkhead = 24) {
                pay()
                call("inventory-db", timeoutMs = 300.0 * PACE, retries = 2)
                asyncOrder(join = "kitchen.pass", compensate = "payments.refunds") {
                    leg("kitchen.burgers")
                    leg("kitchen.fries")
                    leg("kitchen.drinks", optional = true)
                }
            }
            publish("housekeeping", fraction = 0.35, delayMs = 3_000.0, whenServed = true)
        }
        endpoint("POST /orders/burger", weight = 0.28, clientTimeoutMs = 4_000.0 * PACE, patienceMs = 15_000.0) {
            call("auth-service", timeoutMs = 250.0 * PACE, retries = 2)
            call("order-service", timeoutMs = 3_600.0 * PACE, bulkhead = 24) {
                pay()
                call("inventory-db", timeoutMs = 300.0 * PACE, retries = 2)
                asyncOrder(join = "kitchen.pass", compensate = "payments.refunds") {
                    leg("kitchen.burgers")
                }
            }
            publish("housekeeping", fraction = 0.35, delayMs = 3_000.0, whenServed = true)
        }
        // Drinks and coffee are still made while you wait: a synchronous call chain.
        endpoint("POST /orders/drink", weight = 0.14, clientTimeoutMs = 4_000.0 * PACE) {
            call("order-service", timeoutMs = 3_600.0 * PACE, bulkhead = 24) {
                call("drinks-service", timeoutMs = 2_000.0 * PACE, retries = 1, bulkhead = 4)
                payAndBag()
            }
        }
        // Coffee is slow and the espresso machine has two group heads: a natural bottleneck.
        endpoint("POST /orders/coffee", weight = 0.14, clientTimeoutMs = 4_000.0 * PACE) {
            call("order-service", timeoutMs = 3_600.0 * PACE, bulkhead = 24) {
                call("hot-drinks-service", timeoutMs = 3_000.0 * PACE, retries = 1, bulkhead = 4)
                payAndBag()
            }
        }
        // Walk-ins who only want the restroom. The key is for customers only, so the card reader first.
        endpoint("POST /lavatory", weight = 0.06, clientTimeoutMs = 6_000.0) {
            call("auth-service", timeoutMs = 250.0 * PACE, retries = 2)
            call("lavatory-fn", timeoutMs = 5_000.0, bulkhead = 4) {
                publish("housekeeping", fraction = 0.5) // somebody has to clean up after
            }
        }
    }
}
