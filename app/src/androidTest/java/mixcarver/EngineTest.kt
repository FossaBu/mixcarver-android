package mixcarver

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import mixcarver.Model.*
import org.junit.*
import org.junit.Assert.*
import java.nio.file.*

/** Runs the real programs on the phone. Needs an internet connection for the link tests. */
class EngineTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun say(s: String) { Log.i("MixTest", s) }
    private lateinit var dir: Path

    @Before fun start() {
        val t = System.nanoTime()
        Tools.prepare(c)
        say("prepare %.1f s, yt-dlp %s".format((System.nanoTime() - t) / 1e9, Tools.version()))
        dir = Files.createTempDirectory("mixcarver-test")
    }
    @After fun end() { Exporter.deleteTree(dir) }

    private fun ffmpeg(vararg a: String) = Tools.run(listOf(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-y") + a, { }, { false })

    /** Four tones of 30 seconds each, tagged, with a cue sheet next to it. */
    private fun mix(name: String = "mix.mp3"): Path {
        val f = dir.resolve(name)
        ffmpeg("-f", "lavfi", "-i", "sine=f=220:d=30", "-f", "lavfi", "-i", "sine=f=440:d=30", "-f", "lavfi", "-i", "sine=f=660:d=30", "-f", "lavfi", "-i", "sine=f=880:d=30",
            "-filter_complex", "[0][1][2][3]concat=n=4:v=0:a=1", "-ac", "2", "-ar", "44100", "-metadata", "title=Test mix", "-metadata", "artist=Someone", f.toString())
        Tools.write(dir.resolve("mix.cue"), "FILE \"$name\" MP3\n" + (0..3).joinToString("") { "TRACK 0${it + 1} AUDIO\nTITLE \"T${it + 1}\"\nPERFORMER \"A${it + 1}\"\nINDEX 01 0${it / 2}:${if (it % 2 == 0) "00" else "30"}:00\n" })
        return f
    }

    @Test fun cutWithFades() {
        val i = Item(mix()); Media.read(i) { false }
        assertEquals("Test mix", i.title); assertEquals(120.0, i.duration, 0.3); assertEquals(4, i.marks().size); assertEquals("T3", i.marks()[2].title)
        i.cutChoice = true
        i.marks()[1].fadeIn = 3.0; i.marks()[3].fadeOut = 5.0
        val s = Source.files(); s.items.add(i)
        for (format in Exporter.Format.entries) {
            val o = Exporter.Options(); o.outDir = dir.resolve(format.name); o.format = format; o.full = true
            val t = System.nanoTime()
            val out = Exporter.export(s, i, null, o, HashSet(), ::say, { _, _ -> }, { false })
            say("cut $format %.1f s: ${out.map { it.file().fileName }}".format((System.nanoTime() - t) / 1e9))
            assertEquals(4, out.size)
            out.forEach { assertEquals(30.0, Media.length(it.file()) { false }, 0.1) }
            val back = Item(out[3].file()); Media.read(back) { false }
            assertEquals("T4", back.title); assertEquals("A4", back.artist); assertEquals("Test mix", back.album)
            assertTrue(Files.exists(o.last.resolve("Test mix.cue")))
        }
    }

    private fun link(url: String): Source { val s = YouTube.source(url)!!; val t = System.nanoTime(); YouTube.load(s); say("load $url %.1f s: ${s.title}, ${s.items.size}".format((System.nanoTime() - t) / 1e9)); return s }
    private fun get(s: Source, i: Item, format: Exporter.Format): Path {
        val o = Exporter.Options(); o.outDir = dir.resolve("links"); o.format = format; o.square = true
        val t = System.nanoTime(); var said = ""
        val f = Exporter.export(s, i, null, o, HashSet(), ::say, { m, _ -> said = m }, { false })[0].file()
        say("saved ${f.fileName} ${Files.size(f)} bytes in %.1f s".format((System.nanoTime() - t) / 1e9))
        val b = Item(f); Media.read(b) { false }; assertNotNull("cover", b.art); assertTrue(b.duration > 10)
        return f
    }
    @Test fun youtubeSearchAndSave() { val s = link("Josh Woodward Let It In"); assertTrue(s.items.size > 3); get(s, s.items[0], Exporter.Format.MP3_320); get(s, s.items[0].also { it.edited = true }, Exporter.Format.SAME) }
    @Test fun bandcampAlbum() { val s = link("https://joshwoodward.bandcamp.com/album/the-wake"); assertTrue(s.album); get(s, s.items[0], Exporter.Format.MP3_320) }
    @Test fun lockedSite() { try { link("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"); fail() } catch (e: Trouble) { say(e.title); assertTrue(e.title.startsWith("Locked")) } }
    @Test fun deezer() { val b = Deezer.find("Daft Punk", "One More Time", true); assertNotNull(b); say("deezer ${b!!.size}") }
    @Test fun update() { say(Tools.update({ m, _ -> say(m) }, { false })) }
}
