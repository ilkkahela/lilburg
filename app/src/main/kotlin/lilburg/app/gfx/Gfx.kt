package lilburg.app.gfx

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.graphics.g2d.TextureRegion
import com.badlogic.gdx.utils.Disposable

/** Packs every sprite and glyph into one texture at start-up, so the whole frame is one batch. */
class Atlas : Disposable {
    private val size = 1024
    private val pixmap = Pixmap(size, size, Pixmap.Format.RGBA8888).apply {
        setColor(0f, 0f, 0f, 0f)
        fill()
    }
    private val rects = HashMap<String, IntArray>()
    private var cx = 1
    private var cy = 1
    private var rowH = 0
    private lateinit var texture: Texture
    private val regions = HashMap<String, TextureRegion>()

    fun add(name: String, rows: List<String>, colors: (Char) -> Color?) {
        val w = rows.maxOf { it.length }
        val h = rows.size
        if (cx + w + 1 > size) {
            cx = 1
            cy += rowH + 1
            rowH = 0
        }
        check(cy + h < size) { "atlas full" }
        for ((y, row) in rows.withIndex()) {
            for ((x, ch) in row.withIndex()) {
                val c = colors(ch) ?: continue
                pixmap.drawPixel(cx + x, cy + y, Color.rgba8888(c))
            }
        }
        rects[name] = intArrayOf(cx, cy, w, h)
        cx += w + 1
        rowH = maxOf(rowH, h)
    }

    fun addArt(name: String, rows: List<String>, subst: Map<Char, Color> = emptyMap()) =
        add(name, rows) { ch -> subst[ch] ?: Pal.chars[ch] }

    fun finish() {
        texture = Texture(pixmap).apply { setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest) }
        pixmap.dispose()
        for ((n, r) in rects) regions[n] = TextureRegion(texture, r[0], r[1], r[2], r[3])
    }

    operator fun get(name: String): TextureRegion = regions[name] ?: error("no sprite $name")
    fun has(name: String) = name in regions

    override fun dispose() = texture.dispose()
}

enum class Font(val glyphs: Map<Char, List<String>>, val w: Int, val h: Int) {
    BIG(Fonts.BIG, 5, 7),
    SMALL(Fonts.SMALL, 3, 5),

    /** Bold body text, for headings inside panels (the pixel fallback is the small font). */
    BOLD(Fonts.SMALL, 3, 5),

    /** Monospace, for code (the pixel fallback is the small font). */
    MONO(Fonts.SMALL, 3, 5),
    ;

    val advance get() = w + 1
}

/** Immediate-mode drawing helpers on top of a SpriteBatch, in virtual-pixel coordinates. */
class Gfx(val batch: SpriteBatch, val atlas: Atlas) {
    private val white = atlas["white"]
    private val tmp = Color()

    init {
        Measure.gfx = this
    }

    /**
     * High-resolution fonts for the current render scale (null when rendering at 1x). Text up to 4 times the normal
     * size uses them; the blocky pixel font remains for the giant arcade sign on the title screen.
     */
    var crisp: CrispFonts? = null

    private fun crispFor(scale: Int): CrispFonts? = crisp?.takeIf { scale <= MAX_CRISP_SCALE }

    fun rect(x: Float, y: Float, w: Float, h: Float, c: Color, alpha: Float = 1f) {
        batch.setColor(c.r, c.g, c.b, c.a * alpha)
        batch.draw(white, x, y, w, h)
    }

    fun rect(x: Int, y: Int, w: Int, h: Int, c: Color, alpha: Float = 1f) =
        rect(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), c, alpha)

    fun frame(x: Int, y: Int, w: Int, h: Int, c: Color, alpha: Float = 1f) {
        rect(x, y, w, 1, c, alpha)
        rect(x, y + h - 1, w, 1, c, alpha)
        rect(x, y, 1, h, c, alpha)
        rect(x + w - 1, y, 1, h, c, alpha)
    }

    /** Draws a sprite with its bottom-left corner at (x, y). Coordinates are snapped to pixels. */
    fun sprite(
        name: String,
        x: Float,
        y: Float,
        flipX: Boolean = false,
        tint: Color = Color.WHITE,
        alpha: Float = 1f,
        rotation: Float = 0f,
        scale: Float = 1f,
        /** Absolute point to rotate around; the sprite's centre when NaN. */
        pivotX: Float = Float.NaN,
        pivotY: Float = Float.NaN,
    ) {
        val r = atlas[name]
        val w = r.regionWidth.toFloat()
        val h = r.regionHeight.toFloat()
        batch.setColor(tint.r, tint.g, tint.b, tint.a * alpha)
        val px = Math.round(x).toFloat()
        val py = Math.round(y).toFloat()
        val ox = if (pivotX.isNaN()) w * scale / 2 else Math.round(pivotX) - px
        val oy = if (pivotY.isNaN()) h * scale / 2 else Math.round(pivotY) - py
        batch.draw(
            r.texture, px, py, ox, oy, w * scale, h * scale, 1f, 1f, rotation,
            r.regionX, r.regionY, r.regionWidth, r.regionHeight, flipX, false,
        )
    }

    fun width(r: String) = atlas[r].regionWidth
    fun height(r: String) = atlas[r].regionHeight

    /** Width of [s] in virtual pixels (fractional for the crisp fonts). */
    fun measure(s: String, font: Font = Font.BIG, scale: Int = 1): Float {
        val cf = crispFor(scale)
        if (cf != null) return cf.of(font, scale).width(s) / cf.scale.toFloat()
        return if (s.isEmpty()) 0f else ((s.length * font.advance - 1) * scale).toFloat()
    }

    fun textWidth(s: String, font: Font = Font.BIG, scale: Int = 1): Int = kotlin.math.ceil(measure(s, font, scale)).toInt()

    /** Draws text with its bottom-left at (x, y). Returns the x after the last glyph. */
    fun text(
        s: String,
        x: Float,
        y: Float,
        c: Color,
        font: Font = Font.BIG,
        scale: Int = 1,
        alpha: Float = 1f,
        shadow: Color? = null,
    ): Float {
        val cf = crispFor(scale)
        if (cf != null) return crispText(cf, s, x, y, c, font, scale, alpha, shadow)
        if (shadow != null) {
            val o = if (scale >= 3) 2 else 1
            text(s, x + o, y - o, shadow, font, scale, alpha)
        }
        var cx = Math.round(x).toFloat()
        val cy = Math.round(y).toFloat()
        val prefix = if (font == Font.BIG) "f5:" else "f3:"
        batch.setColor(c.r, c.g, c.b, c.a * alpha)
        for (ch0 in s) {
            val ch = ch0.uppercaseChar()
            if (ch != ' ') {
                val key = prefix + ch
                if (atlas.has(key)) {
                    val r = atlas[key]
                    batch.draw(
                        r.texture, cx, cy, 0f, 0f, (font.w * scale).toFloat(), (font.h * scale).toFloat(), 1f, 1f, 0f,
                        r.regionX, r.regionY, r.regionWidth, r.regionHeight, false, false,
                    )
                }
            }
            cx += font.advance * scale
        }
        return cx
    }

    /** Text in a crisp font, snapped to screen pixels, with its baseline at y. */
    private fun crispText(cf: CrispFonts, s: String, x: Float, y: Float, c: Color, font: Font, times: Int, alpha: Float, shadow: Color?): Float {
        val f = cf.of(font, times)
        val k = cf.scale.toFloat()
        if (shadow != null) {
            val o = maxOf(1, Math.round(k * 0.6f * times))
            crispRun(f, k, s, Math.round(x * k) + o, Math.round(y * k) - o, shadow, alpha)
        }
        return crispRun(f, k, s, Math.round(x * k), Math.round(y * k), c, alpha) / k
    }

    private fun crispRun(f: CrispFont, k: Float, s: String, px: Int, py: Int, c: Color, alpha: Float): Int {
        batch.setColor(c.r, c.g, c.b, c.a * alpha)
        return f.layout(s, px, py) { r, gx, gy -> batch.draw(r, gx / k, gy / k, r.regionWidth / k, r.regionHeight / k) }
    }

    /**
     * A key drawn as a little rounded button prompt, its label on the text baseline [y]. Returns the x after it.
     */
    fun keyCap(label: String, x: Float, y: Float, bg: Color = Pal.LIGHT, fg: Color = Pal.NAVY, alpha: Float = 1f): Float {
        val tw = measure(label, Font.BOLD)
        val w = keyCapWidth(label)
        val h = 7.6f
        val by = y - 1.8f
        val r = 1f / 3f // one screen pixel at 1080p
        rect(x + 2 * r, by, w - 4 * r, h, bg, alpha)
        rect(x + r, by + r, w - 2 * r, h - 2 * r, bg, alpha)
        rect(x, by + 2 * r, w, h - 4 * r, bg, alpha)
        rect(x + 2 * r, by, w - 4 * r, r, Pal.GREY, alpha) // a darker lower lip: it reads as a button
        text(label, x + (w - tw) / 2f, y, fg, Font.BOLD, alpha = alpha)
        return x + w
    }

    fun keyCapWidth(label: String): Float = maxOf(measure(label, Font.BOLD) + 3.4f, 7.4f)

    /** How wide [keyHint] draws. */
    fun keyHintWidth(keys: List<String>, label: String, gap: Float = 2f): Float =
        keys.sumOf { keyCapWidth(it).toDouble() + 1.0 }.toFloat() + gap - 1f + measure(label, Font.SMALL)

    /** Key caps followed by a label: "[F] Fail". Returns the x after the label. */
    fun keyHint(keys: List<String>, label: String, x: Float, y: Float, c: Color, gap: Float = 2f, alpha: Float = 1f): Float {
        var cx = x
        for (k in keys) cx = keyCap(k, cx, y, alpha = alpha) + 1f
        return text(label, cx + gap - 1f, y, c, Font.SMALL, alpha = alpha)
    }

    fun textCentered(s: String, cx: Float, y: Float, c: Color, font: Font = Font.BIG, scale: Int = 1, alpha: Float = 1f, shadow: Color? = null) =
        text(s, cx - textWidth(s, font, scale) / 2f, y, c, font, scale, alpha, shadow)

    /** A pixel-stepped line (Bresenham), dotted when [dash] > 0. */
    fun line(x0: Int, y0: Int, x1: Int, y1: Int, c: Color, alpha: Float = 1f, dash: Int = 0, phase: Int = 0) {
        var x = x0
        var y = y0
        val dx = kotlin.math.abs(x1 - x0)
        val dy = -kotlin.math.abs(y1 - y0)
        val sx = if (x0 < x1) 1 else -1
        val sy = if (y0 < y1) 1 else -1
        var err = dx + dy
        var i = phase
        while (true) {
            if (dash == 0 || (i / dash) % 2 == 0) rect(x, y, 1, 1, c, alpha)
            i++
            if (x == x1 && y == y1) break
            val e2 = 2 * err
            if (e2 >= dy) {
                err += dy
                x += sx
            }
            if (e2 <= dx) {
                err += dx
                y += sy
            }
        }
    }

    fun bar(x: Int, y: Int, w: Int, h: Int, fraction: Double, fg: Color, bg: Color = Pal.GREY) {
        rect(x, y, w, h, bg)
        val f = (fraction.coerceIn(0.0, 1.0) * w).toInt()
        if (f > 0) rect(x, y, f, h, fg)
    }

    fun lerpColor(a: Color, b: Color, t: Float): Color = tmp.set(a).lerp(b, t)
}

/** Text bigger than this many times the normal size is drawn with the pixel font. */
private const val MAX_CRISP_SCALE = 4

/** Text measurement for code that lays text out before it has a [Gfx] at hand (word wrapping). */
object Measure {
    var gfx: Gfx? = null

    fun width(s: String, font: Font = Font.SMALL): Float = gfx?.measure(s, font) ?: (s.length * font.advance).toFloat()
}

/** Builds the atlas: all art, all variants and both fonts. */
object Sprites {
    fun build(): Atlas {
        val a = Atlas()
        a.add("white", listOf("###", "###", "###")) { Color.WHITE }
        Folks.register(a)
        val art = mapOf(
            "GRILL" to Art.GRILL, "CARD_READER" to Art.CARD_READER, "TICKET_RAIL" to Art.TICKET_RAIL,
            "REGISTER" to Art.REGISTER, "HEAT_LAMP" to Art.HEAT_LAMP, "FRYER" to Art.FRYER, "SODA" to Art.SODA,
            "FRIDGE" to Art.FRIDGE, "BANK" to Art.BANK, "COUNTER" to Art.CASH_TILL,
            "ASSEMBLY" to Art.ASSEMBLY, "BAGGING" to Art.BAGGING, "COFFEE" to Art.COFFEE, "mug" to Art.MUG,
            "till" to Art.CASH_TILL, "ticket" to Art.TICKET, "ticket_zombie" to Art.TICKET_ZOMBIE, "patty" to Art.PATTY, "plate" to Art.PLATE,
            "frozen_patty" to Art.FROZEN_PATTY, "frozen_fries" to Art.FROZEN_FRIES,
            "burnt" to Art.BURNT, "fries" to Art.FRIES, "cup" to Art.CUP, "key" to Art.KEY, "coin" to Art.COIN,
            "bill" to Art.BILL, "record" to Art.RECORD, "burger" to Art.BURGER, "burger_ghost" to Art.BURGER_GHOST,
            "bag" to Art.BAG, "x" to Art.ERROR_X, "flame" to Art.FLAME, "smoke" to Art.SMOKE, "heart" to Art.HEART,
            "skull" to Art.SKULL, "receipt" to Art.RECEIPT, "meal" to Art.MEAL, "tp" to Art.TOILET_PAPER,
            "sparkle" to Art.SPARKLE,
        )
        for ((n, rows) in art) a.addArt(n, rows)
        for ((ch, rows) in Fonts.BIG) a.add("f5:$ch", rows.map { it.replace('#', 'W') }) { if (it == 'W') Color.WHITE else null }
        for ((ch, rows) in Fonts.SMALL) a.add("f3:$ch", rows.map { it.replace('#', 'W') }) { if (it == 'W') Color.WHITE else null }
        a.finish()
        return a
    }
}
