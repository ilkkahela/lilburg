package lilburg.app.gfx

import com.badlogic.gdx.graphics.Color

/** Arcade palette. Single-letter keys are used by the ASCII pixel art below. */
object Pal {
    val BLACK = hex("000000")
    val INK = hex("1a1c2c")
    val WHITE = hex("fff1e8")
    val LIGHT = hex("c2c3c7")
    val GREY = hex("5f574f")
    val RED = hex("ff004d")
    val MAROON = hex("7e2553")
    val ORANGE = hex("ffa300")
    val YELLOW = hex("ffec27")
    val GREEN = hex("00e436")
    val DGREEN = hex("008751")
    val BLUE = hex("29adff")
    val NAVY = hex("1d2b53")
    val PINK = hex("ff77a8")
    val LAVENDER = hex("83769c")
    val SKIN = hex("ffccaa")
    val TAN = hex("d08b5b")
    val BROWN = hex("ab5236")
    val DBROWN = hex("5a2f1d")
    val CYAN = hex("7ff3ff")

    // backgrounds
    val NIGHT = hex("0b0b16")
    val TILE_A = hex("26112a")
    val TILE_B = hex("1c0d20")
    val KTILE_A = hex("1b2236")
    val KTILE_B = hex("151b2b")
    val PANEL = hex("10101c")
    val WOOD = hex("8a4a2a")
    val WOOD_D = hex("5a2f1d")

    val chars: Map<Char, Color> = mapOf(
        'K' to BLACK, 'k' to INK, 'W' to WHITE, 'w' to LIGHT, 'g' to GREY, 'R' to RED, 'r' to MAROON,
        'O' to ORANGE, 'Y' to YELLOW, 'G' to GREEN, 'D' to DGREEN, 'B' to BLUE, 'b' to NAVY, 'P' to PINK,
        'L' to LAVENDER, 'S' to SKIN, 'q' to TAN, 'N' to BROWN, 'n' to DBROWN, 'C' to CYAN,
    )

    fun hex(s: String): Color = Color.valueOf(s)
}

/**
 * Hand-made pixel art. '.' is transparent. The people live in Folks.kt.
 */
object Art {
    // --- appliances (28 x 20) --------------------------------------------------------------
    val GRILL = listOf(
        "............................",
        ".gggggggggggggggggggggggggg.",
        ".gKKKKKKKKKKKKKKKKKKKKKKKKg.",
        ".gKKnnnKKKKKnnnKKKKKnnnKKKg.",
        ".gKnNNNnKKKnNNNnKKKnNNNnKKg.",
        ".gKKnnnKKKKKnnnKKKKKnnnKKKg.",
        ".gKKKKKKKKKKKKKKKKKKKKKKKKg.",
        ".gggggggggggggggggggggggggg.",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        ".wggggggggggggggggggggggggw.",
        ".wgRgOgRgOgRgggggRgOgRgOggw.",
        ".wggggggggggggggggggggggggw.",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        ".wwggggggggggggggggggggggww.",
        ".wwgwwwwwwwwwwwwwwwwwwwwgww.",
        ".wwgwwwwwwwKKKKKKwwwwwwwgww.",
        ".wwgwwwwwwwwwwwwwwwwwwwwgww.",
        ".wwggggggggggggggggggggggww.",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        "..gg....................gg..",
    )
    val CARD_READER = listOf(
        ".........gggggggggg.........",
        "........gwwwwwwwwwwg........",
        "........gwbbbbbbbbwg........",
        "........gwbBBBBBBbwg........",
        "........gwbBYYYBBbwg........",
        "........gwbBYBYYYbwg........",
        "........gwbBYYYBYbwg........",
        "........gwbBBBBBBbwg........",
        "........gwbbbbbbbbwg........",
        "........gwwwwwwwwwwg........",
        "........gwwKKKKKKwwg........",
        "........gwwwwwwwwwwg........",
        "........gwwGwwwwRwwg........",
        ".........gwwwwwwwwg.........",
        "..........gwwwwwwg..........",
        "...........gwwwwg...........",
        "...........gwwwwg...........",
        "...........gwwwwg...........",
        ".........gggggggggg.........",
        "........gggggggggggg........",
    )
    val TICKET_RAIL = listOf(
        "............................",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        ".gggggggggggggggggggggggggg.",
        "..WgW..WgW..WgW..WgW..WgW...",
        "..WWW..WWW..WWW..WWW..WWW...",
        "..WgW..WgW..WRW..WgW..WgW...",
        "..WWW..WWW..WWW..WWW..WWW...",
        "..WgW..WgW..WWW..WgW..WgW...",
        "..WWW..WWW..WgW..WWW..WWW...",
        "............................",
        ".....gggggggggggggggggg.....",
        ".....gwwwwwwwwwwwwwwwwg.....",
        ".....gwKKKKKKKKKKKKKKwg.....",
        ".....gwwwwWWWWWWwwwwwwg.....",
        ".....gwwwwWgggWWwwwwGwg.....",
        ".....gwwwwWWWWWWwwwwwwg.....",
        ".....gggggggggggggggggg.....",
        ".......gg..........gg.......",
        ".......gg..........gg.......",
        "......gggg........gggg......",
    )
    val REGISTER = listOf(
        "............................",
        "........KKKKKKKKKKKK........",
        "........KGGGGGGGGGGK........",
        "........KGKGKGGKGKGK........",
        "........KKKKKKKKKKKK........",
        "...........gggggg...........",
        "......gggggggggggggggg......",
        ".....gwwwwwwwwwwwwwwwwg.....",
        ".....gwRwYwGwRwYwGwwwwg.....",
        ".....gwwwwwwwwwwwwwwwwg.....",
        ".....gwRwYwGwRwYwGwwwwg.....",
        ".....gwwwwwwwwwwwwwwwwg.....",
        ".....gwRwYwGwRwYwGwBBwg.....",
        ".....gwwwwwwwwwwwwwwwwg.....",
        "....gggggggggggggggggggg....",
        "....gYYYYYYYYYYYYYYYYYYg....",
        "....gYYYYYYYwwwwYYYYYYYg....",
        "....gYYYYYYYYYYYYYYYYYYg....",
        "....gggggggggggggggggggg....",
        "............................",
    )
    val HEAT_LAMP = listOf(
        "....RRRRRRRRRRRRRRRRRRRR....",
        "...RrrrrrrrrrrrrrrrrrrrrR...",
        "...RRRRRRRRRRRRRRRRRRRRRR...",
        "....OYOYOYOYOYOYOYOYOYOY....",
        ".....O.O.O.O.O.O.O.O.O......",
        "....O.O.O.O.O.O.O.O.O.O.....",
        ".....O.O.O.O.O.O.O.O.O......",
        "............................",
        "............................",
        "............................",
        "............................",
        "............................",
        "............................",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        ".wggggggggggggggggggggggggw.",
        ".w........................w.",
        ".w........................w.",
        ".w........................w.",
        ".w........................w.",
        ".gg......................gg.",
    )
    val FRYER = listOf(
        ".....gg...........gg........",
        ".....gg...........gg........",
        "......g............g........",
        "..wwwwgwwwww..wwwwwgwwwwww..",
        "..wYYYYYYYYw..wYYYYYYYYYYw..",
        "..wYOYOYYOYw..wYOYYOYOYYOw..",
        "..wwwwwwwwww..wwwwwwwwwwww..",
        ".gggggggggggggggggggggggggg.",
        ".gOOOOOOOOOOOOOOOOOOOOOOOOg.",
        ".gOYOOOOYOOOOOOYOOOOOYOOOOg.",
        ".gggggggggggggggggggggggggg.",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        ".wwggggggggggggggggggggggww.",
        ".wwgwwwwwwwwwwwwwwwwwwwwgww.",
        ".wwgwwRwwwwwwwwwwwwwwRwwgww.",
        ".wwgwwwwwwwwwwwwwwwwwwwwgww.",
        ".wwggggggggggggggggggggggww.",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        ".wwwwwwwwwwwwwwwwwwwwwwwwww.",
        "..gg....................gg..",
    )
    val SODA = listOf(
        "..gggggggggggggggggggggggg..",
        "..gRRRRRRRBBBBBBBBGGGGGGGg..",
        "..gRWWWWRRBWWWWWBBGWWWWWGg..",
        "..gRRRRRRRBBBBBBBBGGGGGGGg..",
        "..gwwwwwwwwwwwwwwwwwwwwwwg..",
        "..gwwwwwwwwwwwwwwwwwwwwwwg..",
        "..ggggKggggggKggggggKggggg..",
        "......K......K......K.......",
        "......R......B......G.......",
        "......R......B......G.......",
        ".....WWW....WWW....WWW......",
        ".....WRW....WBW....WGW......",
        ".....WRW....WBW....WGW......",
        ".....WWW....WWW....WWW......",
        "..gggggggggggggggggggggggg..",
        "..gwwwwwwwwwwwwwwwwwwwwwwg..",
        "..gwgwgwgwgwgwgwgwgwgwgwwg..",
        "..gwwwwwwwwwwwwwwwwwwwwwwg..",
        "..gggggggggggggggggggggggg..",
        "...gg..................gg...",
    )
    val FRIDGE = listOf(
        ".gggggggggggggggggggggggggg.",
        ".gwwwwwwwwwwwwgwwwwwwwwwwwg.",
        ".gwwwwwwwwwwwwgwwwwwwwwwwwg.",
        ".gwwwBBBBBwwwwgwwwwCCCCwwwg.",
        ".gwwBwwwwwBwwwgwwwCwwwwCwwg.",
        ".gwwBBBBBBBwwwgwwwwCCCCwwwg.",
        ".gwwBwwwwwBwwwgwwwwwwwwwwwg.",
        ".gwwBBBBBBBwwwgwwwwwwwwwwwg.",
        ".gwwBwwwwwBwwwgwwwwwwwwwwwg.",
        ".gwwwBBBBBwwwwgwwwwwwwwwwwg.",
        ".gwwwwwwwwwwKKgKKwwwwwwwwwg.",
        ".gwwwwwwwwwwwwgwwwwwwwwwwwg.",
        ".gwwwwwwwwwwwwgwwwwBBBwwwwg.",
        ".gwwwwwwwwwwwwgwwwwBGBwwwwg.",
        ".gwwwwwwwwwwwwgwwwwBBBwwwwg.",
        ".gwwwwwwwwwwwwgwwwwwwwwwwwg.",
        ".gwwwwwwwwwwwwgwwwwwwwwwwwg.",
        ".gggggggggggggggggggggggggg.",
        ".gg......................gg.",
        "............................",
    )
    val BANK = listOf(
        ".............gg.............",
        "...........gggggg...........",
        ".........gggwwwwggg.........",
        ".......gggwwwwwwwwggg.......",
        ".....gggwwwwwYYwwwwwwggg....",
        "...gggggggggggggggggggggggg.",
        "...gwwwwwwwwwwwwwwwwwwwwwwg.",
        "...gggggggggggggggggggggggg.",
        "....ww..ww..ww..ww..ww..ww..",
        "....ww..ww..ww..ww..ww..ww..",
        "....ww..ww..ww..ww..ww..ww..",
        "....ww..ww..ww..ww..ww..ww..",
        "....ww..ww..ww..ww..ww..ww..",
        "....ww..ww..ww..ww..ww..ww..",
        "....ww..ww..ww..ww..ww..ww..",
        "...gggggggggggggggggggggggg.",
        "..gggggggggggggggggggggggggg",
        "..gwwwwwwwwwwwwwwwwwwwwwwwwg",
        "..gggggggggggggggggggggggggg",
        "............................",
    )
    val ASSEMBLY = listOf(
        "............................",
        "..OOOO.....RR........GGGG...",
        ".OOWOOO...RRRR......GGGGGG..",
        ".OOOOOO...RWRR.......GGGG...",
        "............................",
        "..YYYYY........OOOOOOO......",
        "..YYYYY.......OOWOOOOOO.....",
        "..............GGGGGGGGG.....",
        "..............YYYYYYYYY.....",
        "..............nnnnnnnnn.....",
        "..............OOOOOOOOO.....",
        "wwwwwwwwwwwwwwwwwwwwwwwwwwww",
        "wWWWWWWWWWWWWWWWWWWWWWWWWWWw",
        "wggggggggggggggggggggggggggw",
        ".wg......................gw.",
        ".wg......................gw.",
        ".wg.....kkkk....kkkk.....gw.",
        ".wg......................gw.",
        ".wg......................gw.",
        ".gg......................gg.",
    )
    val BAGGING = listOf(
        "............................",
        "....N..N...........N..N.....",
        "....NNNN...........NNNN.....",
        "...NNNNNN.........NNNNNN....",
        "...NNRRNN...WWWW..NNRRNN....",
        "...NNRRNN...WggW..NNRRNN....",
        "...NNNNNN...WWWW..NNNNNN....",
        "...NNNNNN...WggW..NNNNNN....",
        "wwwwwwwwwwwwwwwwwwwwwwwwwwww",
        "wggggggggggggggggggggggggggw",
        "wgKgKgKgKgKgKgKgKgKgKgKgKggw",
        "wggggggggggggggggggggggggggw",
        "wwwwwwwwwwwwwwwwwwwwwwwwwwww",
        ".wg......................gw.",
        ".wg....gggggggggggg......gw.",
        ".wg....gWWWWWWWWWWg......gw.",
        ".wg....gWKKKKKKKKWg......gw.",
        ".wg....gggggggggggg......gw.",
        ".wg......................gw.",
        ".gg......................gg.",
    )
    val COFFEE = listOf(
        "......w.....w.....w.........",
        ".....w.....w.....w..........",
        "......w.....w.....w.........",
        "..gggggggggggggggggggggggg..",
        "..gwwwwwwwwwwwwwwwwwwwwwwg..",
        "..gwRwwwwKKKKKKKKwwwwwGwwg..",
        "..gwwwwwwKGGGGGGKwwwwwwwwg..",
        "..gwwwwwwKKKKKKKKwwwwwwwwg..",
        "..gggggggggggggggggggggggg..",
        "....gKKg..gKKg..gKKg........",
        ".....nn....nn....nn.........",
        ".....n.....n.....n..........",
        "....WWWW..WWWW..WWWW........",
        "....WnnWW.WnnWW.WnnWW.......",
        "....WnnW..WnnW..WnnW........",
        "....WWWW..WWWW..WWWW........",
        "..gggggggggggggggggggggggg..",
        "..gwgwgwgwgwgwgwgwgwgwgwwg..",
        "..gggggggggggggggggggggggg..",
        "...gg..................gg...",
    )
    val CASH_TILL = listOf(
        "..KKKKKK..",
        "..KGGGGK..",
        "..KKKKKK..",
        "....gg....",
        ".gggggggg.",
        ".gwRwYwGg.",
        ".gwwwwwwg.",
        "gggggggggg",
    )

    // --- items (flying between stations) -----------------------------------------------------
    val TICKET = listOf("WWWWW", "WgggW", "WWWWW", "WgggW", "WWWWW", "WgWgW", "WWWWW")
    val TICKET_ZOMBIE = listOf("wwwww", "wgggw", "wwwww", "wgggw", "wwwww", "wgwgw", "wwwww")
    val PATTY = listOf(".nnnnn.", "nNNNNNn", "nNnNnNn", "nNNNNNn", ".nnnnn.")

    /** Raw and frosted, from the fridge to the grill. */
    val FROZEN_PATTY = listOf(".CCCCC.", "CPPWPPC", "CPPPPWC", "CWPPPPC", ".CCCCC.")

    /** A freezer bag of fries, from the fridge to the fryer. */
    val FROZEN_FRIES = listOf("W.W.W", "WWWWW", "CCCCC", "BBBBB", "BCBWB", "BBBBB")

    /** An empty plate: a cache miss coming back. */
    val PLATE = listOf(".wwwww.", "wWWWWWw", ".wwwww.")
    val BURNT = listOf(".kkkkk.", "kKKgKKk", "kKgKKKk", "kKKKgKk", ".kkkkk.")
    val FRIES = listOf("Y.Y.Y", "YYYYY", "RYRYR", "RRRRR", "RWRRR", "RRRRR")
    val CUP = listOf("..W..", ".W...", "WWWWW", "RRRRR", "RWRRR", "RRRRR", ".RRR.")
    val KEY = listOf(".YYY...", "Y...Y..", ".YYYYYY", "....Y.Y")
    val COIN = listOf(".YYY.", "YOYOY", "YYOYY", "YOYOY", ".YYY.")
    val BILL = listOf("GGGGGGG", "GDGGGDG", "GGDDDGG", "GDGGGDG", "GGGGGGG")
    val RECORD = listOf(".BBB.", "BCCCB", "BBBBB", "BCCCB", "BBBBB", "BCCCB", ".BBB.")
    val BURGER = listOf(
        "..OOOOO..",
        ".OOWOOOO.",
        "OOOOOOWOO",
        "GGGGGGGGG",
        "nnnnnnnnn",
        "OOOOOOOOO",
        ".OOOOOOO.",
    )
    val BURGER_GHOST = BURGER.map { row -> row.map { if (it == '.') '.' else 'g' }.joinToString("") }
    val BAG = listOf(".N..N.", ".NNNN.", "NNNNNN", "NNRRNN", "NNRRNN", "NNNNNN", "NNNNNN")
    val MUG = listOf(".W.W.", "W.W..", "WWWW.", "WnnWW", "WnnW.W", "WWWWW.", "WWWW.")
    val ERROR_X = listOf("R...R", ".R.R.", "..R..", ".R.R.", "R...R")
    val FLAME = listOf(
        "...R....",
        "...RR...",
        "..RORR..",
        "..ROOR..",
        ".ROYORR.",
        ".ROYYOR.",
        "RROYYORR",
        "ROYYYYOR",
        "ROYWWYOR",
        ".RYYYYR.",
    )
    val SMOKE = listOf(".ggg.", "ggwgg", "gwggg", "ggggg", ".ggg.")
    val HEART = listOf(".RR.RR.", "RRRRRRR", "RRRRRRR", ".RRRRR.", "..RRR..", "...R...")
    val SKULL = listOf(".WWW.", "WKWKW", "WWWWW", ".WKW.")
    val SPARKLE = listOf("..W..", "..C..", "WCWCW", "..C..", "..W..")
    val RECEIPT = listOf("WWWW", "WggW", "WWWW", "WgWW", "WWWW", "WGGW", "WWWW", "W.W.")
    /** The combo: a stuffed paper bag with fries peeking out. */
    val MEAL = listOf(".Y.Y...", "YYYY...", "NNNNNNN", "NNNNNNN", "NNRRRNN", "NNRYRNN", "NNRRRNN", "NNNNNNN", "nnnnnnn")
    val TOILET_PAPER = listOf(".wWWWW", "wgwWWW", "wgwWWW", ".wWWWW", "....WW", "....W.")
}
