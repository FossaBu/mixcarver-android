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
