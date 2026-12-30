package mixcarver
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import mixcarver.Model.*
import org.junit.*
import org.junit.Assert.*
import java.nio.file.*
import kotlin.math.abs

/** Listen and cut without its screen: plays a quiet two-minute mix for real. */
class CutterTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var dir: Path
    private lateinit var c: Cutter
    private fun ui(f: () -> Unit) { var bad: Throwable? = null; ins.runOnMainSync { try { f() } catch (e: Throwable) { bad = e } }; bad?.let { throw it } }
    private fun say(s: String) { Log.i("MixTest", s) }

    @Before fun start() {
        Tools.prepare(ins.targetContext); dir = Files.createTempDirectory("mixcarver-cut")
        val f = dir.resolve("mix.mp3")
        Tools.run(listOf(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-f", "lavfi", "-i", "sine=f=220:d=120", "-af", "volume=0.05", f.toString()), { }, { false })
        val i = Item(f); Media.read(i) { false }
        ui { c = Cutter(i, f, listOf()) { } }
        val end = System.currentTimeMillis() + 15000
        while (c.known < 11900 && System.currentTimeMillis() < end) Thread.sleep(50)
        assertTrue("picture ${c.known}", c.known >= 11900)
    }
    @After fun end() { ui { c.shut() }; Exporter.deleteTree(dir) }

    @Test fun everything() {
        ui { c.go(30.0); c.toggle() }; Thread.sleep(2500)
        val at = c.line(); say("after 2.5 s it stands at %.2f".format(at)); assertTrue("$at", at in 31.2..32.6)
        ui { c.go(60.0) }; Thread.sleep(1200); assertTrue("a tap plays on", c.player.playing()); assertTrue(c.line() > 60.3)
        ui { c.toggle(); c.go(40.0); c.cut(); c.go(80.0); c.cut() }
        assertEquals(listOf(0.0, 40.0, 80.0), c.rows.map { it.start })
        // One track stops at the next cut
        ui { c.choose(c.rows[1]); c.nudge(-0.1); c.nudge(0.1); c.chosen.fadeOut = 2.0; c.refresh(); c.hearFade() }
        assertTrue("before the fade ${c.line()}", abs(c.line() - 76) < 0.6)
        Thread.sleep(6000); assertFalse("stops at the cut", c.player.playing()); assertEquals(80.0, c.line(), 0.15)
        assertEquals(0.5, c.gain(79.0), 0.01); assertEquals(1.0, c.gain(80.5), 0.0)
        // Dragging pauses and stays paused, both ways
        ui { c.toggle() }; Thread.sleep(500)
        ui { c.grab(c.line()); assertTrue("can be heard", c.scrubbing()) }
        for (k in 0..30) { ui { c.drag(50.0 + k * 0.1) }; Thread.sleep(16) }
        for (k in 30 downTo 0) { ui { c.drag(50.0 + k * 0.1) }; Thread.sleep(16) }
        ui { c.drop() }; assertFalse(c.player.playing()); assertEquals(50.0, c.line(), 0.05)
        // Speed
        ui { c.player.speed(2.0); c.go(10.0); c.toggle() }; Thread.sleep(2500)
        val fast = c.line(); say("at double speed it stands at %.2f".format(fast)); assertTrue("$fast", fast in 12.6..15.4)
        ui { c.toggle(); c.remove(c.rows[1]) }; assertEquals(2, c.rows.size)
        ui { val m = c.accept()!!; assertEquals(80.0, m[1].start, 0.0); assertEquals("Track 2", m[1].title) }
    }
}
