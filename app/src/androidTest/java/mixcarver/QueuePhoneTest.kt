package mixcarver

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import mixcarver.Model.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runners.MethodSorters
import java.nio.file.*

/** The queue on the phone. z_computer needs PhoneServe from the desktop app's tests running on a computer, and forgets that computer at the end. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class QueuePhoneTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun say(s: String) { Log.i("MixTest", s) }
    private lateinit var dir: Path
    private fun <T> ui(f: () -> T): T { var r: Result<T>? = null; InstrumentationRegistry.getInstrumentation().runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun until(what: String, seconds: Int, f: () -> Boolean) { val end = System.nanoTime() + seconds * 1_000_000_000L; while (!ui(f)) { assertTrue("$what took too long. ${ui { Work.label }}", System.nanoTime() < end); Thread.sleep(100) } }
    private fun tone(name: String, hz: Int, s: Int): Item {
        val f = dir.resolve("$name.mp3")
        Tools.run(listOf(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-y", "-f", "lavfi", "-i", "sine=f=$hz:d=$s", "-metadata", "title=$name", "-metadata", "artist=Queue", f.toString()), { }, { false })
        return Item(f).also { i -> Media.read(i) { false }; i.checked = true }
    }

    @Before fun start() { until("starting", 60) { State.ready }; dir = Files.createTempDirectory("mixcarver-queue"); ui { Prefs.fileDir = dir.resolve("out").toString(); Prefs.queueAuto = false; Later.act { it.remove(it.all()) } } }
    @After fun end() { Exporter.deleteTree(dir) }

    private fun add(vararg i: Item) { val s = Source.files(); s.items = ArrayList(i.toList()); ui { Later.put(Later.queue!!, Save.Plan(s), listOf()) }; assertTrue(i.none { it.checked }) }

    @Test fun a_kept_and_done() {
        val mix = tone("Mix", 300, 60); mix.lists["By hand"] = arrayListOf(Mark(0.0, "A", "One"), Mark(20.0, "B", "Two"), Mark(40.0, "C", "Three")); mix.use = "By hand"; mix.cutChoice = true; mix.marks()[1].on = false
        val one = tone("Single", 400, 5); val gone = tone("Gone", 500, 5)
        add(mix, one, gone)
        mix.marks()[0].title = "Changed later"; Files.delete(gone.file)
        assertEquals(3, ui { Later.waiting })
        assertTrue(ui { Later.start(c) })
        until("the queue", 60) { !Work.busy }
        val q = Later.queue!!; say(ui { Work.done!!.text } + " | " + q.all().map { "${it.name} ${it.what} ${it.state} ${it.why}" })
        assertEquals(listOf(Queue.State.DONE, Queue.State.DONE, Queue.State.FAILED), q.all().map { it.state })
        val files = Files.walk(dir.resolve("out")).use { s -> s.filter { Files.isRegularFile(it) }.map { it.fileName.toString() }.sorted().toArray().toList() }
        say("files $files"); assertTrue(files.any { it.toString().contains("One") } && files.any { it.toString().contains("Three") } && files.none { it.toString().contains("Two") || it.toString().contains("Changed") } && files.any { it.toString().contains("Single") })
    }

    @Test fun b_many() {
        val one = tone("Many", 300, 2); val s = Source.files(); s.items = ArrayList((0 until 500).map { n -> Item(one.file).also { it.detailed = true; it.checked = true; it.title = "Song $n"; it.artist = "Many"; it.duration = 2.0 } })
        val t = System.nanoTime(); ui { Later.put(Later.queue!!, Save.Plan(s), listOf()) }; val ms = (System.nanoTime() - t) / 1_000_000
        say("500 songs added in $ms ms"); assertTrue(ms < 3000); assertEquals(500, Later.queue!!.open())
        // stopped in the middle, then the rest later
        assertTrue(ui { Later.start(c) }); until("some", 60) { Later.queue!!.open() < 480 }; ui { Work.stop() }; until("stopping", 20) { !Work.busy }
        val left = Later.queue!!.open(); say("$left left after stopping"); assertTrue(left in 300..480)
        assertEquals(500 - left, Files.list(dir.resolve("out")).use { l -> l.filter { it.toString().endsWith(".mp3") }.count().toInt() })
    }

    @Test fun z_computer() {
        Pc.forget(); val n = Pc.pair(c, { _, _ -> true }, { false }); say("paired with $n")
        val song = tone("For the computer", 300, 12); song.stems.on = true; song.stems.recipe = Stems.Recipe.all(Stems.Engine.PC, Stems.Kind.VOCALS, Stems.Quality.NORMAL, Stems.Format.FLAC)
        add(song); assertFalse(ui { Work.busy })
        ui { Later.auto(true) }
        assertNotNull("planned", c.getSystemService(android.app.job.JobScheduler::class.java).getPendingJob(7))
        val t = System.nanoTime(); assertTrue("found", Later.seek(30)); say("found after ${(System.nanoTime() - t) / 1_000_000} ms")
        until("the queue", 80) { !Work.busy }
        say(ui { Work.done!!.text }); assertEquals(Queue.State.DONE, Later.queue!!.all()[0].state)
        Thread.sleep(500); assertNull("no longer planned", c.getSystemService(android.app.job.JobScheduler::class.java).getPendingJob(7))
        // away, here because its key is wrong: the song is saved, and its stems wait
        val f = Tools.HOME.resolve("computer.json"); Tools.write(f, Tools.text(f).replace(Regex("\"key\":\"[^\"]+\""), "\"key\":\"" + java.util.Base64.getEncoder().encodeToString(ByteArray(32)) + "\""))
        Pc::class.java.getDeclaredField("read").apply { isAccessible = true }.set(null, false)
        ui { Later.auto(false) }
        val two = tone("Away", 300, 5); two.stems.on = true; two.stems.recipe = song.stems.recipe; add(two); ui { Later.start(c) }
        until("without it", 80) { !Work.busy }; say(ui { Work.done!!.text }); assertEquals(Queue.State.SAVED, Later.queue!!.all().last().state)
        Pc.forget(); ui { Later.start(c) }; until("none", 20) { !Work.busy }; say(ui { Work.done!!.text }); assertEquals(Queue.State.SAVED, Later.queue!!.all().last().state)
    }
}
