package mixcarver
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import mixcarver.Stems.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runners.MethodSorters
import java.io.IOException
import java.nio.file.*
import kotlin.math.*

/** Songs split by a computer. Needs PhoneServe from the desktop app's tests running there, and song.mp3 in the app's cache folder. Forgets the computer at the end. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LinkTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun say(s: String) { Log.i("MixTest", s) }
    private lateinit var dir: Path
    private fun ff(vararg a: String) = Tools.run(listOf(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-y") + a, { }, { false })

    @Before fun start() { Tools.prepare(c); dir = Files.createTempDirectory("mixcarver-link") }
    @After fun end() { Exporter.deleteTree(dir) }

    private fun song(name: String, seconds: Int): Path { val f = dir.resolve("$name.wav"); ff("-ss", "40", "-t", "$seconds", "-i", c.cacheDir.path + "/song.mp3", "-ar", "44100", "-ac", "2", "-metadata", "title=$name", f.toString()); return f }
    private fun pcm(f: Path): ShortArray {
        val raw = dir.resolve("raw"); ff("-i", f.toString(), "-f", "s16le", "-ar", "44100", "-ac", "2", raw.toString())
        val b = java.nio.ByteBuffer.wrap(Files.readAllBytes(raw)).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(); return ShortArray(b.remaining()).also { b.get(it) }
    }
    private fun level(a: ShortArray) = 10 * log10(a.sumOf { it.toDouble() * it } / a.size + 1e-9)

    private fun split(f: Path, kind: Kind, cancel: () -> Boolean = { false }, format: Format = Format.FLAC, watch: (Pc, Double) -> Unit = { _, _ -> }): List<Path> {
        val r = Recipe.all(Engine.PC, kind, Quality.NORMAL, format)
        val t = System.nanoTime(); val seen = LinkedHashSet<String>(); var top = 0.0; var back = 0
        Pc(c, cancel).use { pc ->
            val n = Stems.split(pc, listOf(Job(f, r)), false, { Choice.REPLACE }, ::say, { s, p -> seen.add(s.removeSuffix(" · " + f.fileName.toString().substringBeforeLast('.')).removePrefix("Stems 1/1")); if (p < top) back++; top = maxOf(top, p); watch(pc, p) }, { }, cancel)
            assertEquals(1, n)
        }
        say("$kind of ${f.fileName} took %.1f s, went back $back times, said $seen".format((System.nanoTime() - t) / 1e9))
        val out = r.parts().map { p -> Files.walk(dir).use { s -> s.filter { it.fileName.toString().endsWith("($p).${format.name.lowercase()}") }.findFirst().get() } }
        val mix = pcm(f); val parts = out.map { pcm(it) }; val n = minOf(mix.size, parts.minOf { it.size })
        val diff = ShortArray(n) { i -> (mix[i] - parts.sumOf { it[i].toInt() }).coerceIn(-32768, 32767).toShort() }
        say("  lengths ${mix.size} ${parts.map { it.size }}, mix %.1f dB, left over %.1f dB, parts ${parts.map { level(it).roundToInt() }}".format(level(mix), level(diff)))
        assertTrue(parts.all { abs(it.size - mix.size) < 9000 }); assertTrue(level(mix) - level(diff) > 12)
        return out
    }

    @Test fun a_pair() { Pc.forget(); var code = ""; val n = Pc.pair(c, { name, k -> code = k; say("CODE $k with $name"); true }, { false }); assertEquals(6, code.length); assertEquals(n, Pc.name()); say("paired with $n, speed ${Stems.speed(Engine.PC)}") }
    @Test fun b_four() { split(song("Half minute", 30), Kind.FOUR) }
    @Test fun c_whole() { val f = dir.resolve("Whole song.mp3"); Files.copy(Paths.get(c.cacheDir.path, "song.mp3"), f); split(f, Kind.VOCALS, format = Format.MP3) }
    @Test fun d_busy() { split(song("Busy", 10), Kind.VOCALS) }
    @Test fun e_broken() { var cut = false; split(song("Broken", 20), Kind.VOCALS) { pc, p -> if (!cut && p > 0.05) { cut = true; say("cutting the line at $p"); Pc::class.java.getDeclaredField("line").apply { isAccessible = true }.let { (it.get(pc) as Wire.Line).close() } } }; assertTrue(cut) }
    @Test fun f_cancel() { var stop = 0L; try { split(song("Cancelled", 60), Kind.FOUR, { stop != 0L }) { _, p -> if (p >= 0.05 && stop == 0L) stop = System.nanoTime() }; fail() } catch (e: InterruptedException) { say("cancelled after %.1f s".format((System.nanoTime() - stop) / 1e9)) }
        assertFalse(Files.exists(dir.resolve("Stems"))) }
    @Test fun g_stopped() { try { split(song("Stop", 30), Kind.FOUR); fail() } catch (e: IOException) { say("said: ${e.message}"); assertTrue(e.message!!.contains("cancelled on the computer")) } }
    @Test fun h_again() { split(song("After all that", 10), Kind.VOCALS) }
    @Test fun i_stranger() {
        val f = Tools.HOME.resolve("computer.json"); val real = Tools.text(f)
        val field = Pc::class.java.getDeclaredField("read").apply { isAccessible = true }
        Tools.write(f, real.replace(Regex("\"key\":\"[^\"]+\""), "\"key\":\"" + java.util.Base64.getEncoder().encodeToString(ByteArray(32)) + "\"")); field.set(null, false)
        try { Pc(c, { false }).connect(6); fail() } catch (e: IOException) { say("said: ${e.message}") }
        Pc.forget()
        try { Pc(c, { false }).connect(6); fail() } catch (e: IOException) { say("said: ${e.message}") }
    }
}
