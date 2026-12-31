package mixcarver

import android.content.Context
import mixcarver.Model.*
import java.io.IOException
import java.nio.file.*
import java.util.function.BooleanSupplier

/** Saving: works out what there is to do, and does it. */
internal object Save {
    fun options(link: Boolean) = Exporter.Options().apply {
        outDir = Paths.get(if (link) Prefs.linkDir else Prefs.fileDir)
        format = if (link) Prefs.linkFormat else Prefs.fileFormat
        square = if (link) Prefs.linkSquare else Prefs.fileSquare
        art = Prefs.art
        pattern = Prefs.pattern.let { if (it.contains("{title}")) it else "$it {title}" }
        split = Prefs.split; full = Prefs.full; skip = Prefs.skip; shift = State.shift
    }

    /** One entry of the list and what will be made of it. */
    class Plan(val source: Source) {
        val options = options(!source.local)
        /** What can be saved now. */
        val work = (source.items ?: listOf()).filter { it.checked && (it.file == null || it.detailed) }
        /** Files with stems on that aren't ticked: the original is split as it is. */
        val alone = (source.items ?: listOf()).filter { it.file != null && it.detailed && !it.checked && !State.cutting(it) && it.stems.on }
        val saves = work.sumOf { Exporter.count(it, options) }
        /** Each stems choice with the length of its sound. */
        val stems: List<Pair<Stems.Recipe, Double>> = (work.flatMap { i ->
            if (!State.cutting(i)) listOf(i.stems to i.duration)
            else Exporter.segments(i, options.shift).filter { it.on() && it.mark() != null }.map { it.mark().stems to ((it.end() ?: i.duration) - it.start()) }
        } + alone.map { it.stems to it.duration }).filter { it.first.on }.map { it.first.recipe to it.second }
        /** A long video that wasn't opened yet may still turn out to be a mix. */
        val more = options.split && work.any { !it.detailed && it.duration >= Model.LONG }
        val empty get() = saves == 0 && stems.isEmpty()
        val button: String get() {
            val verb = if (source.local) "Save" else "Download"
            val save = "$verb $saves${if (more) "+" else ""} file${if (saves == 1 && !more) "" else "s"}"
            val split = "plit ${count(stems.size, "song")}"
            return if (empty) verb else if (saves == 0) "S$split" else if (stems.isEmpty()) save else "$save, s$split"
        }
    }

    /** Whether files may be written there. Android only opens Download and Documents to every app. */
    fun writable(dir: Path): Boolean {
        val root = android.os.Environment.getExternalStorageDirectory().toPath()
        return Intake.allowed() || listOf("Download", "Documents").any { dir.startsWith(root.resolve(it)) } || dir.startsWith(Tools.HOME)
    }

    fun run(c: Context, plan: Plan, stems: Boolean) {
        val s = plan.source; val o = plan.options; val work = plan.work; val alone = if (stems) plan.alone else listOf()
        val used = HashSet<Path>() // starts with every original, so none is ever overwritten
        State.files.items.forEach { used.add(Paths.get(it.file.toString().lowercase())) }
        val look = "${o.art} ${o.square}"
        for (i in work) if (i.preview) i.previewOk = true // it says so in the list, and was ticked by hand
        val cancel = BooleanSupplier { Work.cancel }
        val began = System.currentTimeMillis()
        Work.run(c, stems && plan.stems.isNotEmpty(), "Saving") {
            var ok = 0; var bad = 0
            val all = ArrayList<Path>(); val split = ArrayList<Stems.Job>()
            val touched = HashSet<Path>()
            try {
                Ahead(work, cancel).use { ahead ->
                    for ((n, it) in work.withIndex()) {
                        if (Work.cancel) break
                        val tag = "[${n + 1}/${work.size}] ${it.rawTitle}"
                        Work.log(tag)
                        if (it.savedLook != null && it.savedLook != look) { it.onlyLook = !it.edited; it.edited = true } else it.onlyLook = false
                        try {
                            for (f in Exporter.export(s, it, ahead, o, used, Work::log, { m, d -> Work.status(tag + "  ·  " + m, if (d < 0) -1.0 else (n + d) / work.size) }, cancel)) {
                                all.add(f.file()); touched.add(f.file().parent)
                                val p = if (f.mark() != null) f.mark().stems else if (o.split && it.cut()) null else it.stems
                                if (p != null && p.on) split.add(Stems.Job(f.file(), p.recipe))
                            }
                            o.last?.let(touched::add)
                            it.edited = false; it.savedLook = look // saved now, so the next run may skip it
                            ok++
                        } catch (e: IOException) {
                            bad++
                            Work.log("  FAILED: ${e.message}")
                            if (it.file != null) continue
                            val t = e as? Trouble ?: Trouble.of(it.site(), null, e.message)
                            if (e.message.orEmpty().contains("403")) Work.log("  ${it.site().name()} keeps refusing. Choose Update engine in Settings and try again.")
                            else if (t.title != "Couldn't load") Work.log("  ${t.fix}")
                            if (t.stop && n + 1 < work.size) { Work.log("Stopped here, because ${it.site().name()} asked for fewer requests. Download again later: what is saved is skipped."); bad += work.size - n - 1; break }
                        }
                    }
                }
                // A partial pick must not replace the playlist file of a complete earlier run.
                if (s.playlist && !Work.cancel && bad == 0 && work.size == s.items.size && all.isNotEmpty())
                    try { Exporter.m3u(Exporter.folder(o, s).resolve(Exporter.safe(s.title, 90) + ".m3u8"), all) } catch (e: IOException) { Work.log("Couldn't write the playlist file: ${e.message}") }
                // A file the app may not write next to, or that is only a copy inside the app, gets its stems in the user's folder.
                for (it in alone) split.add(if (writable(it.file.parent) && !it.file.startsWith(Tools.HOME)) Stems.Job(it.file, it.stems.recipe) else Stems.Job(it.file, it.stems.recipe, o.outDir.resolve("Stems")))
                var n = 0
                if (stems && !Work.cancel && split.isNotEmpty()) n = split(c, split, o.skip, touched)
                if (Work.cancel) throw InterruptedException()
                val folder = when { work.isEmpty() -> alone.firstOrNull()?.let { split[0].root() }; ok == 0 -> null; work.size == 1 -> o.last; else -> Exporter.folder(o, s) }
                var m = if (o.written > 0) "Saved ${count(o.written, "file")}" else ""
                if (n > 0) m += (if (m.isEmpty()) "Split " else " and split ") + count(n, "song") + " into stems"
                m = if (m.isEmpty()) if (bad > 0 || n < 0) "Nothing was saved." else "Nothing new to do: everything was already saved." else "$m."
                if (bad > 0) m += " ${count(bad, "song")} failed. The log says why."
                if (n < 0) m += " Making stems failed. The log says why."
                Done(m, folder, bad > 0 || n < 0)
            } finally { Work.scan(c, touched, began) }
        }
    }

    /** Returns how many songs were split, or -1 if it went wrong. */
    private fun split(c: Context, jobs: List<Stems.Job>, skip: Boolean, touched: MutableSet<Path>): Int = try { divide(c, jobs, skip, touched, ::ask) }
        catch (e: IOException) { Work.log("  STEMS FAILED: ${e.message}"); -1 }

    fun divide(c: Context, jobs: List<Stems.Job>, skip: Boolean, touched: MutableSet<Path>, ask: (List<Stems.Job>) -> Stems.Choice): Int {
        val need = Stems.missing(jobs.map { it.recipe() })
        if (need.isNotEmpty()) { Work.log("Getting the model for the stems"); Stems.install(need, Work::status) { Work.cancel } }
        Work.log("Splitting ${count(jobs.size, "song")} into stems with ${jobs.map { it.recipe().engine().label }.distinct().joinToString(" and ") { if (it == Stems.Engine.PC.label) "your computer" else it }}")
        jobs.forEach { touched.add(it.root()) }
        val here = jobs.any { it.recipe().engine() != Stems.Engine.PC }
        val gate = if (here) Work.gate(c) else Stems.Gate { if (Work.cancel) throw InterruptedException("Cancelled") }
        return Pc(c.applicationContext) { Work.cancel }.use { Stems.split(it, jobs, skip, ask, Work::log, Work::status, gate) { Work.cancel } }
    }

    private fun named(made: String) = Stems.describe(made).let { if (it == "Spleeter") it else "Demucs, " + it.replaceFirstChar { c -> c.lowercase() } }

    private fun ask(jobs: List<Stems.Job>): Stems.Choice {
        val b = StringBuilder(if (jobs.size == 1) "This song already has stems made with different settings:\n\n" else "${jobs.size} songs already have stems made with different settings:\n\n")
        for (j in jobs.take(5)) b.append("• ").append(j.name().take(60)).append(" (").append(named(Stems.clash(j))).append(" → ").append(named(j.recipe().made())).append(")\n")
        if (jobs.size > 5) b.append("and ${jobs.size - 5} more\n")
        b.append("\nReplace: the new files overwrite the old ones.\nKeep both: old and new each go in a folder named after their quality.")
        return when (Work.ask("Stems already exist", b.toString(), "Keep both", "Replace", if (jobs.size == 1) "Skip this song" else "Skip these songs")) { 0 -> Stems.Choice.SEPARATE; 1 -> Stems.Choice.REPLACE; else -> Stems.Choice.SKIP }
    }
}
