package lilburg.app.gfx

import com.badlogic.gdx.graphics.Color

/*
 * The people of LIL'BURG: customers and cooks, built from layered pixel-art pieces so that any
 * body can strike any pose and pull any face. Each piece is drawn in "channels": shirt, pants,
 * skin and hair are painted in white/grey and tinted at draw time, everything else has fixed
 * colours. All pieces share one canvas width, so flipping a character flips every layer alike.
 *
 * Pixel art letters: x/y shirt (light/shade), p/q pants, z/a skin, h/j hair; any other letter is
 * a fixed palette colour (see Pal.chars).
 */

/** Body shapes. Bobble heads on noodle arms, in four silhouettes. */
enum class Build(val legH: Int, val torsoH: Int, val torsoW: Int, val legW: Int) {
    REGULAR(4, 6, 8, 2),
    BEANPOLE(6, 7, 6, 1),
    ROUND(3, 7, 10, 2),
    SHORTY(2, 5, 8, 2),
    ;

    /** Height of the shoulders' top row + 1: where the head sits. */
    val neck get() = legH + torsoH
    val tx0 get() = Folks.CX - torsoW / 2
    val tx1 get() = tx0 + torsoW - 1
    val canvasH get() = neck + 6
}

enum class Outfit { PLAIN, CHEF, APRON, SUIT }
enum class Legs { STAND, STRIDE, PASS, TAP }
enum class Arms { DOWN, SWING_A, SWING_B, CROSS, HIPS, FIST_A, FIST_B, FLAIL_A, FLAIL_B, PHONE, WORK_A, WORK_B, STRETCH, EAT, BOOK, THROW, WIPE_A, WIPE_B }
enum class HeadShape { ROUND, BIGNOSE, LANTERN }

/**
 * What a cook works with, so that working looks like the station's own job. A working cook alternates two frames
 * ([Arms.WORK_A] and [Arms.WORK_B]) of the tool, [hz] times a second. [HAMMER] is the generic fallback.
 */
enum class Tool(val hz: Float) {
    HAMMER(5f),

    /** The grill: a patty on the spatula, then flipped high in the air. */
    SPATULA(2.5f),

    /** The heat lamp (the cache): a ready patty on a plate, handed straight over. */
    PLATE(2f),

    /** The fryer: shaking the basket, fries jumping. */
    BASKET(8f),

    /** The soda taps: soda drips into the cup, then it's full, with a straw. */
    CUP(2f),

    /** The espresso machine: a steaming mug. */
    MUG(2f),

    /** The bun station: the top bun drops onto the patty and lettuce. */
    BURGER(2.5f),

    /** Bagging: an open paper bag, then folded with the receipt stapled on. */
    BAG(3f),

    /** The bank: the APPROVED stamp comes down on the paperwork. */
    STAMP(3f),

    /** The card reader: a card swiped down, and the green light. */
    CARD(3f),

    /** The ticket rail: writing the ticket, then pinning it up on the rail. */
    PAD(2.5f),

    /** The register: the card terminal thinks (yellow), then approves (green). */
    TERMINAL(2f),

    /** The cashiers: punching in the order, and the till prints a slip. */
    KEYS(6f),

    /** The walk-in fridge (the database): lifting a crate of stock. */
    CRATE(1.5f),
}
enum class Face { NEUTRAL, HAPPY, ANGRY, PANIC, BORED, SLEEP, SIDEEYE, SAD, FOCUS, DEAD, YAWN, CHEW }
/** [FRINGE]: bald on top, with a short fringe round the back and sides (the banker's; customers don't get it). */
enum class Hair { NONE, MOP, MOHAWK, AFRO, BALD, BEEHIVE, SPIKES, PONYTAIL, CAP, FRINGE }
enum class Hat { NONE, TOQUE, TOQUE_FLOP, TOQUE_TALL, TOQUE_SQUASH, VISOR, TOPHAT, ROOKIE }
enum class Extra { NONE, SHADES, MONOCLE }
enum class Stache { NONE, HANDLEBAR, WALRUS }

class Look(
    val build: Build,
    val outfit: Outfit,
    val head: HeadShape,
    val hair: Hair,
    val hat: Hat,
    val extra: Extra,
    val stache: Stache,
    val shirt: Color,
    val pants: Color,
    val skin: Color,
    val hairColor: Color,
    /** Off-kilter: the head sits this many pixels off-centre on the body. */
    val tilt: Int,
)

object Folks {
    const val W = 22
    const val CX = 11
    private const val HEAD_H = 16
    private const val PAD = 3

    private val SHADE = Color(0.66f, 0.66f, 0.74f, 1f)

    val SKINS = listOf("ffd5b8", "f1b48c", "d08b5b", "ab6a45", "7a4a33").map(Pal::hex)
    val HAIRS = listOf("2b2233", "5a2f1d", "ab5236", "ffd85a", "ff8c2a", "d6d6de", "ff77a8", "29adff", "00e436").map(Pal::hex)
    /** Customer shirts. No pink: pink is the floor-crew uniform. */
    val SHIRTS = listOf(Pal.RED, Pal.BLUE, Pal.GREEN, Pal.ORANGE, Pal.LAVENDER, Pal.YELLOW, Pal.CYAN, Pal.hex("8a6a4a"))
    val PANTS = listOf("4064b0", "6b6570", "c8a060", "7a4a2a", "2f6e45", "3a3346").map(Pal::hex)

    // =========================================================================================
    // Looks
    // =========================================================================================

    private class Picker(seed: Long) {
        private var v = mix(seed)

        fun pick(n: Int): Int {
            val r = java.lang.Long.remainderUnsigned(v, n.toLong()).toInt()
            v = java.lang.Long.divideUnsigned(v, n.toLong())
            return r
        }

        fun <T> of(list: List<T>) = list[pick(list.size)]

        private fun mix(x0: Long): Long {
            var x = x0 * -0x61c8864680b583ebL + 0x632be59bd9b4e019L
            x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
            x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
            return x xor (x ushr 31)
        }
    }

    fun customer(seed: Int): Look {
        val p = Picker(seed.toLong())
        val build = p.of(listOf(Build.REGULAR, Build.REGULAR, Build.BEANPOLE, Build.ROUND, Build.SHORTY))
        val hair = p.of(Hair.entries.filter { it != Hair.NONE && it != Hair.FRINGE })
        val hairColor = if (p.pick(5) == 0) p.of(HAIRS.drop(6)) else p.of(HAIRS.take(6))
        return Look(
            build = build,
            outfit = if (p.pick(5) == 0) Outfit.SUIT else Outfit.PLAIN,
            head = p.of(HeadShape.entries),
            hair = hair,
            hat = Hat.NONE,
            extra = if (p.pick(6) == 0) Extra.SHADES else Extra.NONE,
            stache = if (p.pick(4) == 0) p.of(listOf(Stache.HANDLEBAR, Stache.WALRUS)) else Stache.NONE,
            shirt = p.of(SHIRTS),
            pants = p.of(PANTS),
            skin = p.of(SKINS),
            hairColor = hairColor,
            tilt = p.pick(3) - 1,
        )
    }

    /** A cook. [kind] is the role: chef, cashier, banker or rookie (a pod that is still booting). */
    fun cook(kind: String, seed: Int): Look {
        val p = Picker(seed.toLong() * 31 + 7)
        val build = p.of(listOf(Build.REGULAR, Build.ROUND, Build.SHORTY, Build.REGULAR))
        val skin = p.of(SKINS)
        val hairColor = p.of(HAIRS.take(6))
        val stache = p.of(listOf(Stache.NONE, Stache.NONE, Stache.HANDLEBAR, Stache.WALRUS))
        val head = p.of(HeadShape.entries)
        val tilt = p.pick(3) - 1
        return when (kind) {
            "cashier" -> Look(build, Outfit.APRON, head, Hair.NONE, Hat.VISOR, Extra.NONE, stache, Pal.RED, Pal.hex("3a3346"), skin, hairColor, tilt)
            // the banker is always the same man, modelled on Björn Wahlroos: bald crown with a grey-white fringe,
            // fair and clean-shaven, a dark suit with a white shirt and a tie
            "banker" -> Look(
                Build.REGULAR, Outfit.SUIT, HeadShape.ROUND, Hair.FRINGE, Hat.NONE, Extra.NONE, Stache.NONE,
                Pal.hex("30354a"), Pal.hex("262a3a"), SKINS[0], HAIRS[5], 0,
            )
            "rookie" -> Look(build, Outfit.APRON, head, Hair.NONE, Hat.ROOKIE, Extra.NONE, stache, Pal.LIGHT, Pal.hex("4064b0"), skin, hairColor, tilt)
            // floor crew: generalists in the pink diner uniform, who put on whatever gear the job needs
            "server" -> Look(
                build, Outfit.PLAIN, head, p.of(listOf(Hair.MOP, Hair.PONYTAIL, Hair.BEEHIVE, Hair.SPIKES, Hair.AFRO, Hair.MOHAWK)),
                Hat.NONE, Extra.NONE, stache, Pal.PINK, Pal.hex("3a3346"), skin, hairColor, tilt,
            )
            else -> Look(
                build, Outfit.CHEF, head, Hair.NONE,
                p.of(listOf(Hat.TOQUE, Hat.TOQUE_FLOP, Hat.TOQUE_TALL, Hat.TOQUE_SQUASH)),
                Extra.NONE, stache, Pal.WHITE, Pal.hex("55505e"), skin, hairColor, tilt,
            )
        }
    }

    /**
     * The same person in another role's gear: a floor-crew server helping at a station keeps their
     * face and their pink shirt, but puts on a toque ("chef"), a visor and apron ("cashier"), or an
     * apron and a rag ("busser").
     */
    fun inRole(base: Look, role: String): Look {
        fun gear(outfit: Outfit, hair: Hair, hat: Hat) =
            Look(base.build, outfit, base.head, hair, hat, base.extra, base.stache, base.shirt, base.pants, base.skin, base.hairColor, base.tilt)
        return when (role) {
            "chef" -> gear(Outfit.CHEF, Hair.NONE, Hat.TOQUE_SQUASH)
            "cashier" -> gear(Outfit.APRON, Hair.NONE, Hat.VISOR)
            "busser" -> gear(Outfit.APRON, base.hair, Hat.NONE)
            else -> base
        }
    }

    // =========================================================================================
    // Drawing
    // =========================================================================================

    private class Piece(val channels: CharArray, val regions: Array<String>)

    private lateinit var legsP: Array<Array<Piece?>>
    private lateinit var backP: Array<Array<Piece?>>
    private lateinit var frontP: Array<Array<Piece?>>

    /** The front arm working with each tool: [build][tool][frame A or B]. */
    private lateinit var toolP: Array<Array<Array<Piece?>>>
    private lateinit var torsoP: Array<Piece?>
    private lateinit var outfitP: Array<Array<Piece?>>
    private lateinit var headP: Array<Piece?>
    private lateinit var faceP: Array<Piece?>
    private lateinit var hairP: Array<Piece?>
    private lateinit var hatP: Array<Piece?>
    private lateinit var extraP: Array<Piece?>
    private lateinit var stacheP: Array<Piece?>

    private val tmp = Color()

    /** Where the head canvas starts above the feet (the chin row). */
    fun chinY(build: Build) = build.neck - 1

    /** Top of the skull above the feet (hair and hats go higher). */
    fun skullY(build: Build) = build.neck + 7

    /**
     * Draws a person with their feet centred on (x, y). [flip] makes them face left.
     * [headDx]/[headDy] wobble the head on its body; [rotation] (degrees) turns the whole person
     * around [pivotX]/[pivotY].
     */
    fun draw(
        g: Gfx,
        look: Look,
        legs: Legs,
        arms: Arms,
        face: Face,
        x: Float,
        y: Float,
        flip: Boolean = false,
        headDx: Int = 0,
        headDy: Int = 0,
        skin: Color = look.skin,
        tint: Color? = null,
        alpha: Float = 1f,
        build: Build = look.build,
        rotation: Float = 0f,
        pivotX: Float = x,
        pivotY: Float = y,
        tool: Tool = Tool.HAMMER,
    ) {
        val bx = x - CX
        val dir = if (flip) -1 else 1
        fun put(p: Piece?, px: Float, py: Float) {
            if (p == null) return
            for (i in p.channels.indices) {
                val base = when (p.channels[i]) {
                    'x' -> look.shirt
                    'p' -> look.pants
                    'z' -> skin
                    'h' -> look.hairColor
                    else -> Color.WHITE
                }
                tmp.set(base)
                if (tint != null) tmp.mul(tint)
                g.sprite(p.regions[i], px, py, flipX = flip, tint = tmp, alpha = alpha, rotation = rotation, pivotX = pivotX, pivotY = pivotY)
            }
        }
        put(backP[build.ordinal][arms.ordinal], bx, y)
        put(legsP[build.ordinal][legs.ordinal], bx, y)
        put(torsoP[build.ordinal], bx, y)
        put(outfitP[build.ordinal][look.outfit.ordinal], bx, y)
        val working = arms == Arms.WORK_A || arms == Arms.WORK_B
        val front = if (working && tool != Tool.HAMMER) toolP[build.ordinal][tool.ordinal][if (arms == Arms.WORK_B) 1 else 0] else frontP[build.ordinal][arms.ordinal]
        put(front, bx, y)
        val hx = bx + dir * (headDx + look.tilt)
        val hy = y + chinY(build) + headDy
        put(headP[look.head.ordinal], hx, hy)
        put(faceP[face.ordinal], hx, hy)
        put(stacheP[look.stache.ordinal], hx, hy)
        put(hairP[look.hair.ordinal], hx, hy)
        put(hatP[look.hat.ordinal], hx, hy)
        put(extraP[look.extra.ordinal], hx, hy)
    }

    /** Just the head, for icons: chin at (x, y). */
    fun drawHead(g: Gfx, look: Look, face: Face, x: Float, y: Float, flip: Boolean = false) {
        val hx = x - CX
        for (p in listOf(headP[look.head.ordinal], faceP[face.ordinal], stacheP[look.stache.ordinal], hairP[look.hair.ordinal], hatP[look.hat.ordinal], extraP[look.extra.ordinal])) {
            if (p == null) continue
            for (i in p.channels.indices) {
                val c = when (p.channels[i]) {
                    'x' -> look.shirt
                    'p' -> look.pants
                    'z' -> look.skin
                    'h' -> look.hairColor
                    else -> Color.WHITE
                }
                g.sprite(p.regions[i], hx, y, flipX = flip, tint = c)
            }
        }
    }

    // =========================================================================================
    // Building the pieces
    // =========================================================================================

    private class Canvas(val h: Int) {
        val px = Array(h) { CharArray(W) { '.' } }

        operator fun set(x: Int, y: Int, c: Char) {
            if (x in 0 until W && y in 0 until h) px[h - 1 - y][x] = c
        }

        fun rect(x: Int, y: Int, w: Int, hh: Int, c: Char) {
            for (i in 0 until w) for (j in 0 until hh) this[x + i, y + j] = c
        }

        /** Paints 16-wide art rows downwards from [top] (y up), centred on the canvas. */
        fun art(top: Int, vararg rows: String) {
            for ((i, r) in rows.withIndex()) for ((j, ch) in r.withIndex()) if (ch != '.') this[j + PAD, top - i] = ch
        }

        fun rows() = px.map { String(it) }
    }

    private fun channelOf(c: Char) = when (c) {
        'x', 'y' -> 'x'
        'p', 'q' -> 'p'
        'z', 'a' -> 'z'
        'h', 'j' -> 'h'
        else -> 'f'
    }

    private fun piece(atlas: Atlas, name: String, canvas: Canvas): Piece? {
        val rows = canvas.rows()
        val chans = ArrayList<Char>()
        val regions = ArrayList<String>()
        for (ch in charArrayOf('x', 'p', 'z', 'h', 'f')) {
            val layer = rows.map { r -> String(CharArray(r.length) { i -> if (r[i] != '.' && channelOf(r[i]) == ch) r[i] else '.' }) }
            if (layer.all { row -> row.all { it == '.' } }) continue
            val region = "folk:$name:$ch"
            atlas.add(region, layer) { c ->
                when (c) {
                    '.' -> null
                    'x', 'p', 'z', 'h' -> Color.WHITE
                    'y', 'q', 'a', 'j' -> SHADE
                    else -> Pal.chars[c]
                }
            }
            chans += ch
            regions += region
        }
        return if (chans.isEmpty()) null else Piece(chans.toCharArray(), regions.toTypedArray())
    }

    private class ArmDef(val sleeve: List<Pair<Int, Int>>, val hand: Pair<Int, Int>?, val props: List<Triple<Int, Int, Char>> = emptyList())

    private fun pts(s: String) = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map {
        val (a, b) = it.split(",")
        a.toInt() to b.toInt()
    }

    private fun props(s: String) = s.trim().split(Regex("\\s+")).map {
        val (a, b) = it.dropLast(1).split(",")
        Triple(a.toInt(), b.toInt(), it.last())
    }

    private fun arm(sleeve: String, hx: Int, hy: Int, props: String? = null) =
        ArmDef(pts(sleeve), hx to hy, props?.let(::props) ?: emptyList())

    private val BACK_DOWN = arm("0,0 0,-1 0,-2", -1, -4)
    private val BACK_HIPS = arm("0,0 -1,-1 -1,-2", 0, -4)
    private val BACK_UP = arm("-1,1 -2,2", -3, 3)

    private fun backArm(a: Arms): ArmDef = when (a) {
        Arms.DOWN, Arms.PHONE, Arms.WORK_A, Arms.WORK_B, Arms.EAT, Arms.WIPE_A, Arms.WIPE_B -> BACK_DOWN
        Arms.THROW -> arm("0,0 -1,-1 -2,-1", -4, -2)
        Arms.SWING_A -> arm("0,0 -1,-1 -1,-2", -2, -4)
        Arms.SWING_B -> arm("0,0 0,-1 1,-2", 1, -4)
        Arms.CROSS -> ArmDef(pts("0,0 0,-1"), null)
        Arms.HIPS, Arms.FIST_A, Arms.FIST_B -> BACK_HIPS
        Arms.FLAIL_A -> arm("-1,0 -2,0 -3,0", -5, -1)
        Arms.FLAIL_B -> BACK_UP
        Arms.STRETCH -> arm("-1,1 -2,2 -2,3 -2,4", -3, 5)
        Arms.BOOK -> arm("0,0 0,-1 1,-2", 1, -3)
    }

    private fun frontArm(a: Arms): ArmDef = when (a) {
        Arms.DOWN -> arm("0,0 0,-1 0,-2", 0, -4)
        Arms.SWING_A -> arm("0,0 1,-1 1,-2", 1, -4)
        Arms.SWING_B -> arm("0,0 -1,-1 -1,-2", -2, -4)
        Arms.CROSS -> ArmDef(emptyList(), null) // drawn specially
        Arms.HIPS -> arm("0,0 1,-1 1,-2", -1, -4)
        Arms.FIST_A -> arm("1,1 2,2", 2, 3)
        Arms.FIST_B -> arm("1,1 2,2 2,3 2,4", 2, 5)
        Arms.FLAIL_A -> arm("1,1 1,2 2,3", 2, 4)
        Arms.FLAIL_B -> arm("1,0 2,0 3,-1", 4, -2)
        Arms.PHONE -> arm("0,0 0,-1 1,-2 2,-2", 3, -2, "4,0w 4,1C 4,2w 5,0w 5,1C 5,2w")
        Arms.WORK_A -> arm("1,0 2,0", 3, -1, "4,1n 4,2n 3,3w 4,3W 5,3w")
        Arms.WORK_B -> arm("1,-1 2,-2", 2, -3, "4,-2n 5,-2W 5,-3w 6,-3w")
        Arms.STRETCH -> arm("1,1 2,2 2,3 2,4", 2, 5)
        Arms.EAT -> arm("1,0 2,1", 2, 2)
        Arms.THROW -> arm("1,1 2,1 3,2", 4, 2)
        // wiping a table with a damp rag
        Arms.WIPE_A -> arm("1,-1 2,-2", 2, -4, "4,-4C 4,-3C 5,-4w")
        Arms.WIPE_B -> arm("1,-1 2,-2 3,-2", 4, -4, "6,-4C 6,-3C 7,-4w")
        Arms.BOOK -> arm(
            "1,-1 2,-1", 2, -2,
            "3,-3W 3,-2W 3,-1W 3,0W 3,1W 4,-3B 4,-2B 4,-1Y 4,0B 4,1B 5,-3B 5,-2B 5,-1B 5,0B 5,1B",
        )
    }

    private fun drawArm(c: Canvas, def: ArmDef, sx: Int, sy: Int, sleeve: Char, hand: Char) {
        for ((dx, dy) in def.sleeve) c[sx + dx, sy + dy] = sleeve
        def.hand?.let { (hx, hy) -> c.rect(sx + hx, sy + hy, 2, 2, hand) }
        for ((dx, dy, ch) in def.props) c[sx + dx, sy + dy] = ch
    }

    private fun leg(c: Canvas, b: Build, hip: Int, dx: Int, lift: Int, ch: Char, shoe: Char) {
        val span = maxOf(1, b.legH - 1)
        for (y in lift + 1 until b.legH) {
            val t = (b.legH - 1 - y).toFloat() / span
            c.rect(hip + Math.round(dx * t), y, b.legW, 1, ch)
        }
        c.rect(hip + dx, lift, b.legW + 1, 1, shoe)
    }

    private fun buildBody(atlas: Atlas) {
        val nb = Build.entries.size
        legsP = Array(nb) { arrayOfNulls(Legs.entries.size) }
        backP = Array(nb) { arrayOfNulls(Arms.entries.size) }
        frontP = Array(nb) { arrayOfNulls(Arms.entries.size) }
        toolP = Array(nb) { Array(Tool.entries.size) { arrayOfNulls<Piece>(2) } }
        torsoP = arrayOfNulls(nb)
        outfitP = Array(nb) { arrayOfNulls(Outfit.entries.size) }
        for (b in Build.entries) {
            val bi = b.ordinal
            val backHip = CX - 2 - (b.legW - 1)
            val frontHip = CX + 1
            for (l in Legs.entries) {
                val c = Canvas(b.canvasH)
                val (bdx, fdx, lift) = when (l) {
                    Legs.STAND -> Triple(0, 0, 0)
                    Legs.STRIDE -> Triple(-2, 2, 0)
                    Legs.PASS -> Triple(1, -1, 0)
                    Legs.TAP -> Triple(0, 0, 1)
                }
                leg(c, b, backHip, bdx, 0, 'q', 'n')
                leg(c, b, frontHip, fdx, lift, 'p', 'N')
                legsP[bi][l.ordinal] = piece(atlas, "legs:$b:$l", c)
            }
            // torso: rounded shoulders, a waistband, and a belly on the round ones
            val y0 = b.legH
            val y1 = b.neck - 1
            run {
                val c = Canvas(b.canvasH)
                for (y in y0..y1) {
                    var a = b.tx0
                    var e = b.tx1
                    if (y == y1) {
                        a++
                        e--
                    }
                    if (b == Build.ROUND && y in y0 + 1..y0 + 3) e++
                    for (x in a..e) c[x, y] = if (x == a) 'y' else 'x'
                }
                for (x in b.tx0..b.tx1) c[x, y0] = if (x == b.tx0) 'q' else 'p'
                torsoP[bi] = piece(atlas, "torso:$b", c)
            }
            for (o in Outfit.entries) {
                val c = Canvas(b.canvasH)
                when (o) {
                    Outfit.PLAIN -> Unit
                    Outfit.CHEF -> {
                        c.rect(CX - 1, y1, 3, 1, 'R')
                        c[CX, y1 - 1] = 'R'
                        for (yy in y1 - 2 downTo y0 + 1 step 2) {
                            c[CX + 2, yy] = 'g'
                            c[CX - 1, yy] = 'g'
                        }
                    }
                    Outfit.APRON -> {
                        c.rect(b.tx0 + 2, y0, b.tx1 - b.tx0 - 1, maxOf(1, y1 - y0 - 1), 'W')
                        for (yy in y0 until y0 + maxOf(1, y1 - y0 - 1)) c[b.tx0 + 2, yy] = 'w'
                        c.rect(CX, y1 - 1, 3, 1, 'W')
                    }
                    Outfit.SUIT -> {
                        c[CX - 1, y1] = 'W'
                        c[CX + 1, y1] = 'W'
                        for (yy in y1 downTo y1 - 2) c[CX, yy] = 'R'
                        c.rect(CX, y1 - 3, 2, 1, 'R')
                    }
                }
                outfitP[bi][o.ordinal] = piece(atlas, "outfit:$b:$o", c)
            }
            val sy = b.neck - 2
            val bxs = b.tx0 - 1
            val fxs = b.tx1 + 1
            for (a in Arms.entries) {
                val back = Canvas(b.canvasH)
                drawArm(back, backArm(a), bxs, sy, 'y', 'a')
                backP[bi][a.ordinal] = piece(atlas, "back:$b:$a", back)
                val front = Canvas(b.canvasH)
                if (a == Arms.CROSS) {
                    // folded arms: forearm across the chest, the other hand peeking out below it
                    front[fxs, sy] = 'x'
                    front[fxs, sy - 1] = 'x'
                    for (x in b.tx0 + 1..fxs) front[x, sy - 2] = 'x'
                    front.rect(b.tx0 - 1, sy - 3, 2, 2, 'z')
                    front.rect(b.tx1 - 1, sy - 3, 2, 1, 'a')
                } else {
                    drawArm(front, frontArm(a), fxs, sy, 'x', 'z')
                }
                frontP[bi][a.ordinal] = piece(atlas, "front:$b:$a", front)
            }
            toolP[bi] = Array(Tool.entries.size) { ti ->
                val t = Tool.entries[ti]
                Array(2) { f ->
                    val front = Canvas(b.canvasH)
                    drawArm(front, toolArm(t, f == 1), fxs, sy, 'x', 'z')
                    piece(atlas, "tool:$b:$t:$f", front)
                }
            }
        }
    }

    /**
     * The working front arm, frame A or [b], and the tool in hand. Offsets are from the shoulder, x forward and y up;
     * anything raised beside the head has to be at least 3 pixels forward to show in front of the face.
     */
    private fun toolArm(t: Tool, b: Boolean): ArmDef = when (t) {
        Tool.HAMMER -> frontArm(if (b) Arms.WORK_B else Arms.WORK_A)
        Tool.SPATULA ->
            if (!b) arm("1,-1 2,-1", 3, -2, "5,-1n 4,0w 5,0w 4,1n 5,1N")
            else arm("1,0 2,1", 3, 1, "5,3n 4,4w 5,4w 4,7N 5,7n")
        Tool.PLATE ->
            if (!b) arm("1,-1 2,-1", 3, -2, "2,0W 3,0W 4,0W 5,0W 3,1N 4,1n")
            else arm("1,0 2,0", 3, -1, "2,1W 3,1W 4,1W 5,1W 3,2N 4,2n 4,4O")
        Tool.BASKET ->
            if (!b) arm("1,-1", 2, -2, "4,-1K 4,-2w 5,-2w 4,-3g 5,-3g 4,-4w 5,-4w 5,-1Y")
            else arm("1,-1", 2, -1, "4,0K 4,-1w 5,-1w 4,-2g 5,-2g 4,-3w 5,-3w 4,1Y 5,2Y 3,1O")
        Tool.CUP ->
            if (!b) arm("1,-1 2,-1", 3, -2, "3,0W 4,0W 3,1R 4,1R 3,2W 4,2W 4,4N 4,6N")
            else arm("1,0 2,0", 3, -1, "3,1W 4,1W 3,2R 4,2R 3,3n 4,3n 4,4W 4,5W")
        Tool.MUG ->
            if (!b) arm("1,-1 2,-1", 3, -2, "3,0W 4,0W 5,0w 3,1W 4,1n 5,1w 4,3w 3,4w")
            else arm("1,0 2,0", 3, -1, "3,1W 4,1W 5,1w 3,2W 4,2n 5,2w 3,4w 4,5w 3,6w")
        Tool.BURGER ->
            if (!b) arm("1,-1 2,-1", 3, -2, "3,0O 4,0O 3,1n 4,1n 3,2G 4,2G 3,5O 4,5O")
            else arm("1,-1 2,-1", 3, -2, "3,0O 4,0O 3,1n 4,1n 3,2G 4,2G 3,3O 4,3O")
        Tool.BAG ->
            if (!b) arm("1,-1 2,-1", 3, -2, "3,0N 4,0N 3,1N 4,1N 3,2n 4,2n")
            else arm("1,0 2,1", 3, 1, "3,3N 4,3N 3,4N 4,4N 3,5n 4,5N 5,4W 5,3W")
        Tool.STAMP ->
            if (!b) arm("1,0 2,1", 3, 1, "3,0n 4,0n 3,-1R 4,-1R 2,-4W 3,-4W 4,-4W 5,-4W")
            else arm("1,-1 2,-2", 3, -2, "3,-3n 4,-3n 2,-4W 3,-4R 4,-4R 5,-4W")
        Tool.CARD ->
            if (!b) arm("1,0 2,0", 3, 0, "3,2B 4,2B 5,2B 3,3B 4,3Y 5,3B")
            else arm("1,-1 2,-1", 3, -2, "3,0B 4,0B 5,0B 3,1B 4,1Y 5,1B 5,3G")
        Tool.PAD ->
            if (!b) arm("1,-1 2,-1", 3, -2, "3,0W 4,0W 5,0W 3,1w 4,1W 5,1w 3,2W 4,2W 5,2W 5,3K")
            else arm("1,1 2,2", 3, 3, "3,5W 4,5W 3,6w 4,6W 3,7W 4,7W")
        Tool.TERMINAL ->
            if (!b) arm("1,-1 2,-1", 3, -2, "3,0K 4,0K 3,1Y 4,1Y 3,2K 4,2K")
            else arm("1,0 2,1", 3, 1, "3,3K 4,3K 3,4G 4,4G 3,5K 4,5K")
        Tool.KEYS ->
            if (!b) arm("1,0 2,0", 3, -1, "5,0S")
            else arm("1,-1 2,-1", 3, -2, "5,-1S 2,-4W 3,-4W 4,-4W")
        Tool.CRATE ->
            if (!b) arm("1,-1", 2, -2, "-1,-1N 0,-1n 1,-1N -1,-2N 0,-2N 1,-2N -1,-3N 0,-3n 1,-3N")
            else arm("1,0", 2, 0, "-1,1N 0,1n 1,1N -1,0N 0,0N 1,0N -1,-1N 0,-1n 1,-1N")
    }

    private fun headArt(top: Int, vararg rows: String): Canvas = Canvas(HEAD_H).apply { art(top, *rows) }

    private fun buildHead(atlas: Atlas) {
        headP = arrayOfNulls(HeadShape.entries.size)
        val heads = mapOf(
            HeadShape.ROUND to headArt(7,
                "......zzzzz.....",
                "....zzzzzzzzz...",
                "...zzzzzzzzzzz..",
                "..azzzzzzzzzzz..",
                "..azzzzzzzzzzzz.",
                "...zzzzzzzzzzz..",
                "....zzzzzzzzzz..",
                "......zzzzzzz...",
            ),
            HeadShape.BIGNOSE to headArt(7,
                "......zzzzz.....",
                "....zzzzzzzzz...",
                "...zzzzzzzzzzz..",
                "..azzzzzzzzzzzz.",
                "..azzzzzzzzzzzzz",
                "...zzzzzzzzzzzaz",
                "....zzzzzzzzzz..",
                "......zzzzzzz...",
            ),
            HeadShape.LANTERN to headArt(7,
                ".....zzzzz......",
                "....zzzzzzzz....",
                "...zzzzzzzzzz...",
                "..azzzzzzzzzz...",
                "..azzzzzzzzzzz..",
                "...zzzzzzzzzzz..",
                "....zzzzzzzzzzz.",
                ".....zzzzzzzzzz.",
            ),
        )
        for ((k, c) in heads) headP[k.ordinal] = piece(atlas, "head:$k", c)

        faceP = arrayOfNulls(Face.entries.size)
        val faces = mapOf(
            Face.NEUTRAL to headArt(5,
                "......WW.WWW....",
                "......WK.WWK....",
                ".........WWW....",
                "................",
                ".........KKK....",
            ),
            Face.HAPPY to headArt(5,
                "......KK..KK....",
                ".....K..KK..K...",
                "................",
                "........K...K...",
                ".........KKK....",
            ),
            Face.ANGRY to headArt(6,
                ".....K.....K....",
                "......KK.KK.....",
                "......WK.KW.....",
                "................",
                "........KKKKK...",
                "........KWKWK...",
                ".........KKK....",
            ),
            Face.PANIC to headArt(6,
                ".....WWW.WWW....",
                ".....WKW.WKW....",
                ".....WWW.WWW....",
                "................",
                ".........KK.....",
                "........KRRK....",
                ".........KK.....",
            ),
            Face.BORED to headArt(5,
                "......KK.KKK....",
                "......WK.WWK....",
                "................",
                "................",
                "..........KK....",
            ),
            Face.SLEEP to headArt(4,
                "......KK.KKK....",
                "................",
                "................",
                ".........KK.....",
                "..........C.....",
            ),
            Face.SIDEEYE to headArt(6,
                ".........KKK....",
                "......WW.WWW....",
                "......KW.KWW....",
                ".........WWW....",
                "..........K.....",
                "........KK.K....",
            ),
            Face.SAD to headArt(5,
                ".......K..K.....",
                "......WK.WWK....",
                "......WW.WWWC...",
                "............C...",
                "..........KK....",
                ".........K..K...",
            ),
            Face.FOCUS to headArt(5,
                ".....KKK.KKKK...",
                "......WK.WWK....",
                "................",
                "................",
                ".........KK.....",
                "...........RR...",
            ),
            Face.DEAD to headArt(6,
                ".....K.K.K.K....",
                "......K...K.....",
                ".....K.K.K.K....",
                "................",
                "................",
                ".........KKK....",
                "..........RR....",
            ),
            Face.YAWN to headArt(4,
                "......KK.KKK....",
                "................",
                ".........KKK....",
                "........KRRRK...",
                ".........KKK....",
            ),
            Face.CHEW to headArt(5,
                "......KK..KK....",
                ".....K..KK..K...",
                "................",
                "................",
                ".........OOK....",
                "..........K.....",
            ),
        )
        for ((k, c) in faces) faceP[k.ordinal] = piece(atlas, "face:$k", c)

        hairP = arrayOfNulls(Hair.entries.size)
        val hairs = mapOf(
            Hair.MOP to headArt(9,
                ".....hhhhhh.....",
                "...hhhhhhhhhh...",
                "..jhhhhhhhhhhh..",
                "..jjhhhhhhhhhhh.",
                "..jj............",
                "..j.............",
            ),
            Hair.MOHAWK to headArt(12,
                "...hh...........",
                "....hh..........",
                "....hhh.........",
                ".....hhhh.......",
                ".....hhhhh......",
                "......jjjjj.....",
            ),
            Hair.AFRO to headArt(12,
                ".....hhhhhh.....",
                "...hhhhhhhhhh...",
                "..hhhhhhhhhhhh..",
                ".hhhhhhhhhhhhhh.",
                ".hhhhhhhhhhhhhh.",
                ".jhhhhhhhhhhhhh.",
                ".jjhhh.....hhh..",
                ".jjj............",
                "..jj............",
            ),
            Hair.BALD to headArt(10,
                "......hh........",
                ".....h..h.......",
                "........h.......",
                "................",
                "...h............",
                "..hh............",
                "..jh............",
            ),
            Hair.BEEHIVE to headArt(14,
                "..hhh...........",
                ".hhhhh..........",
                ".hhhhhh.........",
                "..hhhhhh........",
                "..jhhhhhh.......",
                "...jhhhhhhh.....",
                "..jjhhhhhhhhh...",
                "..jjhhhhhhhhhh..",
                "..jj............",
                "..j.............",
            ),
            Hair.SPIKES to headArt(11,
                "....h..h..h.....",
                "....hh.hh.hh....",
                "...hhhhhhhhhhh..",
                "..hhhhhhhhhhhhh.",
                "..jhhhhhhhhhhh..",
                "..jj............",
                "..j.............",
            ),
            Hair.PONYTAIL to headArt(9,
                ".....hhhhhh.....",
                "hhhhhhhhhhhhh...",
                "jjjjhhhhhhhhhh..",
                "...jj...........",
                "...j............",
            ),
            Hair.FRINGE to headArt(5,
                "...hhhh.........",
                "..jha...........",
                "..jha...........",
                "...j............",
            ),
            Hair.CAP to headArt(10,
                "......hhhh......",
                ".....hhhhhh.....",
                "....hhhhhhhh....",
                "jjjjhhhhhhhhh...",
            ),
        )
        for ((k, c) in hairs) hairP[k.ordinal] = piece(atlas, "hair:$k", c)

        hatP = arrayOfNulls(Hat.entries.size)
        val hats = mapOf(
            Hat.TOQUE to headArt(14,
                "...WWWWW........",
                "..WWWWWWW.......",
                "..WWWWWWWw......",
                "...WWWWWw.......",
                "....WWWWw.......",
                "....WWWWWw......",
                "....WWWWWWw.....",
                "...wwwwwwwww....",
            ),
            Hat.TOQUE_FLOP to headArt(13,
                "......WWWWW.....",
                ".....WWWWWWWW...",
                ".....WWWWw.WWW..",
                ".....WWWWw..WW..",
                "....WWWWWw...W..",
                "....WWWWWWw.....",
                "...wwwwwwwww....",
            ),
            Hat.TOQUE_TALL to headArt(15,
                ".....WWWW.......",
                "....WWWWWW......",
                ".....WWWWw......",
                "......WWWw......",
                ".....WWWw.......",
                "....WWWWw.......",
                "....WWWWWw......",
                "....WWWWWWw.....",
                "...wwwwwwwww....",
            ),
            Hat.TOQUE_SQUASH to headArt(11,
                ".....WWWWWWW....",
                "....WWWWWWWWW...",
                "....WWWWWWWw....",
                "...WWWWWWWWw....",
                "...wwwwwwwww....",
            ),
            Hat.VISOR to headArt(10,
                "......RRRR......",
                ".....RRRRRR.....",
                "....RRRRRRRRR...",
                "...rrrrrrrRRRRR.",
            ),
            Hat.TOPHAT to headArt(14,
                ".....ggggg......",
                ".....gggggg.....",
                "....gggggg......",
                "....gggggg......",
                "....RRRRRR......",
                "...gggggggggg...",
                "..gggggggggg....",
            ),
            Hat.ROOKIE to headArt(10,
                ".....YYYYYY.....",
                "...YYYYYYYYY....",
                "..YYYYYYYYYYY...",
                "..OOYYYYYYYYYYYY",
            ),
        )
        for ((k, c) in hats) hatP[k.ordinal] = piece(atlas, "hat:$k", c)

        extraP = arrayOfNulls(Extra.entries.size)
        extraP[Extra.SHADES.ordinal] = piece(
            atlas, "extra:shades",
            headArt(5, ".....KKKKKKKK...", "......KK.KKK...."),
        )
        extraP[Extra.MONOCLE.ordinal] = piece(
            atlas, "extra:monocle",
            headArt(6, "........YYYYY...", "........Y...Y...", "........Y...Y...", "........YYYYY...", "........Y.......", "........Y......."),
        )

        stacheP = arrayOfNulls(Stache.entries.size)
        stacheP[Stache.HANDLEBAR.ordinal] = piece(atlas, "stache:handlebar", headArt(3, "........h....h..", "........hhhhhh.."))
        stacheP[Stache.WALRUS.ordinal] = piece(atlas, "stache:walrus", headArt(2, "........hhhhh...", "........hjhjh...", ".........hhh...."))
    }

    fun register(atlas: Atlas) {
        buildBody(atlas)
        buildHead(atlas)
    }
}
