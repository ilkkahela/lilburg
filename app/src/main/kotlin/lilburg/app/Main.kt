package lilburg.app

import com.badlogic.gdx.Graphics
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration
import lilburg.sim.Incident
import kotlin.system.exitProcess

private const val USAGE = """
lilburg: the enterprise microservice simulator with a burger joint for a dashboard.

  --play                   skip the title screen
  --rps N                  initial load in customers (requests) per second (default 2; +/- in game, hold to keep going)
  --speed N                time-scale step 0..7 (1/40x .. 4x, default 2 = 1/8x)
  --incident SVC:KIND      start with a failure mode; repeatable. KIND = CRASHLOOP | CERT_EXPIRED |
                           POOL_LEAK | GC_PAUSE | THROTTLED | BAD_DEPLOY | DNS | DISK_FULL | POWER_OUTAGE
  --paused                 start in inspection mode (paused)
  --failures               open the failure-mode menu
  --mouse X,Y              (screenshots) pretend the mouse is at virtual pixel X,Y ("flight": on a flying
                           message, "angry": an angry customer, "cross": a cross cook)
  --chaos                  start with the chaos monkey enabled
  --idempotent             start with idempotent stream consumers (I)
  --bulkheads              start with bulkheads on (Q)
  --deadlines              start with deadline propagation (D)
  --rate-limit             start with the ingress rate limiter enabled
  --graph                  show the call graph overlay
  --schema                 open the schema inspector
  --logs                   open the enterprise log viewer (E)
  --log-level LEVEL        its lowest level shown: TRACE | DEBUG | INFO | WARN | ERROR (Shift+E in game)
  --select SVC             start with a station selected (e.g. grill-service)
  --help-overlay           open the in-game help (F1)
  --trace                  start in trace mode (T): customer faces on every message
  --seed N                 random seed
  --screenshot FILE        render for --after seconds, save a PNG and exit
  --after SECONDS          (default 5)
  --press T:KEY[,T:KEY]    (screenshots) press keys T seconds in: libGDX key names, e.g. 12:NUM_0,13:X,14:SHIFT+X
  --record DIR             write every frame to DIR as PNGs until --after seconds (an animation; see --fps, --from)
  --fps N                  (recording) frames per second of game time (default 15; 60 must divide by it)
  --from SECONDS           (recording) start writing frames this far in (default 0)
"""

fun main(args: Array<String>) {
    // The JDK rasterises the crisp fonts; keep AWT headless so it never fights GLFW for the main thread.
    System.setProperty("java.awt.headless", "true")
    var o = LaunchOptions()
    val it = args.iterator()
    try {
        while (it.hasNext()) {
            when (val a = it.next()) {
                "--play" -> o = o.copy(skipTitle = true)
                "--rps" -> o = o.copy(rps = it.next().toDouble())
                "--speed" -> o = o.copy(speedIndex = it.next().toInt())
                "--incident" -> {
                    val (svc, kind) = it.next().split(":", limit = 2)
                    o = o.copy(incidents = o.incidents + (svc to Incident.valueOf(kind.uppercase())))
                }
                "--chaos" -> o = o.copy(chaos = true)
                "--idempotent" -> o = o.copy(idempotent = true)
                "--bulkheads" -> o = o.copy(bulkheads = true)
                "--deadlines" -> o = o.copy(deadlines = true)
                "--press" -> o = o.copy(
                    presses = o.presses + it.next().split(",").map { p ->
                        val (t, k) = p.split(":", limit = 2)
                        Triple(t.toFloat(), k.removePrefix("SHIFT+").uppercase(), k.uppercase().startsWith("SHIFT+"))
                    }.sortedBy { it.first },
                )
                "--rate-limit" -> o = o.copy(rateLimit = true)
                "--graph" -> o = o.copy(graph = true)
                "--schema" -> o = o.copy(schema = true)
                "--logs" -> o = o.copy(logs = true)
                "--log-level" -> o = o.copy(logLevel = LogLevel.valueOf(it.next().uppercase()))
                "--paused" -> o = o.copy(paused = true)
                "--failures" -> o = o.copy(failureMenu = true)
                "--mouse" -> {
                    val v = it.next()
                    o = if (v == "flight" || v == "angry" || v == "cross") {
                        o.copy(mouseOn = v)
                    } else {
                        val (mx, my) = v.split(",").map { n -> n.trim().toFloat() }
                        o.copy(mouse = mx to my)
                    }
                }
                "--select" -> o = o.copy(select = it.next())
                "--help-overlay" -> o = o.copy(help = true)
                "--trace" -> o = o.copy(trace = true)
                "--seed" -> o = o.copy(seed = it.next().toLong())
                "--screenshot" -> o = o.copy(screenshot = it.next())
                "--after" -> o = o.copy(screenshotAfterSec = it.next().toFloat())
                "--record" -> o = o.copy(recordDir = it.next())
                "--fps" -> o = o.copy(recordFps = it.next().toInt())
                "--from" -> o = o.copy(recordFromSec = it.next().toFloat())
                "-h", "--help" -> {
                    println(USAGE.trimIndent())
                    return
                }
                else -> error("unknown argument $a")
            }
        }
    } catch (e: Exception) {
        System.err.println("error: ${e.message}\n${USAGE.trimIndent()}")
        exitProcess(2)
    }

    // Always fullscreen at 1920x1080: exactly 3x the 640x360 pixel art, and the text gets real screen pixels.
    val cfg = Lwjgl3ApplicationConfiguration().apply {
        setTitle("Lil'Burg - Enterprise Microservice Simulator")
        setFullscreenMode(fullHdMode(Lwjgl3ApplicationConfiguration.getDisplayModes(), Lwjgl3ApplicationConfiguration.getDisplayMode()))
        useVsync(true)
        setForegroundFPS(60)
        setIdleFPS(30)
    }
    Lwjgl3Application(LilBurgGame(o), cfg)
}

/**
 * The 1920x1080 display mode (at the desktop's refresh rate if it has one, else the fastest),
 * or the desktop's own mode if the monitor can't do 1920x1080.
 */
fun fullHdMode(modes: Array<Graphics.DisplayMode>, desktop: Graphics.DisplayMode): Graphics.DisplayMode =
    modes.filter { it.width == 1920 && it.height == 1080 }
        .maxWithOrNull(compareBy({ it.refreshRate == desktop.refreshRate }, { it.bitsPerPixel }, { it.refreshRate }))
        ?: desktop
