# Lil'Burg

**An enterprise microservice simulator disguised as a burger joint.**

![Lil'Burg in 16 seconds: a Friday rush, a tour bus, a bad deploy, a power cut and DNS, then the rollback and the recovery](docs/animation.webp)

Every customer is a request. Every kitchen station is a service. Every cook is a pod. Turn up the load, break
things on purpose, and watch the failure spread the way it does in production: cooks blocked on calls that will
never come back, tickets piling up on the rail, retry storms, circuit breakers slamming shut, customers storming out
with a `504` over their heads. Then pause and hover over anything to see what it is doing, and why.

It's a discrete-event simulation written in Kotlin, with a visualizer built on [libGDX](https://libgdx.com/) that
looks like an old arcade game.

## Quick start

Requires a JDK 21+ (tested with JDK 25). The Gradle wrapper downloads everything else.

```bash
./gradlew :app:run                 # the arcade visualizer (fullscreen; Esc quits)
./gradlew :sim:run --args="--help" # the headless simulator, with a text report
./gradlew :sim:test                # unit tests for the simulation engine
./gradlew :app:fatJar              # app/build/libs/app-all.jar (java --enable-native-access=ALL-UNNAMED -jar ...)
```

Once it's running: hold **+** for more customers, press **M** to let the chaos monkey loose, **Space** to freeze
time and hover over anything, and **F1** for every key.

## What it shows

The joint is slightly crappy on purpose. It copes with a load of 10 customers a second; past that it breaks, each
station in its own way. Retries, circuit breakers and the autoscaler are on, but bulkheads, the rate limiter, deadline
propagation and idempotent consumers start switched off: they're fixes to turn on once you've watched what they fix
go wrong.

- **Synchronous calls:** thread-per-request pods, timeouts, retries with exponential backoff and jitter, idempotency
  keys, circuit breakers, bulkheads, deadline propagation, a rate limiter at the door, graceful degradation.
- **Messaging:** durable streams in the style of NATS JetStream, with acks, redelivery, duplicates, dead-letter queues
  and redrive, in-flight limits and backpressure; idempotent consumers (at a price); fire-and-forget events that are
  simply lost when nobody is listening.
- **Workflows:** `202 Accepted` and an order number, an aggregator with a completion timeout and partial results, and
  saga-style refunds when an order fails.
- **Caching:** cache-aside with real stock: expiry, a cold cache after a restart, and the stampede that follows.
- **The platform:** an autoscaler with cold starts that can't see threads stuck waiting, a serverless function that
  scales to zero, a third-party API billed per call, and a shared floor crew of generalists.
- **Breaking it:** nine real production failure modes (crashloops, expired certificates, pool leaks, GC pauses, noisy
  neighbours, bad deploys, DNS, full disks, power cuts), tour buses and a chaos monkey.
- **Seeing it:** distributed traces, an enterprise log at every level, a message-contract inspector, a call-graph map,
  an SLO with an error budget, and the cloud bill, live.

## Contents

- [What you're looking at](#what-youre-looking-at)
- [Controls](#controls) and [things to try](#things-to-try)
- [Failure modes](#failure-modes)
- [Inspection mode](#inspection-mode)
- [Enterprise log viewer](#enterprise-log-viewer)
- [Schema mode](#schema-mode)
- [Command line](#command-line)
- [Simulation model](#simulation-model-sim)
- [Text](#text) and [project layout](#project-layout)
- [License](#license)

## What you're looking at

| Burger joint                         | Distributed system                                          |
|--------------------------------------|-------------------------------------------------------------|
| Customer walking in                  | Incoming request (Poisson arrivals). The bouncer checks them at the door, but the request reaches the `api-gateway` only when they get to the counter (`SimConfig.walkInMs`, 800 ms in the visualizer), so nothing flies into the kitchen while they're still walking over. Latency and the client timeout count from the counter. Bored on their phone at first, then arms crossed and foot tapping, then red-faced and steaming as the 8 s client timeout gets close |
| Customer holding a number            | An **asynchronous order** (burgers and combos): they paid at the counter and got `202 Accepted` plus an order number, and now wait by the pickup shelf while the kitchen works through its streams. The number in the bubble turns orange, then flashing red, as their 15 s patience runs out (`504 GAVE UP WAITING`, and a refund). Bagging calls the number when the bag hits the shelf |
| Customer storming out                | Failed request: red face, fist in the air, the status code in a speech bubble |
| Order line, cashier counter          | `api-gateway` queue and workers. Each cashier is one gateway pod: a customer steps up to the window of the pod that took their request |
| Bouncer at the door                  | Ingress rate limiter (token bucket) → `429`                  |
| Kitchen station                      | A service. The caption in parentheses says what it is in the burger joint: `auth-service` (card reader), `order-service` (ticket rail), `inventory-db` (walk-in fridge)… The column next to the customers is the front; the column farthest from them is the back end that everything else ends up calling: the bank, the walk-in fridge, the grill. The bottom row is the burger line, from the back to the pickup counter: grill → heat lamp → bun station → bagging |
| Cook                                 | A pod. Reading the manual in a yellow cap = cold start, flat on the floor with X eyes = crashed (with restart countdown), frozen cyan = GC pause |
| Cook's mood                          | Working = doing the station's own job, at its own pace: punching in orders at the tills, swiping cards (card reader), writing and pinning up tickets (ticket rail), the card terminal going from yellow to green (register), stamping APPROVED (the bank), lifting crates (the walk-in fridge), flipping patties high off the spatula (grill), handing over a plated patty (heat lamp), dropping the top bun on (bun station), shaking the fry basket, filling a soda cup, a steaming mug (espresso), folding and stapling the bag (bagging). Arms crossed, foot tapping = blocked on a downstream call. Phone, yawning, then asleep with a snot bubble = idle for a while (over-provisioned). Flailing and sweating = every thread busy with a queue behind them ("!!" when the queue is half full). Red, steaming and swearing = their downstream calls keep failing or hang for ages. Munching the stock with a growing belly = crashloop memory leak |
| Dots above a cook                    | Worker threads: yellow computing, orange blocked on a downstream call, purple doing work nobody is waiting for any more, red leaked |
| Busy 6/8, Queue, Lag                 | Under the appliance: how many of the station's workers (threads) are busy out of those ready, yellow at three quarters and red when all are busy and work is waiting (`Starting up` while the first cook boots). Right: what waits, the stream lag at stations that pull from a stream, and the queue, shown only when there is one: a request queues only when every worker is busy. The heat lamp shows its stock instead (`Stock 5/12`) |
| Tickets on the rail                  | Requests queued for a free worker (grey = the caller already gave up) |
| Orange tickets on the rail           | Messages waiting on a **durable stream** (NATS JetStream style) that this station pulls from: `kitchen.burgers`, `kitchen.fries`, `kitchen.drinks`, `kitchen.pass` (bagging) and `payments.refunds` (the register). Red = a message being delivered again. **LAG** is the consumer lag, **DLQ** how many messages sit in its dead-letter queue right now (X redrives them). A burger, fries or soda flying to the bagging station is a finished dish being acked |
| NO ACK! / DUPLICATE! / DEAD LETTER!  | The stream's at-least-once delivery at work: no ack within the ack wait, so the broker hands the message out again while the slow delivery is still cooking (if both finish, that's a duplicate: a second batch of fries, a second bag in the bin, a refund paid twice); after 3 failed tries the message goes to the dead-letter queue. With partial orders on (J), the customer gets the rest of the order (`206`) and a refund for the missing dish; otherwise the order fails (`500`) with a refund. Hover **DLQ n** while paused to see each dead letter, why it died and what became of its customer |
| Tickets flying out / food flying back| Synchronous RPCs and responses (burnt patty = `500`, X = `503/504`). A ticket leaves from the very cashier or cook (pod) whose job makes the call and lands on the one that picks it up, or on the rail when every worker is busy; the answer goes back to the same instance. An answer never leaves before its ticket has landed: a quick call (the heat lamp answers in a few milliseconds, faster than a ticket can fly over) waits for its ticket, the cook is seen doing the work, and then the answer flies back. Stream messages likewise leave from the instance that published them |
| Heat lamp                            | `patty-cache`, a cache-aside lookup in front of the grill, holding real stock: the patties piled on its shelf. A hit takes one; a miss sends back an empty plate ("Miss"), and the bun station asks the grill to cook one. The grill cooks three at a time: one for that burger, the other two fly over to the heat lamp. Nothing else fills it, so it opens empty (a cold cache), a power cut or a crash empties it (`Restarted: n lost`), a patty left 10 s goes stale, and a full lamp bins what doesn't fit (`Full: n binned`). The hit ratio isn't set anywhere: it comes out of the traffic (about two in three). Hover it, paused, for stock, hits, misses and what was thrown out |
| Burger assembly board                | `assembly-service`: takes a patty (heat lamp, or the grill on a miss) and builds the burger |
| Grill                                | `grill-service`: slow on purpose, about 4 s a batch. Like the fryer and the bun station, it fetches its ingredients first (a ticket to the fridge, frozen patties back) and then cooks; the other stations do their own work first and then call on. Quiet, the cooks nap; in a rush the autoscaler hires all eight grill pods and they cook nonstop, while the bun station's cooks stand waiting on them |
| Fryer                                | `fryer-service`: about 1.1 s a batch, and only six baskets (the `kitchen.fries` stream lets 6 tickets into the oil at once), so it tops out at about 4.6 fries a second, what a load of 12 brings. Above that the fries back up: the stream fills to its 40 tickets, combos wait for their fries, and new combos are refused (`503`). The autoscaler hires a third pod at most; more cooks wouldn't help |
| Soda taps                            | `drinks-service`: about 1.1 s a cup and two pods of four taps at most, so it tops out at about 6½ drinks a second (drink orders, and the soda in every combo), what a load of 12½ brings. Drink orders are poured first; past that the combos' sodas pile up on `kitchen.drinks` until it is full, and new combos are refused (`503`) |
| Bagging station                      | `fulfillment-service`: packs the order, then the cooks throw it (meal bag, burger, soda or coffee, plus a stapled receipt) onto the pickup shelf next to the counter. For drink and coffee orders it is a synchronous call and the receipt flies back to `order-service`; burgers and combos reach it on the `kitchen.pass` stream once every dish is acked |
| Pickup shelf and bin                 | Customers grab their own order off the shelf and walk out with it. If the order fails after packing, or the bag was packed for a caller that already gave up, it goes in the bin |
| Pink shirts                          | The **floor crew**: four janitors and spare hands who belong to no station and wait at spare registers next to the cashiers when free. Their job is the chores, first and always: every mess gets a server, and nothing pulls them off one. Only when the dining room is clean and the line at the counter keeps building (killed cashiers, a rush before the autoscaler catches up) does a free server open a till: they walk over, put on the visor and apron, and serve as an extra cashier, 1.5 s to switch roles instead of a cold start, but 1.3× slower than the regulars. The next mess calls them back (after the customer in hand). They never help in the kitchen: the kitchen and the back end scale on their own, or with ↑/↓ |
| Chore board (dining room)            | `housekeeping`, an **async event consumer with no staff of its own**, on at-most-once NATS core (no acks, no redelivery). About a third of combo and burger customers eat in; when they leave, they leave their rubbish on the table and the gateway (the cashier who served them) publishes a fire-and-forget `BUS_TABLE` chore, and every other restroom visit publishes a `CLEAN_STALL` chore. Free floor-crew servers grab an apron and a rag and work through the board (consumer **LAG** at the cart). Chores come first: a server per mess, and nothing pulls them away. Four servers keep up to about 13 customers a second; past that the messes wait. Dirty tables can't be sat at; TIDY % and the hearts show how cozy it is |
| Mess with flies and stink lines      | A **lost event**: the chore board was down, full, or the server doing it got knocked out. Nobody retries fire-and-forget, so nobody comes (it decays after 20 s) |
| Restrooms                            | `lavatory-fn`, a **serverless function**: no regular staff, zero pods at rest. A visitor (after getting the key from the card reader) starts an instance with a 1.2 s cold start (flickering light), up to 3 stalls; idle stalls go dark after 6 s. Scaled to zero it shows `$0.00/HR`. Feet under a door = an invocation in progress. A puddle in front of a stall = a `CLEAN_STALL` chore waiting for the floor crew (a wet-floor cone while it's being mopped) |
| Customer photo on a flying ticket    | **Trace mode** (T): every message in the air carries an ID badge with the face of the customer it is for, so you can follow one order through the kitchen. Queued tickets get a tiny face, orders on the shelf too |
| Espresso machine                     | `hot-drinks-service`: slow, two group heads, its own `POST /orders/coffee` menu item |
| Walk-in fridge                       | `inventory-db`: small connection pool, does not autoscale. It hands the grill frozen patties (pink, frosted) and the fryer frozen fries (a blue freezer bag); everyone else gets a record |
| Bank                                 | `bank-api`: an external dependency that you can't scale      |
| CB light on a station                | Circuit breaker: green closed, yellow half-open, red open    |
| Burgers in the HUD                   | Remaining error budget for the 99% SLO. There is no game over: every outage here is self-inflicted, to learn from. When the budget runs out the ticker says the SLO is breached, and the shift goes on; successes earn it back |
| Score                                | The profit in cents: what customers paid, minus vouchers, minus the bill. A served customer pays 6¢ for an order under 600 ms, 4¢ for a slower one, 2¢ without the soda, 1¢ for a partial order (`206`, e.g. no fries). Every angry customer (any error, bounced at the door included) gets a 4¢ voucher, like a service credit for breaking an SLA: an unhappy customer costs more than a happy one brings in. A healthy joint makes a modest profit (about 10% at the default load, more when busy); lose a third or so of the customers and it makes a loss |
| Revenue, Costs, Profit in the HUD    | **The till.** The top row is lifetime: revenue (sales minus vouchers; red when the vouchers win), costs (the cloud bill) and profit (revenue minus costs: the score, in dollars). Under each is its average per hour over the last simulated minute, so revenue and costs compare like for like. Pause and hover it for the breakdown, the rate the joint costs right now, and the margin |
| `$/h` on a station                   | **What the joint costs** (`Pricing`). Every pod is billed while it exists ($5.40/hr; the database is a 4× instance, the heat lamp a ½× one), busy or idle, starting or crashed. The restroom function only while an instance boots or works ($21.60/hr each). The four floor-crew servers by the hour ($4.50 each), always. The bank per call ($0.01), retries included. The costs come off the score. Hover a station (paused) for its breakdown |

The call graph. Press **G** to overlay it as a map: every line is labelled with the kind of dependency it is:
**waits** (a synchronous call: the caller holds a thread for the answer), **stream** (at least once: messages wait
if the consumer is down), **event** (at most once: fire and forget), **shared DB**, **cache**, **3rd party**, and
**dedupe DB** while idempotent consumers are on. Pause and hover a label for what that dependency means: what the
caller suffers when the other end fails, the timeout and retries, and how the other end is doing right now.


```
customer → api-gateway → auth-service
                       → order-service → payment-service → bank-api        (pay at the counter)
                         order-service → inventory-db                      (persist order)
                         order-service → drinks-service | hot-drinks-service, then payment, fulfillment
                                                                           (drink and coffee orders: synchronous, you wait at a table)

burger and combo orders: 202 + an order number, then durable streams (══>, NATS JetStream, at-least-once)
                         order-service ══> kitchen.burgers ══> assembly-service → patty-cache ─(miss)→ grill-service → inventory-db
                                                                          (the grill's batch: 1 to the bun station, 2 to patty-cache)
                                       ══> kitchen.fries   ══> fryer-service → inventory-db      (frozen fries)
                                       ══> kitchen.drinks  ══> drinks-service      (combos; optional: degrade instead of failing)
       every dish acked (the join), or ══> kitchen.pass    ══> fulfillment-service  → the customer is served
       what's ready by 75% of patience                                                (206: only part of the order)
       a dish missing, or the
       customer gave up (compensation) ══> payments.refunds ══> payment-service → bank-api

             api-gateway ··> housekeeping         (at-most-once BUS_TABLE chore after dine-in orders)
walk-in   →  api-gateway → auth-service → lavatory-fn ··> housekeeping   (serverless; POST /lavatory, 6% of traffic;
                                                                        then a CLEAN_STALL chore for half the visits)
floor crew (4 servers, waiting by the cashiers): the housekeeping chores first; a long line at the counter only when it's clean
```

The kitchen deliberately works at half speed (`Scenarios.PACE = 2`: every station's work time, internal timeout and ack
deadline is doubled) and the default load is a gentle 2 customers per second. Load 10 is what the joint can sustain;
past it, things start to break, each station in its own way. The stations are about as busy as a
faster kitchen at a higher load, but with far fewer customers and flying messages on screen, so when you break
something the congestion is easy to follow. Turn the load up with `+` if you want a rush.

## Controls

The title screen and a card at the start of every shift show the three keys to begin with: **+** for more
customers, **−** for fewer, and **M** to let the chaos monkey loose (random failures; M again stops it). The card
goes away after 12 seconds or at the first key press.

| Key | Action |
|---|---|
| ←/→, Tab, mouse click | Select a station |
| F | **Failure modes** menu (see below); click a row or press its number |
| 1 … 9 | Toggle failure mode N on the selected station |
| Shift + 1 … 9 | Apply failure mode N to every station at once |
| 0 / Shift + 0 | Fix the selected station / fix everything |
| Z / B | Shortcuts for throttled / bad deploy |
| S | **Schema mode**: inspect the message contracts of the selected station (see below) |
| + / − | **Load dial**: customers per second, one at a time (starts at a gentle 2; 0 to 80). Hold the key down and it keeps going, faster after two seconds. Up to 10 the joint copes; past it, one failure mode after another (see Rush hour below) |
| ↑ / ↓ (or ] / [) | Hire / send home a cook at the selected station (scale pods manually) |
| K | Kill a pod |
| T | **Trace mode**: the customer's face on every message in flight |
| U | Tour bus: 4× traffic for 8 s |
| W | Toggle whether the floor crew may open a till at the counter when the dining room is clean and the line is long (off: chores only) |
| I | Toggle idempotent stream consumers: a repeated delivery has no side effects (no second bag, no double refund). **The price**: every delivery checks and records its message id in `inventory-db` first, so the shared database gets about 3× the calls, and when it is down or slow, no stream can ack anything |
| J | Toggle partial orders: the order goes out with what is ready (`206`, +3 points, a sad customer and a refund) instead of failing or waiting forever |
| Q | Toggle **bulkheads** (off by default): no more than 4 of an order-desk cook's 8 threads may wait on the espresso, on the soda taps or on bagging (and 4 a cashier on the restrooms), so one slow station can't tie up every thread and starve the orders that don't need it. A call past the limit fails at once (`503 Bulkhead full`, a "Bulkhead" popup at the caller). **The price**: near the espresso's limit, coffees that would have waited their turn and made it now fail fast |
| E | **Enterprise log viewer**, with the dead-letter queues under it (see below) |
| Shift + E | Cycle the log viewer's lowest level: TRACE, DEBUG, INFO, WARN, ERROR |
| Mouse wheel, PgUp / PgDn, Home / End | In the log viewer: scroll back, jump to the oldest line, follow the tail again |
| R / C / A | Toggle retries / circuit breakers / autoscaler (the hint bar shows each toggle green when on) |
| L / D / M | Toggle ingress rate limiter / deadline propagation / chaos monkey. Deadline propagation drops work whose caller has given up, and **the price**: a station also refuses a call when less of the deadline is left than its work has been taking lately (`504 Deadline too short`, a grey "Too late"). Most of those would have missed anyway, but work times vary: the station tooltip counts how many probably would have made it |
| X / Shift + X | **Redrive** the selected station's dead-letter queue (or every one) back onto the stream. A dish for an order still being made rejoins it; a dish or bag for an order that is over is wasted work (or dropped unread with D); a lost refund gets paid. Fix the cause first, or they just die again |
| G | The map: the call graph, each line labelled with the kind of dependency (see above) |
| , / . | Slow down / speed up time (1/40× … 4×; default 1/8× so you can watch the cooks; walking and flying slow down with it) |
| Space | Pause = **inspection mode**: hover over anything (see below) |
| Enter | While inspecting: step 100 ms of simulated time |
| F1 / H | Help: legend and every key binding |
| N | New shift (reset) |
| Esc | Quit, from any screen |

### Things to try

- **Fail fast vs. fail slow.** Give the `bank-api` an expired certificate (2), then a DNS failure (7). The certificate fails every call in milliseconds and the breaker opens. DNS calls vanish, and every caller holds a thread until its timeout: the slow failure takes down far more of the kitchen.
- **Retry storm.** Throttle the `bank-api` (Z) with retries on. Payment threads block, then order-service threads, then the gateway's. Toggle retries off (R) and compare.
- **Cache stampede.** Power out the `patty-cache` (9): the patties under the lamp are lost. Every order now hits the grill, and the autoscaler has to hire cooks, who take 5 s to cold-start. Fix it (0) and the lamp comes back empty: for a moment every burger still misses, the grill is swamped, and it overfills the lamp (`Full: n binned`) before the hit ratio settles again. A new shift (N) starts the same way, with a cold cache.
- **Rush hour.** Turn the load up to 10 (hold +): every station is busy, the grill hires most of its cooks, and everything still gets served. Up to 12: the slow grill can't keep the bun station in patties, the burger stream fills in bursts and burgers are refused (`503`); the fries and the sodas pile up on their streams (`Lag`) and some orders go out without fries (`206`, refunded). Up to 14: the drinks stream fills and combos are turned away, coffee at the espresso times out (`504`) until its circuit breaker opens, customers waiting at the pickup give up, and the four janitors can't keep up with the messes. Hover the fryer, paused: at the in-flight limit, more cooks won't help.
- **Stale stock.** Turn the load right down (−) and hover the heat lamp: patties go stale under it before anyone asks for them, and the hit ratio drops.
- **Slow leak.** Leak the `order-service` pool (3), then pause and hover the red slots. Capacity drains until a restart (K) or a fix returns the threads.
- **Shared database.** GC pauses on the `inventory-db` (4). Everything depends on it, and p99 explodes while p50 looks fine.
- **Thundering herd.** Turn the autoscaler off (A) and send a tour bus (U). Then turn on the rate limiter (L) and do it again.
- **Bulkheads.** At load 10 or 12, throttle the espresso (select it, Z). Coffee orders hold the order desk's threads while they wait, all 8 a cook (hover the ticket rail: `Busy 16/16`), so burger orders queue behind them, time out, and the cashiers' circuit breaker on the order desk opens: now nobody gets anything. The autoscaler doesn't notice, because a thread waiting on a call burns no CPU. Turn bulkheads on (Q): at most 4 threads a cook wait on coffee, the rest fail fast (`Bulkhead`), and burgers flow again; only the coffee customers are angry. Then throttle the soda taps instead: bulkheads don't save you there. Failing drink orders and refused combos trip the cashiers' breaker, which covers the whole order desk.
- **Shared spare capacity.** Turn the autoscaler off (A), turn the load up to 10 and kill the cashiers (click the counter, K). Once the dining room is clean, a pink server opens a till and the line moves again; the next dirty table calls them back. Turn crew help off (W) and compare the line.
- **Wasted work.** Throttle a service and watch the purple dots and grey tickets: cooks still cooking for customers who already left. Deadline propagation (D) drops that work.
- **Lost events.** Give `housekeeping` a DNS failure (7) or a power outage (9). Orders keep succeeding, since nobody waits for an event, but the tables and stalls fill with messes that nobody is coming for. Fix it and the crew works off the backlog; lost events stay lost.
- **Follow one order.** Press T, then Space, and hover a badge: one customer's request fans out to the stations and comes back as food.
- **Duplicates.** Throttle the `fryer-service` (Z). Fries now take longer than the stream's 3 s ack wait, so the broker hands each ticket out again while the first batch is still in the oil: `NO ACK!`, then `DUPLICATE!`. The autoscaler hires on the lag, but the stream allows only 6 in flight. Press I to make the consumers idempotent, and the duplicates turn into harmless `DEDUPED`.
- **Poison messages and compensation.** Bad-deploy the fryer (B). Failed fries are delivered again, and after 3 tries they go to the dead-letter queue (`DLQ` on the station). The customer gets the burger and soda without fries (`206`, orange `+3 no fries`) and a refund for the fries goes out on `payments.refunds` to the register. Turn partial orders off (J) and the whole order fails with `500` instead. Open the log viewer (E) to watch it happen in triplicate.
- **Redrive.** Bad-deploy the fryer (B) and let a few fries dead-letter. Press X while it is still broken: they die again. Fix it (0), then X: fries for customers still waiting rejoin their orders, fries for customers who already got their `206` are made for nobody. Break the register's refunds (B on `payment-service`) and redrive them after the fix: the lost refunds are paid.
- **Nothing is free.** Turn on I and open the map (G): five new `dedupe DB` lines all end at the walk-in fridge. Give `inventory-db` a GC pause (4) with I on and off, and compare the streams. Turn on D and throttle the bank (Z): the register refuses calls it can't finish in time, and some of them would have made it.
- **The bill.** Hire cooks (↑) at a quiet station and watch the burn rate climb while they nap. Throttle the bank with retries on: every retry is billed. Turn the load down and the restroom costs nothing. The FinOps bot in the log viewer (E) nags about idle pods.
- **Completion timeout.** Throttle the fryer (Z) with partial orders on. Once a customer has used 75% of their patience, the aggregator stops waiting: what is ready goes out, the fries still on the rail are cancelled (`Wasted` when they finish), and the customer is refunded the difference. With J off they wait it out and many give up (`504`).
- **A stream absorbs an outage.** Power out the fryer (9). Calls would fail at once, but the fries tickets just wait on the stream (orange tickets, `LAG`). Customers with numbers pile up at the pickup and some give up (`504`, refund). Fix it (0) and the backlog is worked off, including fries for customers who already left. Turn on deadline propagation (D) and the consumer drops those unread.
- **Scale to zero.** Turn the load down (−). The cooks fall asleep, the restroom lights go out and its meter drops to `$0.00/HR`. The next visitor waits for the cold start.

## Failure modes

Press **F** for the menu. Each mode is a real production failure, with the symptoms it really has:

| # | Mode | What the simulation does | In the kitchen |
|---|---|---|---|
| 1 | Crashloop | Memory grows with uptime (latency creeps up), then the pod is `OOMKILLED` after 2–6 s. Restarts back off 2 s, 4 s, 8 s, 16 s (`CrashLoopBackOff`) | Cooks snack on the stock until they pass out. Then again. |
| 2 | Cert expired | Every connection fails the TLS handshake immediately (`525`). A fast failure: breakers open quickly | The health certificate on the wall expired at midnight. |
| 3 | Pool leak | 20% of finished requests never return their worker slot. Capacity drains to zero; restarting a pod gives the slots back | Somebody keeps pocketing the spatulas. |
| 4 | GC pauses | Pods randomly freeze for 0.3–1.2 s of stop-the-world collection: p50 stays fine, p99 explodes | Cooks freeze mid-flip to reorganise their thoughts. |
| 5 | Throttled | A noisy neighbour steals CPU: latency ×5 | The food truck next door is borrowing our stove. |
| 6 | Bad deploy | 60% extra internal errors (`500`) | Recipe v2.0 shipped Friday 5 pm, no canary. Ketchup is mayo now. |
| 7 | DNS failure | Calls never arrive and never fail: callers hold their threads until their timeout (`504`). A slow failure, the worst kind | The phone number changed and nobody told us. It's always DNS. |
| 8 | Disk full | Half of all writes fail (`507`), the rest are slower from log I/O | 40 GB of `DEBUG: patty flipped` filled the dumpster. |
| 9 | Power out | Zone outage: every pod down, connections refused (`503`) until power returns | Someone plugged the milkshake machine into the server rack. |

The chaos monkey (M) strikes every 5–12 s, at one random healthy station or, almost half the time, two or three at once: a random failure mode for 8–20 s each, or a pod or two killed. Now and then it also sends a cashier home (a gateway pod) or flags down a tour bus (3–5× traffic for 6–12 s).

## Inspection mode

Press **Space** to pause. Time stops: customers, cooks and flying messages freeze where they are, and
whatever is under the mouse gets highlighted and explained. The pointer is forgiving: a few pixels off a small
target (a thread dot, a ticket, a message) still counts, the most specific thing under the mouse wins over the
station behind it, and in the gaps between targets it stays on the one it was on.

- **A flying message**: request, response or error, who sends it to whom, the RPC and transport, and the
  **contract between the two**: what the caller promises (its timeout, its retries with the same idempotency key,
  whether it can ship without the answer, plus per-API duties such as "order_id is the idempotency key") and what
  the callee promises back (the response or an honest error code, no double billing, "may forget anything" for
  the cache, at-most-once for chore events…). Then a sample of the payload (or the error `Status`), the trace
  envelope, how long the answer took, and whether the caller has already given up. Queued tickets show the contract too.
- **A customer**: the endpoint, how long they've waited or how they left, retries, cache hits, and the
  request's **span tree** across every service it touched, with the status and duration of each span. An angry
  customer says **why**, in plain words: the station whose queue was full, the cook who crashed, the breaker that
  was open (and to which station), the call that timed out and what it was still waiting on, the stream that was full,
  or the dish that never came. An impatient one says how much of their patience is gone and what's holding them up.
- **A cook (pod)**: its name, state and uptime, cold-start progress or crash reason and restart countdown, its
  threads (cooking / waiting / leaked / free), GC freezes, and the orders it is holding. A cross cook says why: the
  call that last failed on them (and how), or the station they've been stuck waiting on; a swamped or panicking one,
  how full the queue is.
- **A thread dot**: the order on it, what it's doing, which downstream calls it is blocked on, and when its caller gives up.
- **A ticket on the rail**: its place in the queue, how long it has waited, and whether the caller is still waiting.
  An orange stream ticket shows the message, its delivery count, when its ack is due, whether an earlier delivery is
  still cooking (a duplicate in the making), and the **stream contract** of publisher, broker and consumer: kept until
  acked, redelivered after the ack wait, dead-lettered after N tries, at most N in flight, and consumers must be idempotent.
- **A label on the map (G)**: what kind of dependency it is, what breaks when the other end fails, and how it is doing now.
- **A customer holding a number**: the 202, how long until they give up, and each of their stream messages (waiting, being made, acked, dead-lettered).
- **A station**: what it is for, in plain words, then its RPC, pods and autoscaling, latency profile, last-10 s
  stats, circuit breaker, active failure mode (technical and kitchen explanation), and its closest collaborators:
  who calls it and with what (`<- ORDER-SERVICE (TICKET RAIL): CHARGE`), and whom it calls (`-> BANK-API (THE BANK): POST /AUTHORIZATIONS`).
- **A floor-crew server**: free, switching roles, helping out at a station (and how much slower), or which chore they're on.
- **A dirty table or stall**: what was left there, and what became of its chore event (on the board, being cleaned by which server, or lost and why).
- **A stall**: the serverless instance in it (cold start, occupant, time until it goes dark), or why it is dark.
- **An order on the pickup shelf**: whose it is and how long it has been waiting.
- **DLQ n on a station**: the dead letters on its streams, newest first: order, dish, the last error, and what became of the customer (still waiting, got the rest and a refund, failed, refund lost). X redrives them.

**Enter** steps the world forward 100 ms at a time; **Space** resumes.

## Enterprise log viewer

Press **E** and the restaurant is replaced by what the operations team sees: the log. Every simulation event is
written up the way a typical enterprise Java shop logs it: Spring Boot style lines (timestamp, level, pod, a thread
name truncated from the left, an abbreviated logger, the message and the trace id), at every layer, several times.
A failing call is logged with a full stack trace by the service that failed, and again by its caller, which got it
as a `StatusRuntimeException` (log and rethrow). On top of that: request headers at TRACE, Hibernate SQL and bind
parameters for `inventory-db`, HikariCP pool stats, access-log lines with the HTTP status the customer saw, JetStream
pulls, acks, NAKs and redeliveries, Spring Boot startup banners for new pods, kubelet events, health probes from
every pod every few seconds, alerts with runbook links, and incident-specific lines (GC pauses, connection-leak
detection, expired certificates, DNS timeouts, disk pressure that is mostly DEBUG logs). The title bar keeps count
of lines per second, KB per second and the monthly bill for ingesting it all.

The selected station's lines are highlighted. Shift+E raises the lowest level shown (WARN+ is where the stack traces
are); the wheel, PgUp/PgDn and Home scroll back (the viewer stops following), End follows the tail again.

Under the log are the **dead-letter queues**: how many messages are in each one now, then the latest dead letters
with their order, dish, delivery count, last error, and what became of the customer. Nothing retries a dead letter
on its own: X (Shift+X for all) redrives them, and the log says so, with a warning for each one whose order is
already over. Every 30 s the FinOps bot posts the bill and the monthly forecast, and nags about pods idling at a
few percent CPU.

## Schema mode

Press **S** to see the structure of the messages that fly between stations. The lobby turns into a
schema inspector for the selected station (change station with ←/→ or a click). It shows:

- the transport and RPC (`gRPC lilburg.kitchen.v1.Grill / CookPatty`, the gateway's public `POST /orders`,
  the database's Postgres wire protocol, the bank's third-party HTTPS API, and so on)
- the request and response messages with field numbers, types, enum values and nested types
- the `Status` message that comes back on failure, and the `Envelope` metadata every call carries
  (trace and span ids, deadline, attempt number, idempotency key)
- who calls the station and what it calls
- the **last exchange on the wire**: a sample of the request and response (or error `Status`) for the most
  recent real call, with envelope values taken from the simulation. The order id stays the same across every
  service that one customer's order touches, and the attempt counter goes up on retries.

In the kitchen, items flying to or from the selected station are labelled with their message type:
cyan for requests, green for responses, red for `STATUS <code>`. Other traffic is dimmed, and the selected
station's links in the call graph are drawn.

The contracts are declared next to the topology in `Scenarios.kt` (`object Contracts`). To print them as a `.proto` file:

```bash
./gradlew -q :sim:run --args="--schema"
```

## Command line

Visualizer options (pass with `--args="..."`): `--play` (skip the title screen), `--rps N` (initial load, default 2), `--speed 0..7`, `--trace`,
`--incident grill-service:CRASHLOOP` (repeatable, any failure mode below), `--chaos`, `--rate-limit`, `--graph`, `--schema`,
`--logs` (open the log viewer), `--log-level WARN`, `--idempotent`, `--deadlines`, `--bulkheads`,
`--press 14:NUM_0,15:X` (screenshots: press keys at given seconds, by libGDX key name; `SHIFT+X` for Shift),
`--failures` (open the failure menu), `--paused` (start in inspection mode), `--select grill-service`, `--seed N`,
`--screenshot out.png --after 5` (a 1920×1080 PNG; with `--mouse X,Y` to hover a point in the 640×360 virtual screen, or `--mouse flight` / `angry` / `cross` to hover a message in the air, an angry customer or a cross cook),
`--record DIR --fps 15 --from 12 --after 28` (every frame from 12 s to 28 s of game time as PNGs, at a steady 15 frames per second of
game time however slowly they render: for animations like [`docs/animation.webp`](docs/animation.webp), recorded at `--speed 7`).

The game always runs fullscreen at 1920×1080 (the desktop's own mode if the monitor has no 1080p mode). That is exactly
3× the 640×360 pixel art, so the sprites stay blocky while all the text is drawn at full screen resolution.

Headless example: what happens when the bank is throttled while retries are on?

```bash
./gradlew -q :sim:run --args="--seconds 90 --incident bank-api:THROTTLED@30 --log"
./gradlew -q :sim:run --args="--seconds 90 --incident bank-api:THROTTLED@30 --no-retries"
```

The report ends with a table per durable stream: published, acked, lag, redeliveries, ack timeouts, duplicates
(`n/nd` = how many an idempotent consumer deduplicated), dead letters and refusals. For example, a throttled fryer
misses its ack deadline and fries get made twice:

```bash
./gradlew -q :sim:run --args="--seconds 60 --incident fryer-service:THROTTLED@20"
./gradlew -q :sim:run --args="--seconds 60 --incident fryer-service:THROTTLED@20 --idempotent"
```

## Simulation model (`sim/`)

The engine is pure Kotlin with no graphics dependency, so it can run headless, in tests, or under the visualizer:

- **Discrete-event scheduler** with simulated milliseconds. The visualizer advances it every frame by `frameTime × speed`.
- **Walk-in time** (`SimConfig.walkInMs`, default 0): a customer comes through the door (rate limiter) and reaches the ingress that long afterwards. Headless runs go straight in.
- **Services** have N pods × M worker slots, a bounded FIFO queue (`503` when it's full), log-normal latency (median/p99), and a base error rate.
- **Thread-per-request semantics.** A worker holds its slot while it waits for downstream calls, so slowness propagates upstream the way it does in real systems.
- **Calls** have per-call timeouts (`504`), retries with exponential backoff and jitter, optional calls (graceful degradation), parallel fan-out and cache-aside lookups.
  A station does its own work and then makes its calls, unless it `fetchesFirst` (a cook fetching the ingredients, then cooking them).
- **Caches** (`ServiceSpec.cache = CacheSpec(capacity, ttlMs)`, `cacheAside(cache, timeoutMs, refill) { onMiss }`) hold
  real stock. A lookup takes the oldest item (`Outcome.MISS` when there is none); only the miss path refills it, `refill`
  more than the caller needs (`Call.refill`), as much as fits. Items expire after `ttlMs`, and a crashed instance loses
  its share. `Service.stock`, `cacheHits`, `cacheMisses`, `expired`, `binned`, `lost`; `SimListener.onCacheStocked`,
  `onCacheExpired`, `onCacheLost`.
- **Events**: `publish(service, fraction, delayMs, whenServed)` sends a fire-and-forget job (at-most-once, like NATS core). The caller never waits and never hears back; if the consumer refuses it or crashes, it is lost. `whenServed` sends it only once the customer has been served.
- **Durable streams** (`stream(name, consumer, maxInFlight, ackWaitMs, maxDeliver, maxBacklog) { then... }`), in the style of NATS JetStream with a pull consumer: messages wait on the stream until the consumer has a free worker (synchronous callers in its queue go first). Each delivery must be acked, which happens when its work succeeds. A failure is redelivered after a short pause; no ack within `ackWaitMs` is redelivered while the first delivery keeps going, so both may finish (a duplicate). After `maxDeliver` tries a message goes to the dead-letter queue. `maxInFlight` caps concurrent deliveries however many pods there are, and a full stream refuses the publish. A consumer that loses its connection (power, DNS, certificate) stops pulling and the backlog waits. With `idempotentConsumers`, duplicates have no side effects. The autoscaler counts consumer lag as load, like KEDA.
- **Asynchronous orders** (`asyncOrder(join, compensate) { leg(stream); leg(stream, optional = true) }`): publish one message per dish and answer at once. The customer gets `202` and waits up to the endpoint's `patienceMs`. When every dish is acked, the order goes on the `join` stream (an aggregator); once that is processed, the customer is served (`203` if an optional dish was dead-lettered). With `SimConfig.partialOrders` (default on) the aggregator also has a completion strategy: when every dish is settled but a required one was dead-lettered, or when 75% of the customer's patience (`PARTIAL_AT`) is used and at least one dish is ready, the order goes out with what there is. Dishes still in progress are cancelled (their work is wasted), the customer gets `206 Partial order`, and a refund goes out. Without it, a required dish dead-lettered fails the order (`500`) and a slow kitchen leaves the customer waiting until they give up (`504`). A failed or abandoned paid order publishes a refund on the `compensate` stream (a saga's compensating action).
- **Serverless services** (`serverless = true`): no pods at rest. A call that finds no free instance starts one (cold start) up to the concurrency limit, and idle instances are removed after `idleTimeoutMs`.
- **A shared crew** (`crew = CrewSpec(size)`): generalist workers that belong to no service. Every 500 ms a dispatcher first sends free ones to the chores (services with `crewOnly = true`, which have no pods of their own): a worker per waiting job, and nothing pulls them off. Only when no chore is waiting does it send them to the ingress, if its queue keeps building (a queue of 2+ that it can't drain), up to 2, where each works as an extra pod after a short role switch and at reduced speed; a new chore calls them back. The kitchen and the back end get no crew help: they scale on their own (or by hand).
- **Contracts** (`Api.callerDuties` / `calleeDuties`) and a plain-words `purpose` per service feed the hover texts; `Topology.links` lists every caller → callee edge (call, optional, cache, on-miss, event, stream).
- **Circuit breakers** are count-based, in the style of Resilience4j (closed → open → half-open probes), one per called service: a breaker trips on every call to that service, whatever the order was.
- **Bulkheads** (`call(..., bulkhead = n)` with `bulkheadsEnabled`): semaphore-style, per calling pod. At most `n` of a pod's threads wait on that call at once; one more fails fast with `503 Bulkhead full` (an optional call degrades instead), counted on the caller (`bulkheadRejections`), not on the callee's breaker. Only calls that some orders need and others don't get one: a bulkhead on a station every order needs saves nothing, and its fast failures just trip the breaker upstream.
- **Pricing** (`Topology.pricing`, `ServiceSpec.costFactor`): pods per hour while they exist, serverless instances per
  hour while they boot or work, the crew per hour, third-party calls per call; and the prices customers pay
  (`Pricing.pays`) and the voucher an angry one gets. `Simulation.sales`, `vouchers`, `bill` and `billPerHour`
  (the rate right now); `revenue`, `profit`, and `revenuePerHour`, `costsPerHour`, `profitPerHour` (averaged over the
  last simulated minute, `AVERAGE_WINDOW_MS`). `score` is points earned minus the bill in cents.
- **Idempotency store** (`Topology.dedupeStore`): with `idempotentConsumers`, every stream delivery first calls the
  store (`Call.dedupe`) to check and record its message id. If that call fails, the delivery fails.
- **Deadline-aware shedding**: with `deadlinePropagation`, a synchronous call is refused (`504 Deadline too short`)
  when the deadline that propagates down the chain (`Simulation.deadlineOf`) leaves less time than the station's
  recent work time (`Service.workEstimateMs`, a moving average that drifts back to the configured median when there
  is nothing new to go by). `shedInVain` counts the ones a what-if roll says would have made it.
- **Redrive** (`Simulation.redrive(service)` / `redrive(stream)`): puts a dead-letter queue back on its stream with a
  fresh delivery count; see the X key above for what happens to each kind of message.
- **Autoscaler**, HPA-style: target utilisation on CPU plus queue depth, cold starts, and a scale-down cooldown. It scales up on the last second's load at once, but down only when the load smoothed over about ten seconds agrees (a scale-down stabilization window), so a lull doesn't send a cook home just before the next rush.
- **Pod lifecycle:** starting → ready → draining → gone, plus crashes with restart delay.
- **Nine failure modes** (see above) and a chaos monkey, an ingress token-bucket rate limiter, deadline propagation, and an error budget.

The topology is described with a small DSL in `sim/src/main/kotlin/lilburg/sim/Scenarios.kt`. Edit
it to model your own architecture. The visualizer lays out up to 12 services (a 4×3 kitchen, in the
order they're declared) plus the gateway; a `HOUSEKEEPING` and a `RESTROOM` station go in the lobby. A
service's `nickname` is shown as its burger-joint caption.

## Text

The art is pixels, but the writing isn't: tooltips, help, the ticker and the schema inspector are long reads, so
text is rendered at screen resolution in fonts meant for reading. They are picked to look like a late-90s console
menu rather than a spreadsheet:

- **M+ Rounded 1c** (Medium and ExtraBold) for everything you read: soft, rounded, very legible at 19 px.
- **Lilita One** for station names, the HUD, headings and the title screen: chunky and cartoonish.
- **DejaVu Sans Mono** for code: message payloads and schemas.

Text is in sentence case, tooltips are word-wrapped at about 75 characters with padding and 25 px lines, and keys
are shown as little button prompts. Only the giant title sign still uses the original pixel font. The fonts are
bundled in `app/src/main/resources/fonts/` with their licences (SIL OFL 1.1 for M+ Rounded and Lilita One, the
Bitstream Vera licence for DejaVu). M+ Rounded is subset to Latin characters to keep the jar small.

## Project layout

```
sim/   simulation engine, scenario DSL, headless CLI, tests
docs/  animation.webp, the 16-second disaster at the top of this page
app/   libGDX visualizer
  gfx/Art.kt        hand-made ASCII pixel art (all original)
  gfx/Folks.kt      the customers, cooks and floor crew: layered bodies, poses, faces, hair and hats (and role gear)
  gfx/Fonts.kt      5x7 and 3x5 bitmap fonts (the title sign)
  gfx/CrispText.kt  TrueType fonts rasterised at screen resolution into glyph textures
  gfx/Gfx.kt        runtime texture atlas + drawing helpers (text, key-cap prompts)
  KitchenScene.kt   maps simulation state/events to sprites, HUD, overlays
  EnterpriseLog.kt  the simulation as enterprise log lines, and the log viewer (E) with the dead-letter queues
  LilBurgGame.kt    640x360 virtual screen drawn into a 1920x1080 framebuffer, title screen, input
```

## License

[MIT](LICENSE). The bundled fonts in `app/src/main/resources/fonts/` keep their own licences, included next to them
(SIL OFL 1.1 for M+ Rounded 1c and Lilita One, the Bitstream Vera licence for DejaVu Sans Mono).
