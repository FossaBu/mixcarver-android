package mixcarver
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import mixcarver.Stems.*
import org.junit.*
import org.junit.Assert.*
import java.nio.file.*
import kotlin.math.*

/** Splits half a minute of a real song with each engine. Needs song.mp3 in the app's cache folder. */
class StemsTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun say(s: String) { Log.i("MixTest", s) }
    private lateinit var dir: Path
    private lateinit var song: Path

    @Before fun start() {
        Tools.prepare(c); dir = Files.createTempDirectory("mixcarver-stems")
        song = dir.resolve("Half minute.wav")
        Tools.run(listOf(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-ss", "40", "-t", "30", "-i", c.cacheDir.path + "/song.mp3", "-ar", "44100", "-ac", "2", song.toString()), { }, { false })
    }
    @After fun end() { Exporter.deleteTree(dir) }

    private fun pcm(f: Path): ShortArray {
        val raw = dir.resolve("raw")
        Tools.run(listOf(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-y", "-i", f.toString(), "-f", "s16le", "-ar", "44100", "-ac", "2", raw.toString()), { }, { false })
        val b = java.nio.ByteBuffer.wrap(Files.readAllBytes(raw)).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(); return ShortArray(b.remaining()).also { b.get(it) }
    }
    private fun level(a: ShortArray) = 10 * log10(a.sumOf { it.toDouble() * it } / a.size + 1e-9)

    private fun split(engine: Engine, kind: Kind) {
        val r = Recipe.all(engine, kind, Quality.NORMAL, Format.FLAC)
        val need = Stems.missing(listOf(r))
        var t = System.nanoTime()
        if (need.isNotEmpty()) { Stems.install(need, { _, _ -> }, { false }); say("$engine model ${need.sumOf { it.size() } / 1e6} MB in %.1f s".format((System.nanoTime() - t) / 1e9)) }
        Files.write(Paths.get("/proc/self/clear_refs"), "5".toByteArray())
        t = System.nanoTime()
        val n = Stems.split(null, listOf(Job(song, r)), false, { Choice.REPLACE }, ::say, { _, _ -> }, { }, { false })
        val took = (System.nanoTime() - t) / 1e9
        val peak = Files.readAllLines(Paths.get("/proc/self/status")).filter { it.startsWith("VmHWM") || it.startsWith("VmRSS") }
        say("$engine $kind took %.1f s for 30 s, speed ${Stems.speed(engine)}, $peak".format(took))
        assertEquals(1, n)
        val out = Files.walk(dir).use { s -> s.filter { it.toString().endsWith(".flac") }.toArray().map { it as Path } }
        say("made ${out.map { dir.relativize(it) }}")
        assertEquals(r.parts().size, out.size)
        val mix = pcm(song); val parts = out.map { pcm(it) }
        for ((i, p) in parts.withIndex()) say("  ${out[i].fileName} %.1f dB".format(level(p)))
        // Added up, the parts must be the song again, with nothing shifted
        val diff = ShortArray(minOf(mix.size, parts.minOf { it.size })) { i -> (mix[i] - parts.sumOf { it[i].toInt() }).coerceIn(-32768, 32767).toShort() }
        assertTrue("lengths ${mix.size} ${parts.map { it.size }}", parts.all { abs(it.size - mix.size) < 9000 })
        say("  mix %.1f dB, left over %.1f dB".format(level(mix), level(diff)))
        assertTrue(level(mix) - level(diff) > 12)
    }
    @Test fun a_check() { val k = Check(c); k.measure(); say("power ${k.power()}, threads ${Splitter.threads()}, memory ${k.memory} free ${k.free}") }
    @Test fun b_spleeter2() = split(Engine.SPLEETER, Kind.VOCALS)
    @Test fun c_spleeter4() = split(Engine.SPLEETER, Kind.FOUR)
    @Test fun d_demucs() = split(Engine.DEMUCS, Kind.FOUR)
}
