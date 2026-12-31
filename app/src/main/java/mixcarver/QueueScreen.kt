package mixcarver

import android.app.job.*
import android.content.*
import android.os.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.io.IOException
import java.nio.file.*
import java.util.function.BooleanSupplier

/** Songs that are saved and split later: when the user says so, or once their computer can be reached. */
internal object Later {
    var queue: Queue? = null; private set
    var tick by mutableIntStateOf(0); private set
    var waiting by mutableIntStateOf(0); private set
    var run by mutableStateOf<QueueRun?>(null); private set
    @Volatile private var rest = 0L // don't try by itself before this moment

    fun open() {
        try { queue = Queue.open(Tools.HOME.resolve("queue")) } catch (e: Exception) { Work.log("The queue can't be used: ${e.message}") }
        val q = queue ?: return
        if (q.damaged > 0) Work.log("Part of the queue couldn't be read.")
        q.changed = Runnable { State.main.post { changed() } }
        changed()
        Thread({ while (true) try { Thread.sleep(5000); if (State.visible) seek(20) } catch (e: Throwable) { try { Thread.sleep(20_000) } catch (x: InterruptedException) { return@Thread } } }, "queue-watch").apply { isDaemon = true }.start()
    }
    private fun changed() { waiting = queue?.open() ?: 0; tick++; plan() }

    fun act(job: (Queue) -> Unit) { val q = queue ?: return; try { job(q) } catch (e: IOException) { State.toast = "The queue couldn't be written: ${e.message}" } }

    // ------------------------------------------------------------------ adding

    /** Asks what has to be asked, then puts copies of the ticked songs in the queue. */
    fun add(plan: Save.Plan) {
        val a = MainActivity.here ?: return
        if (!Save.writable(plan.options.outDir)) { askAccess("Android doesn't let apps save music in " + shown(plan.options.outDir.toString()) + " without it."); return }
        if (plan.stems.isNotEmpty() && !Prefs.engineChosen) { Nav.box = { EngineBox { add(Save.Plan(plan.source)) } }; return }
        val q = queue ?: return
        val had = q.waiting(plan.work + plan.alone)
        fun go(replace: Collection<Queue.Entry>) = a.notifications { put(q, plan, replace) }
        if (had.isEmpty()) { go(listOf()); return }
        Nav.box = { Ask("Already in the queue", "Replace", { go(had.values.flatten().distinct()) }, other = "Keep both" to { go(listOf()) }) {
            Text((if (had.size == 1) "“${had.keys.first().title}” is" else "${had.size} of these songs are") + " already waiting in the queue.")
            Small("Replace: only what you chose now is done.\nKeep both: first what you chose before, then this.") } }
    }

    fun put(q: Queue, plan: Save.Plan, replace: Collection<Queue.Entry>) {
        val o = plan.options; val all = plan.work + plan.alone
        val only = java.util.IdentityHashMap<Model.Item, Map<String, Any?>>()
        for (i in plan.alone) only[i] = LinkedHashMap<String, Any?>(Session.recipe(i.stems)).also { if (!Save.writable(i.file.parent) || i.file.startsWith(Tools.HOME)) it["root"] = o.outDir.resolve("Stems").toString() }
        try { q.add(plan.source, all, only, QueueRun.text(o), o.outDir.toString(), { i -> if (i in only.keys) "Stems only: " + i.stems.recipe.kind() else QueueRun.describe(i, o) }, replace) }
        catch (e: IOException) { State.toast = "The queue couldn't be written, so nothing was added: ${e.message}"; return }
        for (i in all) { i.checked = false; i.stems.on = false; if (State.cutting(i)) i.marks().forEach { it.stems.on = false } }
        State.toast = "Added ${count(all.size, "song")} to the queue."
        rest = 0
        State.touch()
    }

    // ------------------------------------------------------------------ doing it

    /** by: whether it starts by itself. then is called at the end. */
    fun start(c: Context, by: Boolean = false, then: (() -> Unit)? = null): Boolean {
        val q = queue ?: return false
        if (Work.busy || q.open() == 0 || !State.ready) return false
        Work.done = null
        val stems = q.all().any { it.open() && it.what.contains("stems", true) }
        Work.run(c, stems, "The queue", { then?.invoke(); plan() }) {
            val began = System.currentTimeMillis()
            val touched = HashSet<Path>()
            val r = QueueRun(q, object : QueueRun.Host {
                override fun log(s: String) = Work.log(s)
                override fun status(text: String, part: Double) = Work.status(text, part)
                override fun cancel() = BooleanSupplier { Work.cancel }
                override fun split(jobs: List<Stems.Job>, skip: Boolean) {
                    if (Pc.name() == null && jobs.any { it.recipe().engine() == Stems.Engine.PC }) throw QueueRun.Later("No computer is connected. Connect one in Settings.")
                    try { Save.divide(c, jobs, skip, touched) { Stems.Choice.SEPARATE } } // nothing is asked, so what is there already is kept
                    catch (e: Pc.Away) { throw QueueRun.Later(e.message) }
                }
            })
            val before = q.open()
            State.main.post { run = r; tick++ }
            Work.log((if (by) "The computer is there. " else "") + "Starting the queue: ${count(before, "song")}.")
            try {
                val m = r.run()
                if (Work.cancel) throw InterruptedException()
                Done(m, r.last, r.failed > 0)
            } finally {
                if (q.open() >= before) rest = System.currentTimeMillis() + 15 * 60_000 // it got nowhere, so it needn't be tried again at once
                Work.scan(c, r.touched + touched, began)
                State.main.post { run = null; changed() }
            }
        }
        return true
    }

    private fun wanted() = Prefs.queueAuto && Pc.name() != null && waiting > 0 && !Work.busy && State.ready && System.currentTimeMillis() > rest

    /** Listens for the computer for a while, and starts the queue if it answers. Returns whether it did. */
    @Synchronized fun seek(seconds: Int, then: (() -> Unit)? = null, stop: () -> Boolean = { false }): Boolean {
        if (!wanted() || Wire.networks().isEmpty()) return false // nothing it could be reached through
        try { Pc(State.app) { stop() || !wanted() || Nav.box != null }.use { it.connect(seconds) } }
        catch (e: Pc.Refused) { rest = System.currentTimeMillis() + 5 * 60_000; Work.log("The queue waits: ${e.message}"); return false }
        catch (e: IOException) { return false } catch (e: InterruptedException) { return false }
        val r = java.util.concurrent.CompletableFuture<Boolean>()
        State.main.post { r.complete(start(State.app, true, then)) }
        return r.get()
    }

    /** Lets Android wake the app every now and then to look for the computer, as long as anything waits for it. */
    private fun plan() {
        val s = State.app.getSystemService(JobScheduler::class.java)
        val on = Prefs.queueAuto && Pc.name() != null && waiting > 0
        val has = s.getPendingJob(7) != null
        if (on && !has) s.schedule(JobInfo.Builder(7, ComponentName(State.app, QueueJob::class.java)).setPeriodic(15 * 60_000L).build())
        if (!on && has && !Work.busy) s.cancel(7)
    }
    fun auto(on: Boolean) { Prefs.queueAuto = on; rest = 0; changed() }
}

/** Runs for at most a few minutes at a time. The queue goes on where it was the next time. */
class QueueJob : JobService() {
    @Volatile private var over = false
    private var mine = false
    override fun onStartJob(p: JobParameters): Boolean {
        over = false
        Thread({
            var on = false
            try {
                for (i in 0 until 60) { if (State.ready || over) break; Thread.sleep(500) }
                on = Later.seek(25, { mine = false; jobFinished(p, false) }) { over }
                mine = on
            } catch (e: Throwable) { Work.log("The queue couldn't start by itself: ${e.message}") }
            if (!on) jobFinished(p, false)
        }, "queue-job").start()
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean {
        over = true
        if (mine && !State.visible) Work.stop("Android paused the queue. It goes on by itself when the computer is there again.")
        return false
    }
}

@Composable internal fun QueueScreen() {
    State.tick; Later.tick
    val snack = remember { SnackbarHostState() }
    Toasts(snack)
    val q = Later.queue; val run = Later.run; val all = q?.all() ?: listOf()
    val pc = Pc.name()
    Scaffold(topBar = { Bar("Queue", { Nav.back() }) }, snackbarHost = { SnackbarHost(snack) }, containerColor = MaterialTheme.colorScheme.background,
        bottomBar = { Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) { Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
            if (Work.busy) { Progress(); if (run != null) Quiet(if (run.soon) "Stopping after this song…" else "Stop after this song", Modifier.fillMaxWidth(), !run.soon) { run.soon = true; State.touch() } }
            else { Work.done?.let { Text(it.text, color = if (it.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, fontSize = 14.sp) }
                Btn("Start queue now", Modifier.fillMaxWidth(), Later.waiting > 0 && State.ready) { MainActivity.here?.let { a -> a.notifications { Later.start(a) } } } }
        } } }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("how") { Panel {
                SwitchRow("Start when my computer is connected", if (pc == null) "Connect a computer first" else "Starts by itself once Mixcarver is open on $pc and it can be reached. With this app closed, it looks every 15 minutes or so.", Prefs.queueAuto && pc != null) {
                    if (pc == null) Nav.box = { PairBox { State.engine(Stems.Engine.PC); Later.auto(true) } } else Later.auto(it) }
                if (Prefs.queueAuto && pc != null && all.any { it.state == Queue.State.WAITING && it.what.contains("stems", true) && !it.what.contains("on your computer") }) Small("Some songs are set to be split on this phone. They wait for the computer too, but are still split here.")
            } }
            if (all.isEmpty()) item("none") { Small("Tick songs and tap “Add to queue”. They are kept here with everything you chose, also when the app closes.", Modifier.padding(4.dp)) }
            else item("sum") { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val bad = all.any { it.state == Queue.State.FAILED }; val done = all.any { it.state == Queue.State.DONE }
                Quiet("Try failed again", Modifier.weight(1f), bad) { Later.act { x -> x.retry(x.all()) } }
                Quiet("Clear finished", Modifier.weight(1f), done) { Later.act { x -> x.remove(x.all().filter { it.state == Queue.State.DONE }) } }
            } }
            items(all, { it.id }) { e -> Entry(e, run != null && e.id in run.now) }
        }
    }
}

@Composable private fun Entry(e: Queue.Entry, working: Boolean) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(14.dp, 8.dp, 4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 19.sp)
        Small(e.what)
        if (e.why.isNotEmpty()) Small(e.why, color = MaterialTheme.colorScheme.error)
        val c = MaterialTheme.colorScheme
        if (working) Badge("Working…", c.primary) else when (e.state) { Queue.State.WAITING -> Badge("Waiting", muted()); Queue.State.SAVED -> Badge("Saved, stems to do", c.tertiary); Queue.State.DONE -> Badge("Finished", c.primary); else -> Badge("Failed", c.error) }
    }
    if (!working) IconBtn(Icons.close, "Take out of the queue") { Later.act { it.remove(listOf(e)) } }
}
