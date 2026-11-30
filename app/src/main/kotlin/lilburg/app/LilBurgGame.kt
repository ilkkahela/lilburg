package lilburg.app

import com.badlogic.gdx.ApplicationAdapter
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Input.Keys
import com.badlogic.gdx.InputAdapter
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.PixmapIO
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.graphics.glutils.FrameBuffer
import com.badlogic.gdx.math.Matrix4
import lilburg.app.gfx.Arms
import lilburg.app.gfx.Atlas
import lilburg.app.gfx.CrispFonts
import lilburg.app.gfx.Face
import lilburg.app.gfx.Folks
import lilburg.app.gfx.Font
import lilburg.app.gfx.Gfx
import lilburg.app.gfx.Legs
import lilburg.app.gfx.Look
import lilburg.app.gfx.Pal
import lilburg.app.gfx.Sprites
import lilburg.sim.Incident
import lilburg.sim.SimConfig
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** Options mostly useful for demos and automated screenshots. */
data class LaunchOptions(
    val skipTitle: Boolean = false,
    val screenshot: String? = null,
    val screenshotAfterSec: Float = 5f,
    val speedIndex: Int? = null,
    val rps: Double? = null,
    val incidents: List<Pair<String, Incident>> = emptyList(),
    val help: Boolean = false,
    val graph: Boolean = false,
    val schema: Boolean = false,
    val logs: Boolean = false,
    val logLevel: LogLevel? = null,
    val select: String? = null,
    val paused: Boolean = false,
    val failureMenu: Boolean = false,
    val mouse: Pair<Float, Float>? = null,
    val chaos: Boolean = false,
    val rateLimit: Boolean = false,
    val seed: Long? = null,
    val trace: Boolean = false,
    /** (Screenshots) keep the mouse on something that moves: "flight", "angry" (a customer) or "cross" (a cook). */
    val mouseOn: String? = null,
    val idempotent: Boolean = false,
    val bulkheads: Boolean = false,
    val deadlines: Boolean = false,
    /** (Screenshots) key presses to make at given seconds into the run: (seconds, libGDX key name, shift). */
    val presses: List<Triple<Float, String, Boolean>> = emptyList(),
    /**
     * Record an animation: every frame, from [recordFromSec] until [screenshotAfterSec], is written to this directory
     * as frame_00000.png, frame_00001.png... Time runs [recordFps] frames a second, however long a frame takes to draw.
     */
    val recordDir: String? = null,
    val recordFps: Int = 15,
    val recordFromSec: Float = 0f,
) {
    /** A scripted run (a screenshot or a recording): fixed time steps, no hi-score. */
    val scripted: Boolean get() = screenshot != null || recordDir != null
}

private const val STEP = 1f / 60f

/** Bumped when the scoring changes, so an old hi-score from different prices doesn't stand forever. */
private const val HI_SCORE_KEY = "hiscore.v2"

/** Remembers the title-screen parade's looks so they aren't rebuilt every frame. */
private object parade {
    private val cache = HashMap<String, Look>()
    fun customer(seed: Int) = cache.getOrPut("c$seed") { Folks.customer(seed) }
    fun cook(kind: String, seed: Int) = cache.getOrPut("$kind$seed") { Folks.cook(kind, seed) }
}

class LilBurgGame(private val opts: LaunchOptions = LaunchOptions()) : ApplicationAdapter() {
    private lateinit var batch: SpriteBatch
    private lateinit var atlas: Atlas
    private lateinit var gfx: Gfx
    private lateinit var fbo: FrameBuffer
    private val virtualProjection = Matrix4().setToOrtho2D(0f, 0f, VW.toFloat(), VH.toFloat())
    private val screenProjection = Matrix4()

    private var scene: KitchenScene? = null
    private var onTitle = true
    private var time = 0f
    private var elapsed = 0f
    private var hiScore = 0L
    private var pausedOnce = false
    private var virtualClock = 0f
    private var flightMouse: Pair<Float, Float>? = null

    // letterbox
    private var ox = 0f
    private var oy = 0f
    private var scale = 1f

    /** The frame is drawn at this multiple of 640x360 (the screen's own resolution at 1080p), then fitted to the window. */
    private var renderScale = 0

    override fun create() {
        batch = SpriteBatch()
        atlas = Sprites.build()
        gfx = Gfx(batch, atlas)
        renderTarget(1)
        hiScore = prefs().getLong(HI_SCORE_KEY, 0L)
        Gdx.input.inputProcessor = input
        if (opts.skipTitle) startShift()
        resize(Gdx.graphics.width, Gdx.graphics.height)
    }

    private fun prefs() = Gdx.app.getPreferences("lilburg")

    private fun saveHiScore() {
        if (opts.scripted) return // scripted runs don't count
        val s = scene ?: return
        if (s.hiScore > hiScore) {
            hiScore = s.hiScore
            prefs().putLong(HI_SCORE_KEY, hiScore).flush()
        }
    }

    private fun startShift() {
        saveHiScore()
        val cfg = SimConfig()
        opts.rps?.let { cfg.baseRps = it }
        cfg.chaosMonkey = opts.chaos
        cfg.idempotentConsumers = opts.idempotent
        cfg.bulkheadsEnabled = opts.bulkheads
        cfg.deadlinePropagation = opts.deadlines
        cfg.rateLimiterEnabled = opts.rateLimit
        val s = KitchenScene(cfg, opts.seed ?: System.nanoTime())
        s.hiScore = hiScore
        opts.speedIndex?.let { s.speedIndex = it.coerceIn(0, s.speeds.size - 1) }
        for ((name, kind) in opts.incidents) s.sim.setIncident(s.sim.service(name), kind)
        if (opts.chaos) s.sim.armChaosMonkey()
        s.showHelp = opts.help
        s.traceMode = opts.trace
        s.showGraph = opts.graph
        s.schemaMode = opts.schema
        s.logMode = opts.logs
        opts.logLevel?.let { s.log.minLevel = it }
        s.failureMenu = opts.failureMenu
        opts.select?.let { name -> s.selected = s.views.indexOfFirst { it.service.name == name } }
        s.sim.log(lilburg.sim.Severity.GOOD, "Shift started. Keep the customers happy and the pager quiet!")
        scene = s
        onTitle = false
    }

    /**
     * Renders at [s] times the virtual resolution: sprites stay blocky (nearest-neighbour), while text gets
     * real screen pixels to work with.
     */
    private fun renderTarget(s: Int) {
        if (s == renderScale) return
        if (renderScale > 0) fbo.dispose()
        renderScale = s
        fbo = FrameBuffer(Pixmap.Format.RGBA8888, VW * s, VH * s, false)
        gfx.crisp?.dispose()
        gfx.crisp = if (s >= 2) CrispFonts(s) else null
    }

    override fun resize(width: Int, height: Int) {
        val bw = Gdx.graphics.backBufferWidth.toFloat()
        val bh = Gdx.graphics.backBufferHeight.toFloat()
        val fit = min(bw / VW, bh / VH)
        scale = if (fit >= 1f) floor(fit) else fit
        // Prefer integer scaling for crisp pixels unless it wastes too much of the window.
        if (fit >= 1f && fit - scale > 0.5f) scale = fit
        ox = floor((bw - VW * scale) / 2)
        oy = floor((bh - VH * scale) / 2)
        screenProjection.setToOrtho2D(0f, 0f, bw, bh)
        renderTarget(ceil(scale - 0.01f).toInt().coerceIn(1, 8))
        val exact = scale == renderScale.toFloat()
        val filter = if (exact) Texture.TextureFilter.Nearest else Texture.TextureFilter.Linear
        fbo.colorBufferTexture.setFilter(filter, filter)
        if (opts.scripted) Gdx.app.log("lilburg", "screen ${bw.toInt()}x${bh.toInt()} fullscreen=${Gdx.graphics.isFullscreen} scale $scale")
    }

    override fun render() {
        val dt = min(Gdx.graphics.deltaTime, 0.1f)
        time += dt
        elapsed += Gdx.graphics.deltaTime // wall clock (frames may be throttled when the window is hidden)
        turnHeldLoadDial(Gdx.graphics.deltaTime)
        scene?.takeIf { !onTitle }?.let { s ->
            if (opts.mouseOn != null && !s.paused) flightMouse = s.mouseAnchor(opts.mouseOn) ?: flightMouse
            val (mx, my) = flightMouse ?: opts.mouse ?: toVirtual(Gdx.input.x, Gdx.input.y)
            s.mouseX = mx
            s.mouseY = my
            // --paused: freeze right away, or (when taking a screenshot) just before the shot
            if (!opts.scripted) {
                if (opts.paused && !pausedOnce) {
                    s.paused = true
                    pausedOnce = true
                }
                s.update(dt)
            } else {
                // Screenshot runs catch up in fixed steps, so the result doesn't depend on the frame rate
                // (a hidden window may only get a frame or two per second).
                // a recording takes one frame's worth of steps per frame, whatever the wall clock says
                var steps = if (opts.recordDir != null) 60 / opts.recordFps else ((elapsed - virtualClock) / STEP).toInt()
                while (steps-- > 0) {
                    while (pressed < opts.presses.size && opts.presses[pressed].first <= virtualClock) {
                        val (_, key, withShift) = opts.presses[pressed++]
                        scriptedShift = withShift
                        input.keyDown(Keys::class.java.getField(key).getInt(null)) // a Keys constant: NUM_0, X, SPACE...
                        scriptedShift = false
                    }
                    if (opts.paused && !pausedOnce && virtualClock >= opts.screenshotAfterSec - 0.4f) {
                        s.paused = true
                        pausedOnce = true
                        // aim at where things stopped, not where they were when this frame began
                        opts.mouseOn?.let { on -> s.mouseAnchor(on) }?.let { (ax, ay) ->
                            flightMouse = ax to ay
                            s.mouseX = ax
                            s.mouseY = ay
                        }
                    }
                    s.update(STEP)
                    virtualClock += STEP
                }
            }
        }

        fbo.begin()
        Gdx.gl.glClearColor(0f, 0f, 0f, 1f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)
        batch.projectionMatrix = virtualProjection
        batch.begin()
        val s = scene
        if (onTitle || s == null) drawTitle() else s.draw(gfx)
        batch.end()
        opts.recordDir?.let { dir ->
            if (virtualClock >= opts.recordFromSec) writeScreenshot("$dir/frame_%05d.png".format(recordedFrames++), quiet = true)
            if (virtualClock >= opts.screenshotAfterSec) {
                Gdx.app.log("lilburg", "$recordedFrames frames written to $dir")
                fbo.end()
                Gdx.app.exit()
                return
            }
        }
        val shot = opts.screenshot
        if (shot != null && elapsed >= opts.screenshotAfterSec) {
            writeScreenshot(shot)
            fbo.end()
            Gdx.app.exit()
            return
        }
        fbo.end()

        Gdx.gl.glClearColor(0f, 0f, 0f, 1f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)
        batch.projectionMatrix = screenProjection
        batch.begin()
        batch.setColor(1f, 1f, 1f, 1f)
        batch.draw(fbo.colorBufferTexture, ox, oy, VW * scale, VH * scale, 0, 0, VW * renderScale, VH * renderScale, false, true)
        batch.end()
    }

    private var recordedFrames = 0

    private fun writeScreenshot(path: String, quiet: Boolean = false) {
        // the frame as rendered (at least 2x, so the pixel art stays readable)
        val w = VW * renderScale
        val h = VH * renderScale
        val raw = Pixmap.createFromFrameBuffer(0, 0, w, h)
        val k = if (renderScale == 1) 2 else 1
        val out = Pixmap(w * k, h * k, Pixmap.Format.RGBA8888)
        out.blending = Pixmap.Blending.None
        for (y in 0 until h) for (x in 0 until w) {
            val c = raw.getPixel(x, h - 1 - y) or 0xff
            if (k == 1) {
                out.drawPixel(x, y, c)
            } else {
                out.setColor(c)
                out.fillRectangle(x * k, y * k, k, k)
            }
        }
        PixmapIO.writePNG(Gdx.files.absolute(path), out)
        raw.dispose()
        out.dispose()
        if (!quiet) Gdx.app.log("lilburg", "screenshot written to $path")
    }

    private fun blink(hz: Float) = ((time * hz).toInt() % 2) == 0

    private fun drawTitle() {
        val g = gfx
        g.rect(0, 0, VW, VH, Pal.NIGHT)
        // starfield-ish city lights
        for (i in 0 until 60) {
            val x = (i * 97 % VW).toFloat()
            val y = (120 + (i * 53 % 230)).toFloat()
            if (((time * 2 + i).toInt() % 7) != 0) g.rect(x, y, 1f, 1f, if (i % 3 == 0) Pal.LAVENDER else Pal.GREY)
        }
        // sign
        val bounce = sin(time * 3f) * 3
        g.textCentered("Lil'Burg", VW / 2f, 238f + bounce, Pal.YELLOW, scale = 7, shadow = Pal.RED)
        g.sprite("burger", VW / 2f - 13.5f, 290f + bounce, scale = 3f)
        g.textCentered("Enterprise Microservice Simulator", VW / 2f, 210f, Pal.CYAN, scale = 2, shadow = Pal.NAVY)
        g.textCentered("Now serving: 10 microservices, 1 monolithic appetite", VW / 2f, 196f, Pal.LAVENDER, Font.BOLD)

        // street with a parade of customers and cooks
        g.rect(0, 60, VW, 2, Pal.MAROON)
        g.rect(0, 0, VW, 60, Pal.TILE_B)
        for (i in 0 until 14) {
            val x = ((time * 40 + i * 52) % (VW + 40)) - 20
            val stride = ((time * 8 + i).toInt() % 2) == 0
            val look = if (i % 5 == 4) parade.cook("chef", i) else parade.customer(i * 7 + 3)
            val angry = i % 7 == 6
            Folks.draw(
                g, look, if (stride) Legs.STRIDE else Legs.PASS,
                if (angry) (if (stride) Arms.FIST_A else Arms.FIST_B) else if (stride) Arms.SWING_A else Arms.SWING_B,
                if (angry) Face.ANGRY else Face.HAPPY, x, 64f + if (stride) 0f else 1f,
                headDy = if (stride) 0 else 1, skin = if (angry) Pal.RED else look.skin,
            )
            if (i % 4 == 1) g.sprite("bag", x + 3, 64f + maxOf(0f, look.build.neck - 12f))
        }

        if (blink(1.6f)) g.textCentered("Press Enter to start your shift", VW / 2f, 168f, Pal.WHITE, scale = 2, shadow = Pal.MAROON)
        g.textCentered("Hi-score %06d".format(hiScore), VW / 2f, 152f, Pal.YELLOW)
        // the keys a first shift needs, in a left-aligned column under the title
        val column = STARTER_KEYS.maxOf { (k, l) -> g.keyHintWidth(k, l) }
        var ky = 136f
        for ((k, l) in STARTER_KEYS) {
            g.keyHint(k, l, VW / 2f - column / 2f, ky, Pal.WHITE)
            ky -= 11f
        }
        val hints = listOf(listOf("Enter") to "Start", listOf("F1") to "Help (in game)", listOf("Esc") to "Quit")
        val total = hints.sumOf { (k, l) -> g.keyHintWidth(k, l).toDouble() + 12.0 }.toFloat() - 12f
        var hx = VW / 2f - total / 2f
        for ((k, l) in hints) hx = g.keyHint(k, l, hx, 98f, Pal.LIGHT) + 12f
        g.textCentered("© 2026 Lil'Burg Holdings. All orders are eventually consistent.", VW / 2f, 30f, Pal.GREY, Font.SMALL)
        g.textCentered("Powered by Kotlin + libGDX", VW / 2f, 20f, Pal.GREY, Font.SMALL)
        if (blink(0.8f)) g.text("Insert coin", 8f, 348f, Pal.RED, Font.BOLD)
        g.text("Credit 99", VW - 8f - g.measure("Credit 99", Font.BOLD), 348f, Pal.LIGHT, Font.BOLD)
    }

    /** Window coordinates (top-left origin, logical pixels) to virtual pixels. */
    private fun toVirtual(screenX: Int, screenY: Int): Pair<Float, Float> {
        val bx = screenX * Gdx.graphics.backBufferWidth.toFloat() / Gdx.graphics.width
        val by = (Gdx.graphics.height - screenY) * Gdx.graphics.backBufferHeight.toFloat() / Gdx.graphics.height
        return (bx - ox) / scale to (by - oy) / scale
    }

    private fun shift() = scriptedShift || Gdx.input.isKeyPressed(Keys.SHIFT_LEFT) || Gdx.input.isKeyPressed(Keys.SHIFT_RIGHT)

    /** The + or − key being held down (-1: none): after a short pause the load dial keeps turning, a notch at a time. */
    private var heldLoadKey = -1
    private var heldFor = 0f
    private var nextNotch = 0f

    private fun isLoadUp(keycode: Int) = keycode == Keys.PLUS || keycode == Keys.EQUALS || keycode == Keys.NUMPAD_ADD
    private fun isLoadDown(keycode: Int) = keycode == Keys.MINUS || keycode == Keys.NUMPAD_SUBTRACT

    private fun holdLoadKey(keycode: Int) {
        heldLoadKey = keycode
        heldFor = 0f
        nextNotch = 0.35f
    }

    private fun turnHeldLoadDial(dt: Float) {
        if (heldLoadKey < 0) return
        val s = scene
        // released (or a scripted press, which never was down)
        if (s == null || onTitle || !Gdx.input.isKeyPressed(Keys.ANY_KEY)) {
            heldLoadKey = -1
            return
        }
        heldFor += dt
        while (heldFor >= nextNotch) {
            if (isLoadUp(heldLoadKey)) s.loadUp() else s.loadDown()
            nextNotch += if (heldFor > 2f) 0.04f else 0.1f // ten a second, then faster
        }
    }
    private var scriptedShift = false
    private var pressed = 0
    private val input = Input()

    private fun digit(keycode: Int): Int = when (keycode) {
        in Keys.NUM_0..Keys.NUM_9 -> keycode - Keys.NUM_0
        in Keys.NUMPAD_0..Keys.NUMPAD_9 -> keycode - Keys.NUMPAD_0
        else -> -1
    }

    private inner class Input : InputAdapter() {
        override fun keyDown(keycode: Int): Boolean {
            // Esc quits, whatever is on screen
            if (keycode == Keys.ESCAPE) {
                saveHiScore()
                Gdx.app.exit()
                return true
            }
            val s = scene
            if (onTitle || s == null) {
                if (keycode == Keys.ENTER || keycode == Keys.SPACE || keycode == Keys.NUMPAD_ENTER) startShift()
                return true
            }
            s.dismissIntro()
            val d = digit(keycode)
            if (d == 0) {
                s.clearIncident(everywhere = shift())
                return true
            }
            if (d in 1..9) {
                s.applyFailure(d - 1, everywhere = shift())
                return true
            }
            when (keycode) {
                Keys.H, Keys.F1 -> s.showHelp = !s.showHelp
                Keys.SPACE, Keys.P -> s.paused = !s.paused
                Keys.ENTER, Keys.NUMPAD_ENTER -> s.step()
                Keys.LEFT, Keys.TAB -> s.selectNext(if (keycode == Keys.TAB) 1 else -1)
                Keys.RIGHT -> s.selectNext(1)
                Keys.UP, Keys.RIGHT_BRACKET -> s.scaleUp()
                Keys.DOWN, Keys.LEFT_BRACKET -> s.scaleDown()
                Keys.F -> {
                    s.failureMenu = !s.failureMenu
                    if (s.failureMenu) s.showHelp = false
                }
                Keys.Z -> s.toggleIncident(Incident.THROTTLED)
                Keys.S -> {
                    s.schemaMode = !s.schemaMode
                    if (s.schemaMode) {
                        s.showHelp = false
                        s.logMode = false
                    }
                }
                Keys.E -> if (shift()) {
                    s.log.cycleLevel()
                    s.logMode = true
                } else {
                    s.logMode = !s.logMode
                    if (s.logMode) {
                        s.showHelp = false
                        s.schemaMode = false
                    }
                }
                Keys.PAGE_UP -> if (s.logMode) s.log.page(down = false) else return false
                Keys.PAGE_DOWN -> if (s.logMode) s.log.page(down = true) else return false
                Keys.END -> if (s.logMode) s.log.follow() else return false
                Keys.HOME -> if (s.logMode) s.log.oldest() else return false
                Keys.J -> s.toggle("Partial orders", { s.config.partialOrders }) { s.config.partialOrders = it }
                Keys.X -> s.redrive(everywhere = shift())
                Keys.B -> s.toggleIncident(Incident.BAD_DEPLOY)
                Keys.K -> s.killPod()
                Keys.PLUS, Keys.EQUALS, Keys.NUMPAD_ADD -> {
                    s.loadUp()
                    holdLoadKey(keycode)
                }
                Keys.MINUS, Keys.NUMPAD_SUBTRACT -> {
                    s.loadDown()
                    holdLoadKey(keycode)
                }
                Keys.T -> s.toggleTrace()
                Keys.U -> s.sim.touristBus()
                Keys.W -> s.toggle("Floor crew opening tills", { s.config.crewHelps }) { s.config.crewHelps = it }
                Keys.I -> s.toggle("Idempotent stream consumers", { s.config.idempotentConsumers }, "every delivery checks the inventory-db") {
                    s.config.idempotentConsumers = it
                }
                Keys.Q -> s.toggle(
                    "Bulkheads",
                    { s.config.bulkheadsEnabled },
                    "past the limit a call fails at once, even when the station would have answered in time",
                ) { s.config.bulkheadsEnabled = it }
                Keys.G -> s.showGraph = !s.showGraph
                Keys.N -> startShift()
                Keys.COMMA -> s.speedIndex = (s.speedIndex - 1).coerceAtLeast(0)
                Keys.PERIOD -> s.speedIndex = (s.speedIndex + 1).coerceAtMost(s.speeds.size - 1)
                Keys.R -> s.toggle("Retries", { s.config.retriesEnabled }) { s.config.retriesEnabled = it }
                Keys.C -> s.toggle("Circuit breakers", { s.config.circuitBreakersEnabled }) {
                    s.config.circuitBreakersEnabled = it
                    if (!it) s.sim.resetBreakers()
                }
                Keys.A -> s.toggle("Autoscaler", { s.config.autoscalingEnabled }) { s.config.autoscalingEnabled = it }
                Keys.L -> s.toggle("Rate limiter", { s.config.rateLimiterEnabled }) { s.config.rateLimiterEnabled = it }
                Keys.D -> s.toggle("Deadline propagation", { s.config.deadlinePropagation }, "slow stations refuse calls that might have made it") {
                    s.config.deadlinePropagation = it
                }
                Keys.M -> s.toggle("Chaos monkey", { s.config.chaosMonkey }) {
                    s.config.chaosMonkey = it
                    if (it) s.sim.armChaosMonkey()
                }
                else -> return false
            }
            return true
        }

        override fun scrolled(amountX: Float, amountY: Float): Boolean {
            val s = scene ?: return false
            if (!s.logMode) return false
            // wheel up (negative) goes back in time
            s.log.scroll(-(amountY * 3).toInt().let { if (it == 0) (if (amountY < 0) -1 else 1) else it })
            return true
        }

        override fun keyUp(keycode: Int): Boolean {
            if (keycode == heldLoadKey) heldLoadKey = -1
            return false
        }

        override fun touchDown(screenX: Int, screenY: Int, pointer: Int, button: Int): Boolean {
            val s = scene ?: return false
            if (onTitle) {
                startShift()
                return true
            }
            val (vx, vy) = toVirtual(screenX, screenY)
            s.click(vx, vy, shift())
            return true
        }
    }

    override fun dispose() {
        saveHiScore()
        batch.dispose()
        atlas.dispose()
        fbo.dispose()
    }
}
