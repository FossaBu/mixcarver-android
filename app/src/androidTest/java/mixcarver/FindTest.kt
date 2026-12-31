package mixcarver

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import java.nio.file.*

/** Searches for playlists, opens one, and saves a song from it. Needs an internet connection. */
class FindTest {
    @Test fun playlists() {
        Tools.prepare(InstrumentationRegistry.getInstrumentation().targetContext)
        val s = YouTube.source("josh woodward", true, Search.all(true))
        assertTrue(s.lists() && s.search && s.mixed())
        YouTube.load(s)
        Log.i("MixTest", "${s.found.size} playlists: ${s.found.take(3)}")
        assertTrue(s.found.size > 5); assertTrue(s.items.isEmpty())
        val p = YouTube.source(s.found.first { "youtube" in it.url }.url)
        assertTrue(p.playlist && !p.lists())
        YouTube.load(p)
        val it = p.items.first { it.duration in 30.0..420.0 }
        val dir = Files.createTempDirectory("mixcarver-find")
        try {
            val o = Exporter.Options().apply { outDir = dir; format = Exporter.Format.SAME }
            val f = Exporter.export(p, it, null, o, HashSet(), { }, { _, _ -> }, { false })[0].file()
            Log.i("MixTest", "saved ${dir.relativize(f)}")
            assertEquals(dir.resolve(Exporter.safe(p.title, 90)), f.parent)
            assertEquals(dir.resolve("Singles"), Exporter.folder(o, YouTube.source("josh woodward")))
        } finally { Exporter.deleteTree(dir) }
    }
}

/** Mixcloud's times and tracklists without times, read on the phone. */
class TracklistSitesTest {
    @Test fun all() {
        Tools.prepare(InstrumentationRegistry.getInstrumentation().targetContext)
        fun read(link: String): Model.Item { val s = YouTube.source(link); YouTube.load(s); return s.items[0].also { i -> YouTube.ensureDetails(i) { false }; Log.i("MixTest", "${i.rawTitle}: using ${i.use} ${i.marks().size}, cut ${i.cut()}, list ${i.tracklist.size}") } }
        val timed = read("https://www.mixcloud.com/CrackMagazine/freedom-in-jazz-mixed-by-leroy-burgess/")
        assertTrue(timed.use == "Mixcloud" && timed.marks().size == 8 && !timed.cut() && Tracklist.text(timed).startsWith("0:00 Grover"))
        val s = YouTube.source("disclosure essential mix 2013", false, listOf(Search.In.MIXCLOUD)); YouTube.load(s)
        val untimed = s.items.filter { it.duration > 3600 }.take(4).map { i -> YouTube.ensureDetails(i) { false }; Log.i("MixTest", "${i.rawTitle}: using ${i.use} ${i.marks().size}, list ${i.tracklist.size}"); i }.firstOrNull { it.tracklist.size > 5 }
        assertTrue("a list without times", untimed != null)
        val rows = arrayListOf(Cutter.Row(null, 0.0, "Host", "Track 1"))
        assertTrue(Tracklist.next(rows, rows[0], untimed!!.tracklist, "Host")); rows.add(Cutter.Row(null, 300.0, "Host", "Track")); assertTrue(Tracklist.next(rows, rows[1], untimed.tracklist, "Host") && rows[1].listed == 1)
        assertTrue(Timestamps.parse("0:00: A - One\n2:59: B - Two\n7:33: C - Three", 900.0, "x").size == 3)
    }
}

/** The first seconds of a song from every site. */
class TasteSitesTest {
    @Test fun all() {
        Tools.prepare(InstrumentationRegistry.getInstrumentation().targetContext)
        val bad = java.util.concurrent.ConcurrentLinkedQueue<String>()
        for (n in Search.all(false)) try { // one after another, as a user would
            val s = YouTube.source("jazz mix", false, listOf(n)); YouTube.load(s)
            val i = s.items.filter { !it.preview && it.duration > 60 }.maxByOrNull { it.duration }!!
            val t = System.nanoTime(); val f = Taste.get(i) { false }; val took = (System.nanoTime() - t) / 1e9
            var bytes = 0L
            val p = Tools.program(Player.decode(Tools.need("ffmpeg").toString(), f, 0.0, 44100, 1)).redirectError(java.io.File("/dev/null")).start()
            p.inputStream.use { x -> val b = ByteArray(65536); while (true) { val k = x.read(b); if (k < 0) break; bytes += k } }
            Log.i("MixTest", "%s: %.1f s to get %.0f s of sound, %d KB, of %s (%.0f s)".format(n, took, bytes / 88200.0, java.nio.file.Files.size(f) / 1000, i.rawTitle, i.duration))
            if (bytes / 88200.0 !in 25.0..31.0) bad.add("$n: ${bytes / 88200.0} s")
        } catch (e: Throwable) { Log.i("MixTest", "$n: $e"); bad.add("$n: $e") }
        assertTrue(bad.toString(), bad.isEmpty())
    }
}

/** Songs from all sites at once. */
class SearchSitesTest {
    @Test fun songs() {
        Tools.prepare(InstrumentationRegistry.getInstrumentation().targetContext)
        val s = YouTube.source("jazz", false, Search.all(false)); val t = System.nanoTime()
        YouTube.load(s)
        Log.i("MixTest", "%d songs in %.1f s, missed %s".format(s.items.size, (System.nanoTime() - t) / 1e9, s.missed))
        for (i in s.items.take(8)) Log.i("MixTest", "${i.site().name()}: ${i.artist} - ${i.title}, ${i.duration}")
        assertNull(s.missed); assertEquals(4, s.items.take(4).map { it.site().name() }.distinct().size)
        val n = s.items.size; val fresh = Search.add(s, Search.look(s))
        Log.i("MixTest", "$fresh more, ${s.asked}, missed ${s.missed}")
        assertTrue(fresh > 15 && s.items.size == n + fresh && s.items.last().index == s.items.size && Search.goesOn(s))
        val m = s.items.first { it.site().name() == "Mixcloud" }
        YouTube.ensureDetails(m) { false }
        assertTrue(m.detailed); assertNotNull(YouTube.small(m))
    }
}
