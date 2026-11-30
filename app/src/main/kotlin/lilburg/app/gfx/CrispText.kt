package lilburg.app.gfx

import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.TextureRegion
import com.badlogic.gdx.utils.Disposable
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.ceil
import kotlin.math.pow

/**
 * A TrueType font rasterised at screen resolution, for text that is easy to read.
 *
 * The glyphs are drawn once (at start-up, and again if the render scale changes) by the JDK's own font rasteriser,
 * with hinting and whole-pixel advances so stems land on screen pixels, and packed into one texture.
 */
class CrispFont(resource: String, sizePx: Float, fallbackResource: String? = null) : Disposable {
    /** Room around each glyph for overhangs (j, f, italics...). */
    private val pad = ceil(sizePx / 4f).toInt() + 1
    val ascent: Int
    val descent: Int
    private val cellH: Int
    private val texture: Texture
    private val regions = HashMap<Char, TextureRegion>()
    private val advances = HashMap<Char, Int>()
    private val fallback: Char = '?'

    init {
        val font = load(resource).deriveFont(sizePx)
        // characters the font lacks (arrows, ticks...) come from the fallback, at the same size
        val spare = fallbackResource?.let { load(it).deriveFont(sizePx) }
        val probe = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics()
        hints(probe)
        probe.font = font
        val fm = probe.fontMetrics
        ascent = fm.ascent
        descent = fm.descent
        val spareFm = spare?.let { probe.getFontMetrics(it) }
        probe.dispose()
        cellH = ascent + descent + 2 * pad

        fun fontFor(ch: Char) = if (font.canDisplay(ch) || spare == null || !spare.canDisplay(ch)) font else spare
        val chars = ((32..126) + (161..255)).map { it.toChar() }.plus(EXTRA.toList()).filter { fontFor(it).canDisplay(it) }
        for (ch in chars) advances[ch] = if (fontFor(ch) === font) fm.charWidth(ch) else spareFm!!.charWidth(ch)
        // pack the glyph cells into rows
        val texW = if (sizePx > 40) 2048 else 1024
        val slots = ArrayList<Triple<Char, Int, Int>>()
        var cx = 0
        var cy = 0
        for (ch in chars) {
            val w = advances.getValue(ch) + 2 * pad
            if (cx + w > texW) {
                cx = 0
                cy += cellH
            }
            slots += Triple(ch, cx, cy)
            cx += w
        }
        val texH = Integer.highestOneBit(cy + cellH - 1) shl 1
        val img = BufferedImage(texW, texH, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        hints(g)
        g.font = font
        g.color = java.awt.Color.WHITE
        for ((ch, x, y) in slots) {
            g.font = fontFor(ch)
            g.drawString(ch.toString(), x + pad, y + pad + ascent)
        }
        g.dispose()

        // Coverage -> alpha, lifted a little: light text on a dark ground otherwise looks thin and grey.
        val lut = IntArray(256) { (255.0 * (it / 255.0).pow(0.8)).toInt() }
        val pm = Pixmap(texW, texH, Pixmap.Format.RGBA8888)
        pm.blending = Pixmap.Blending.None
        for (y in 0 until texH) for (x in 0 until texW) {
            pm.drawPixel(x, y, (0xFFFFFF00.toInt()) or lut[img.getRGB(x, y) ushr 24])
        }
        texture = Texture(pm).apply { setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest) }
        pm.dispose()
        for ((ch, x, y) in slots) regions[ch] = TextureRegion(texture, x, y, advances.getValue(ch) + 2 * pad, cellH)
    }

    private fun load(resource: String): java.awt.Font = CrispFont::class.java.getResourceAsStream(resource).use { stream ->
        requireNotNull(stream) { "missing font $resource" }
        java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, stream)
    }

    private fun hints(g: java.awt.Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        // whole-pixel (hinted) metrics keep stems sharp at small sizes
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF)
    }

    fun advance(ch: Char): Int = advances[ch] ?: advances[fallback] ?: 0

    /** Width of [s] in screen pixels. */
    fun width(s: String): Int {
        var w = 0
        for (ch in s) w += advance(ch)
        return w
    }

    /** Draws [s] with its baseline origin at screen pixel (px, py), through [draw] (region, x, y in screen pixels). */
    inline fun layout(s: String, px: Int, py: Int, draw: (TextureRegion, Int, Int) -> Unit): Int {
        var gx = px
        for (ch in s) {
            if (ch != ' ') (glyph(ch) ?: glyph('?'))?.let { draw(it, gx - padX, py - originY) }
            gx += advance(ch)
        }
        return gx
    }

    fun glyph(ch: Char): TextureRegion? = regions[ch]

    /** From a glyph cell's bottom-left corner to the glyph origin (left edge of its advance, on the baseline). */
    val padX: Int get() = pad
    val originY: Int get() = pad + descent

    override fun dispose() = texture.dispose()

    companion object {
        /** Typographic extras beyond ASCII that the text may use. */
        const val EXTRA = "×→←↑↓↔…·—–°✓✗✔✘•½€−▶►›»◆●■□★☆"
    }
}

/**
 * The crisp fonts for one render scale (sizes are in virtual pixels, times the scale). The look is a late-90s
 * console menu: a soft rounded sans for reading (M+ Rounded 1c) and a chunky cartoon face for titles (Lilita One).
 */
class CrispFonts(val scale: Int) : Disposable {
    private val made = HashMap<Pair<Font, Int>, CrispFont>()

    /** [font] drawn [times] its normal size (made on first use). */
    fun of(font: Font, times: Int = 1): CrispFont = made.getOrPut(font to times) {
        val (resource, size, fallback) = when (font) {
            // headings, station names and the HUD
            Font.BIG -> Triple("/fonts/LilitaOne-Regular.ttf", 8.0f, BODY_BOLD)
            // body text: labels, explanations, tooltips
            Font.SMALL -> Triple(BODY, 6.3f, null)
            // bold body text
            Font.BOLD -> Triple(BODY_BOLD, 6.3f, null)
            // code: message payloads and schemas, where columns line up
            Font.MONO -> Triple("/fonts/DejaVuSansMono.ttf", 5.6f, BODY)
        }
        CrispFont(resource, size * times * scale, fallback)
    }

    override fun dispose() {
        made.values.forEach { it.dispose() }
        made.clear()
    }

    private companion object {
        const val BODY = "/fonts/MPLUSRounded1c-Medium.ttf"
        const val BODY_BOLD = "/fonts/MPLUSRounded1c-ExtraBold.ttf"
    }
}
