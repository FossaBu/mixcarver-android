package mixcarver

import android.app.Application
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.*
import android.util.LruCache
import android.graphics.Bitmap
import androidx.compose.runtime.*
import mixcarver.Model.*
import java.io.IOException
import java.nio.file.*
import java.util.concurrent.*
import kotlin.reflect.KProperty

class MixcarverApp : Application() {
    override fun onCreate() { super.onCreate(); State.start(this) }
}

/** The settings. Links and files each keep their own folder, format and square pictures, because what suits one rarely suits the other. */
internal object Prefs {
    lateinit var p: SharedPreferences
    class Flag(private val usual: Boolean) { private var s: MutableState<Boolean>? = null
        private fun st(k: String) = s ?: mutableStateOf(p.getBoolean(k, usual)).also { s = it }
        operator fun getValue(o: Any?, k: KProperty<*>) = st(k.name).value
        operator fun setValue(o: Any?, k: KProperty<*>, v: Boolean) { st(k.name).value = v; p.edit().putBoolean(k.name, v).apply() } }
    class Text(private val usual: () -> String) { private var s: MutableState<String>? = null
        private fun st(k: String) = s ?: mutableStateOf(p.getString(k, null) ?: usual()).also { s = it }
        operator fun getValue(o: Any?, k: KProperty<*>) = st(k.name).value
        operator fun setValue(o: Any?, k: KProperty<*>, v: String) { st(k.name).value = v; p.edit().putString(k.name, v).apply() } }
    class Choice<E : Enum<E>>(private val all: List<E>, private val usual: E) { private var s: MutableState<E>? = null
        private fun st(k: String) = s ?: mutableStateOf(all.firstOrNull { it.name == p.getString(k, null) } ?: usual).also { s = it }
        operator fun getValue(o: Any?, k: KProperty<*>) = st(k.name).value
        operator fun setValue(o: Any?, k: KProperty<*>, v: E) { st(k.name).value = v; p.edit().putString(k.name, v.name).apply() } }

    enum class Look(val label: String) { DARK("Dark"), LIGHT("Light"), PHONE("Same as the phone") }
    var look by Choice(Look.entries, Look.DARK)

    /** The Download folder is the only one where every app may keep music and cue sheets side by side. */
    val home: String get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path + "/Mixcarver"
    var linkDir by Text { home }
    var fileDir by Text { home }
    var linkFormat by Choice(Exporter.Format.entries, Exporter.Format.MP3_320)
    var fileFormat by Choice(Exporter.Format.entries, Exporter.Format.SAME)
    var linkSquare by Flag(true)
    var fileSquare by Flag(false)
    var art by Choice(Cover.Mode.entries, Cover.Mode.OWN)
    var pattern by Text { "{nn} - {artist} - {title}" }
    var split by Flag(true)
    var full by Flag(false)
    /** Words look for playlists, not songs. */
    var findLists by Flag(false)
    /** The sites that aren't searched. */
    var searchOff by Text { "" }
    var skip by Flag(true)

    var engine by Choice(Stems.Engine.entries, Stems.Engine.DEMUCS)
    /** Whether the user has seen the comparison and chosen. */
    var engineChosen by Flag(false)
    var kind by Choice(Stems.Kind.entries, Stems.Kind.FOUR)
    var quality by Choice(Stems.Quality.entries, Stems.Quality.NORMAL)
    var stemFormat by Choice(Stems.Format.entries, Stems.Format.FLAC)
    var folders by Choice(Stems.Folders.entries, Stems.Folders.ONE)
    /** The computer only counts once one is connected. */
    val engines get() = Stems.Engine.entries.filter { it != Stems.Engine.PC || Pc.name() != null }
    /** The queue starts by itself once the computer answers. Otherwise only when the user says so. */
    var queueAuto by Flag(false)
    var pauseLow by Flag(true)
    var onlyCharging by Flag(false)
}

/** The songs and links on the list, and everything that is done with them. The same data as in the Windows app, so screens watch [tick] to know when to look again. */
internal object State {
    lateinit var app: Application; private set
    var tick by mutableIntStateOf(0); private set
    fun touch() { tick++ }
    var visible = false

    val files: Source = Source.files()
    val sources = mutableStateListOf<Source>()
    var current by mutableStateOf<Source?>(null)
    /** What to look for in the open list. */
    var sift by mutableStateOf("")
    var shift by mutableDoubleStateOf(0.0)
    var ready by mutableStateOf(false); private set
    var broken by mutableStateOf<String?>(null); private set
    /** A line that shows for a moment. */
    var toast by mutableStateOf<String?>(null)
    var cutter: Cutter? = null

    val main = Handler(Looper.getMainLooper())
    val pool: ExecutorService = Executors.newFixedThreadPool(4) { Thread(it, "pool").apply { isDaemon = true } }
    private val names: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "names").apply { isDaemon = true } }
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "autosave").apply { isDaemon = true } }
    private var session: Session? = null

    fun start(a: Application) {
        app = a
        Prefs.p = a.getSharedPreferences("settings", Context.MODE_PRIVATE)
        Tools.home(a)
        Stems.folders = Prefs.folders
        recent()
        session = Session.open()
        restore()
        Later.open()
        pool.execute {
            Tools.sweep()
            try { Tools.prepare(a); main.post { ready = true; read(files.items.filter { !it.detailed && it.error == null }); current?.let { show(it) } } }
            catch (e: IOException) { main.post { broken = e.message ?: e.toString() } }
        }
    }

    // ------------------------------------------------------------------ keeping the work

    private var written = ""

    fun hasWork() = sources.any { !it.items.isNullOrEmpty() }

    private fun work(pics: MutableMap<String, ByteArray>): String {
        val m = LinkedHashMap<String, Any?>()
        val all = sources.filter { !it.items.isNullOrEmpty() }
        m["version"] = 1
        m["current"] = all.indexOf(current)
        m["shift"] = shift
        m["sources"] = all.map { Session.source(it, cutter?.item, cutter?.draft(), pics) }
        return Json.write(m)
    }

    /** Hands the work over for saving if anything changed. */
    fun autosave() {
        val s = session ?: return
        val pics = HashMap<String, ByteArray>()
        val now = try { work(pics) } catch (e: ConcurrentModificationException) { return } // something is being read right now; the next round gets it
        if (now == written) return
        written = now
        writer.execute { try { s.write(now, pics) } catch (e: IOException) { written = ""; Work.log("Couldn't autosave: ${e.message}") } }
    }
    private val every = object : Runnable { override fun run() { autosave(); main.postDelayed(this, 3000) } }

    private fun restore() {
        val s = session ?: return
        Heard.dir = s.songs()
        val m = try { s.read() } catch (e: IOException) { Work.log("Your work from last time couldn't be read: ${e.message}"); null }
        if (m != null) {
            var at: Source? = null
            val wanted = (m["current"] as? Double)?.toInt() ?: -1
            Session.maps(m["sources"]).map { s.source(it) }.forEachIndexed { n, b ->
                val put = if (b.local) { files.items.addAll(b.items); files } else b
                if (b.local) { if (files.items.isNotEmpty()) sources.add(0, files) }
                else { val i = sources.indexOfFirst { it.url == b.url && it.wantedId == b.wantedId }; if (i >= 0) sources[i] = b else sources.add(b) }
                if (n == wanted) at = put
            }
            (m["shift"] as? Double)?.let { shift = it.coerceIn(-120.0, 120.0) }
            current = at?.takeIf { it in sources }
        }
        main.postDelayed(every, 3000)
    }

    /** Forgets files, edits and downloads made for listening. Links stay, and so does everything that was saved. */
    fun clear() {
        val copies = Tools.HOME.resolve("files")
        files.items.clear(); sources.remove(files)
        val links = sources.map { o -> Source(o.url, o.title).also { it.search = o.search; it.playlist = o.playlist; it.wantedId = o.wantedId } }
        sources.clear(); sources.addAll(links)
        current = null; shift = 0.0; written = ""
        writer.execute { try { session?.clear(); session?.songs()?.let { Files.createDirectories(it) } } catch (e: IOException) { Work.log("Your work couldn't be cleared: ${e.message}") }; Exporter.deleteTree(copies) }
        touch()
    }

    // ------------------------------------------------------------------ links

    private const val RECENT = 20

    private fun recent() {
        for (i in 0 until RECENT) {
            val p = (Prefs.p.getString("recent$i", null) ?: break).split("\n", limit = 3)
            if (p.size < 3) continue
            sources.add(Source(p[0], p[2]).apply { search = Search.of(p[0]) != null; playlist = p[0].contains("list="); wantedId = p[1].ifEmpty { null } })
        }
    }
    fun saveRecent() {
        val e = Prefs.p.edit(); val l = sources.filter { !it.local }
        for (i in 0 until RECENT) if (i < l.size) e.putString("recent$i", l[i].url + "\n" + (l[i].wantedId ?: "") + "\n" + l[i].title.take(200).replace('\n', ' ')) else e.remove("recent$i")
        e.apply()
    }

    /** Takes a link, or words to search for. Text shared by other apps may have words around the link. */
    fun add(text: String): Boolean {
        val link = Regex("https?://\\S+").find(text)?.value
        val s = YouTube.source(link ?: text, Prefs.findLists, Search.on(Prefs.findLists, Prefs.searchOff)) ?: return false
        val old = sources.firstOrNull { it.url == s.url && it.wantedId == s.wantedId }
        if (old != null) sources.remove(old)
        val put = old ?: s
        sources.add(if (sources.firstOrNull() === files) 1 else 0, put)
        saveRecent()
        show(put)
        return true
    }

    fun drop(s: Source) {
        if (s.local) { remove(files.items.toList()); return }
        sources.remove(s); saveRecent()
        if (current === s) current = sources.firstOrNull()?.also { show(it) }
        touch()
    }

    /** Puts an entry on the screen, and loads it if that hasn't been done. */
    fun show(s: Source) {
        if (s !== current) { Start.stop(); sift = "" }
        current = s
        if (s.items != null) { if (s.restored) { s.restored = false; names(s) }; touch(); return }
        if (s.loading || !ready) { touch(); return }
        s.loading = true; s.error = null
        val began = System.nanoTime()
        Work.log("Reading ${s.url}")
        pool.execute {
            var bad: Trouble? = null
            try { YouTube.load(s) } catch (e: Throwable) { bad = e as? Trouble ?: Trouble.of(s.site(), s.list, e.message) }
            main.post {
                s.loading = false; s.error = bad
                if (bad != null) {
                    s.title = bad.title + (if (s.search) ": " + s.title.replaceFirst(Regex("^(Nothing found: )?(Search|Playlists): "), "") else if (s.wantedId != null) " (${s.wantedId})" else if (s.site().youtube() || bad.title.contains(s.site().name())) "" else " (${s.site().name()})")
                    Work.log("Couldn't load ${s.url}: ${bad.why}")
                } else { Work.log("Found ${if (s.lists()) count(s.found.size, "playlist") else count(s.items.size, "song")} in ${(System.nanoTime() - began) / 1_000_000_000} s."); names(s) }
                saveRecent(); touch()
            }
        }
        touch()
    }

    /** Adds the next results of a search to the end of the list. */
    fun more(s: Source) {
        if (s.more || !Search.goesOn(s)) return
        s.more = true; touch()
        val had = s.items
        pool.execute {
            var bad: Trouble? = null; var b: Search.Batch? = null
            try { b = Search.look(s) } catch (e: Throwable) { bad = e as? Trouble ?: Trouble.of(s.site(), null, e.message) }
            main.post {
                s.more = false
                if (s.items === had) {
                    val got = b
                    if (got != null) { val n = Search.add(s, got); Work.log("Found $n more for ${s.title}."); if (n == 0) toast = "There are no more results." }
                    else { Work.log("Couldn't get more for ${s.title}: ${bad?.why}"); toast = bad?.why }
                }
                touch()
            }
        }
    }

    /** Fills in the names a site left out of its list, while the list stays open. */
    private fun names(s: Source) {
        if (s.search || s.site().youtube() || s.items.all { it.detailed }) return
        names.execute { try { YouTube.names(s, { it -> main.post { it.moveStems(cutting(it)); touch() } }, { current !== s }) } catch (e: InterruptedException) { } }
    }

    /** Why the details of a song couldn't be read. */
    val unread = HashMap<Item, Trouble>()

    /** Tags and timestamps take a second or two to fetch, so this only happens for a song the user opens. */
    fun details(it: Item, wanted: () -> Boolean) {
        if (it.file != null || it.detailed || !ready) return
        unread.remove(it)
        pool.execute {
            if (!wanted()) return@execute
            var bad: Exception? = null
            try { YouTube.ensureDetails(it) { !wanted() && !Work.busy } } catch (e: Exception) { bad = e }
            main.post {
                if (it.detailed) it.moveStems(cutting(it))
                else if (bad != null && bad !is InterruptedException) unread[it] = bad as? Trouble ?: Trouble.of(it.site(), null, bad.message)
                touch()
            }
        }
    }

    // ------------------------------------------------------------------ files

    private const val LIMIT = 5000

    fun add(paths: List<Path>) {
        val found = Media.collect(paths, LIMIT)
        main.post {
            if (found.isEmpty()) { toast = "No audio files found there."; return@post }
            val have = files.items.map { it.file }.toSet()
            val fresh = found.filter { it !in have }.map { Item(it) }
            files.items.addAll(fresh)
            if (files !in sources) sources.add(0, files)
            current = files
            if (fresh.isEmpty()) toast = "Those files are already on the list."
            read(fresh); touch()
        }
    }

    /** Reads tags and timestamps in the background, a few files at a time. */
    private fun read(l: List<Item>) {
        if (!ready) return
        for (it in l) pool.execute {
            try { Media.read(it) { false } } catch (e: Exception) { it.error = e.message ?: e.toString() }
            main.post { if (it.error == null) session?.reapply(it) else it.checked = false; touch() }
        }
    }

    fun remove(gone: List<Item>) {
        if (Work.busy) { toast = "Wait until the work has finished."; return }
        files.items.removeAll(gone.toSet())
        val copies = Tools.HOME.resolve("files")
        pool.execute { for (i in gone) if (i.file.startsWith(copies)) Exporter.deleteTree(i.file.parent) }
        if (files.items.isEmpty()) { sources.remove(files); if (current === files) current = sources.firstOrNull()?.also { show(it) } }
        touch()
    }

    // ------------------------------------------------------------------ cutting and ticks

    fun cutting(i: Item) = i.cut() && Prefs.split
    /** The parts of an entry that will be saved, or the song itself. */
    fun picks(i: Item): List<Stems.Pick> = if (cutting(i)) i.marks().filter { it.on }.map { it.stems } else listOf(i.stems)

    fun check(i: Item, on: Boolean) {
        if (i.file != null && !i.detailed) return
        if (i.locked) { toast = "This song is locked by its site, so it can't be saved."; return }
        i.checked = on
        if (on && i.preview) toast = "Only a short preview of this song is available."
        touch()
    }
    fun check(i: Item, m: Mark, on: Boolean) {
        if (on && !i.checked) { i.marks().forEach { it.on = false }; i.checked = true } // only the ones ticked from here on
        m.on = on
        if (!on) m.stems.on = false
        if (i.marks().none { it.on }) { i.checked = false; i.marks().forEach { it.on = true } }
        i.edited = true; touch()
    }

    fun setMarks(i: Item, m: List<Mark>, name: String) {
        i.lists[name] = ArrayList(m)
        i.use = name; i.cutChoice = true; i.edited = true
        i.moveStems(cutting(i)); touch()
    }

    /** Takes a cue sheet or any text with timestamps. */
    fun useText(i: Item, text: String, name: String): Boolean {
        val m = ArrayList(Media.cue(text).values.firstOrNull { it.size >= 2 } ?: Timestamps.parse(text, i.duration, i.by()))
        m.removeIf { i.duration > 0 && it.start >= i.duration - 1 }
        for (x in m) if (x.artist.isNullOrBlank()) x.artist = i.by()
        if (m.size < 2) return false
        setMarks(i, m, name); return true
    }

    fun addMark(i: Item, after: Mark?) {
        if (i.marks().isEmpty()) { setMarks(i, listOf(Mark(0.0, i.artist, "Track 1"), Mark(Math.floor(i.duration / 2), i.artist, "Track 2")), "By hand"); return }
        val ms = i.marks(); val r = if (after == null) ms.size - 1 else ms.indexOf(after)
        val from = ms[r].start; val to = if (r + 1 < ms.size) ms[r + 1].start else i.duration
        ms.add(r + 1, Mark(Math.floor((from + to) / 2), ms[r].artist, "New track"))
        i.edited = true; touch()
    }
    fun removeMark(i: Item, m: Mark) { i.marks().remove(m); i.edited = true; if (i.marks().isEmpty()) i.cutChoice = false; touch() }

    /** Chooses an engine for new songs and for all that are on the list already. */
    fun engine(e: Stems.Engine) {
        Prefs.engine = e; Prefs.engineChosen = true
        if (Prefs.kind !in e.kinds()) Prefs.kind = Stems.Kind.FOUR
        change(e) { true }
    }
    /** Without a computer, songs that were meant for it are split on the phone. */
    fun disconnect() {
        Pc.forget()
        if (Prefs.engine == Stems.Engine.PC) { Prefs.engine = Stems.Engine.DEMUCS; Prefs.engineChosen = false }
        change(Stems.Engine.DEMUCS) { it == Stems.Engine.PC }
    }
    private fun change(e: Stems.Engine, which: (Stems.Engine) -> Boolean) {
        for (s in sources + files) for (i in s.items.orEmpty().toList()) for (p in listOf(i.stems) + i.lists.values.flatten().map { it.stems }) p.recipe?.let { if (which(it.engine())) p.recipe = it.with(e) }
        touch()
    }

    /** Something about stems changed. A song has to be saved before it can be split, so switching stems on ticks it. A whole file on this phone can be split as it is. */
    fun stemsChanged(i: Item, m: Mark?, p: Stems.Pick) {
        if (p.on) { if (m != null && !(m.on && i.checked)) check(i, m, true); if (m != null || i.file == null) { if (!i.locked) i.checked = true } }
        touch()
    }

    // ------------------------------------------------------------------ pictures

    private val small = LruCache<Any, Bitmap>(200)
    private val art = Executors.newFixedThreadPool(3) { Thread(it, "pictures").apply { isDaemon = true } }

    /** The picture of a song or track for the lists, if it is there. Asks for it otherwise. */
    fun picture(i: Item, m: Mark?, size: Int): Bitmap? {
        val cover = m?.cover ?: i.cover
        if (cover.missing(i, m, Prefs.art) && !cover.searching && cover.pick != Cover.Pick.CUSTOM) { cover.searching = true; art.execute { cover.find(i, m, Prefs.art); cover.searching = false; main.post { touch() } } }
        if (i.file == null && i.thumb == null && !i.thumbAsked) { i.thumbAsked = true; art.execute { try { i.thumb = YouTube.small(i) } catch (e: InterruptedException) { }; if (i.thumb != null) main.post { touch() } } }
        val b = cover.image(i, m, Prefs.art, size > 200) ?: return null
        val key = System.identityHashCode(b).toLong() shl 12 or size.toLong()
        return small.get(key) ?: Pics.read(b, size)?.also { small.put(key, it) }
    }
    fun large(i: Item) { if (i.file == null && i.art == null && !i.artAsked) { i.artAsked = true; art.execute { try { YouTube.art(i) } catch (e: InterruptedException) { }; main.post { touch() } } } }

    /** Searches Deezer for every song of the list that has no picture yet, or for all of them. */
    fun findArt(s: Source, mode: Cover.Mode, replace: Boolean) {
        val all = s.items.filter { it.file == null || it.detailed }.flatMap { i -> if (cutting(i)) i.marks().map { i to it } else listOf<Pair<Item, Mark?>>(i to null) }
        if (replace) for ((i, m) in all) if (m == null && i.cover.pick == Cover.Pick.AUTO && i.file != null && i.art != null) { i.cover.pick = Cover.Pick.DEEZER; i.edited = true }
        Prefs.art = mode
        val todo = all.filter { (i, m) -> (m?.cover ?: i.cover).missing(i, m, mode) }
        if (todo.isEmpty()) { toast = "Every song already has a picture."; touch(); return }
        val left = java.util.concurrent.atomic.AtomicInteger(todo.size)
        toast = "Looking up ${count(todo.size, "picture")} on Deezer…"
        for ((i, m) in todo) art.execute {
            val c = m?.cover ?: i.cover; c.find(i, m, mode)
            if (left.decrementAndGet() == 0) main.post { toast = "Found ${todo.count { (a, b) -> (b?.cover ?: a.cover).found() }} of ${count(todo.size, "picture")}."; touch() } else main.post { touch() }
        }
        touch()
    }
}

internal fun count(n: Int, what: String) = "$n $what" + if (n == 1) "" else "s"
