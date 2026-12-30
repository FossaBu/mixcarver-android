package mixcarver

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import mixcarver.Model.*
import mixcarver.Stems.*

internal fun usual(): Recipe {
    val kind = if (Prefs.kind in Prefs.engine.kinds()) Prefs.kind else Kind.FOUR
    return Recipe.all(Prefs.engine, kind, if (Prefs.engine == Engine.SPLEETER) Quality.NORMAL else Prefs.quality, Prefs.stemFormat)
}

private fun mb(b: Long) = "%.0f MB".format(b / 1e6)

/** Runs the check away from the screen's own thread; null until it is done. */
@Composable private fun checked(): Check? {
    var c by remember { mutableStateOf<Check?>(null) }
    LaunchedEffect(Unit) { State.pool.execute { try { val k = Check(State.app).measure(); State.main.post { c = k } } catch (e: InterruptedException) { } } }
    return c
}

@Composable private fun levelColor(l: Check.Level) = when (l) { Check.Level.GOOD -> MaterialTheme.colorScheme.primary; Check.Level.SLOW -> MaterialTheme.colorScheme.tertiary; Check.Level.WEAK -> MaterialTheme.colorScheme.error }
private fun levelName(l: Check.Level) = when (l) { Check.Level.GOOD -> "Runs well on this phone"; Check.Level.SLOW -> "Works, but slowly"; Check.Level.WEAK -> "This phone is probably not powerful enough" }

/** The first time anyone turns stems on: a computer does this so much better that it is offered first, with everything it takes. */
@Composable private fun FirstBox(chosen: () -> Unit) {
    val check = checked()
    AlertDialog({ Nav.box = null }, {
        Column(horizontalAlignment = Alignment.End) {
            Btn("My computer is ready", Modifier.fillMaxWidth()) { Nav.box = { PairBox { State.engine(Engine.PC); chosen() } } }
            TextButton({ Nav.box = { EngineBox(true) { chosen() } } }) { Text("Split on this phone instead") }
            TextButton({ Nav.box = null }) { Text("Not now", color = muted()) }
        }
    }, title = { Text("Use your computer for stems", fontSize = 20.sp) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
            Text("Splitting a song is hard work for a phone. Your computer can do it for the phone, much faster, and the stems are saved here as usual.")
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(12.dp)).padding(12.dp), Arrangement.spacedBy(4.dp)) {
                Text("A 4-minute song takes about", fontSize = 14.sp)
                Text("10 seconds to 1½ minutes on a recent computer", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Text((if (check == null) "…" else Stems.about(check.song(Recipe.all(Engine.DEMUCS, Kind.FOUR, Quality.NORMAL, Format.FLAC)))) + " on this phone, at the same quality", fontSize = 14.sp)
            }
            Step(1, "Get Mixcarver on your computer", "It's free, for Windows and newer Macs. You need the newest version.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Quiet("Send me the link", Modifier.fillMaxWidth()) { MainActivity.here?.share("Mixcarver for your computer", SITE) } }
            Small(SITE.removePrefix("https://"))
            Step(2, "Set up stems there", "Tick Split into stems in Mixcarver and press Install. It's a big download, but only once.")
            Step(3, "Connect the two", "Put both on the same Wi-Fi, which can be this phone's hotspot. Or use a USB cable and turn on USB tethering in the phone's settings.")
            Small("Your songs go straight to your computer, encrypted, and not over the internet.")
        }
    })
}
private const val SITE = "https://github.com/FossaBu/mixcarver/releases"

@Composable private fun Step(n: Int, title: String, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Box(Modifier.size(26.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) { Text("$n", color = MaterialTheme.colorScheme.onPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
    Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold); Small(text) }
}

/** Checks the phone and lets the user choose between the engines, before anything is downloaded. */
@Composable internal fun EngineBox(phone: Boolean = false, chosen: (Engine) -> Unit) {
    val check = checked()
    var pick by remember { mutableStateOf(if (!Prefs.engineChosen && !phone) Engine.PC else if (Prefs.engine in Prefs.engines) Prefs.engine else Engine.DEMUCS) }
    var touched by remember { mutableStateOf(Prefs.engineChosen || !phone) }
    LaunchedEffect(check) { if (check != null && !touched && check.level(Engine.DEMUCS) != Check.Level.GOOD && check.level(Engine.SPLEETER) < check.level(Engine.DEMUCS)) pick = Engine.SPLEETER }
    val level = check?.level(pick)
    val title = "Splitting songs into stems"
    AlertDialog({ Nav.box = null }, {
        if (pick == Engine.PC && Pc.name() == null) TextButton({ Nav.box = { PairBox { State.engine(Engine.PC); chosen(Engine.PC) } } }) { Text("Connect a computer") }
        else TextButton({ Nav.box = null; State.engine(pick); chosen(pick) }, enabled = check != null) { Text(if (level == Check.Level.WEAK) "Use ${pick.label} anyway" else "Use ${pick.label}") }
    }, dismissButton = { TextButton({ Nav.box = null }) { Text("Cancel", color = muted()) } }, title = { Text(title, fontSize = 20.sp) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
            Text("Demucs and Spleeter run on the phone itself, which is hard work for it. A computer with Mixcarver can do it instead.")
            for (e in Engine.entries.sortedByDescending { it == Engine.PC }) {
                val on = e == pick
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).clickable { pick = e; touched = true }.padding(12.dp), Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Text(e.label + if (e == Engine.PC) " (recommended)" else "", Modifier.weight(1f), fontWeight = FontWeight.SemiBold); RadioButton(on, null) }
                    Small(e.about)
                    if (e == Engine.PC) { Small(Pc.name()?.let { n -> "Connected to $n. A 4-minute song takes about " + Stems.about(Stems.time(Recipe.all(e, Kind.FOUR, Quality.NORMAL, Format.FLAC), 240.0, Check(State.app).speed(e))) } ?: "Not connected yet"); return@Column }
                    val r = Recipe.all(e, Kind.FOUR, Quality.NORMAL, Format.FLAC); val need = Stems.size(Stems.missing(listOf(r)))
                    Small(if (need > 0) "Downloads ${mb(need)} once" else "Already on this phone")
                    if (check != null) {
                        val l = check.level(e)
                        Text(levelName(l), color = levelColor(l), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Small("A 4-minute song takes about " + Stems.about(check.song(r)) + (if (check.timed(e)) ", timed on this phone" else ""))
                    }
                }
            }
            if (check == null) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Small("Checking how fast this phone is…") }
            else { for (w in check.worries(pick)) Warning(w); if (check.metered && Stems.missing(listOf(Recipe.all(pick, Kind.FOUR, Quality.NORMAL, Format.FLAC))).isNotEmpty()) Small("The phone is on mobile data. The download starts with your first song, not now.") }
            Small("You can change this in Settings.")
        }
    })
}

@Composable private fun Warning(s: String) = Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.13f), RoundedCornerShape(10.dp)).padding(10.dp), Arrangement.spacedBy(8.dp)) { Text("!", color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold); Text(s, fontSize = 14.sp, lineHeight = 19.sp) }

private fun engine(go: () -> Unit) { if (Prefs.engineChosen) go() else Nav.box = { FirstBox { go() } } }

@Composable internal fun StemSwitch(title: String, p: Pick, enabled: Boolean, changed: () -> Unit) {
    State.tick
    val old = Nav.box // the sheet this may be in
    Column {
        SwitchRow(title, if (p.on) p.recipe.brief() else null, p.on, enabled) { on ->
            if (!on) { p.on = false; changed() }
            else engine { if (p.recipe == null) p.recipe = usual(); p.on = true; changed(); if (old != null) Nav.box = old }
        }
        if (p.on) TextButton({ stemsFor(listOf(p)) { changed() } }) { Text("Choose the stems") }
    }
}

internal fun stemsForAll(l: List<Item>) { stemsFor(l.flatMap { State.picks(it) }) {} }

/** Sets the same stems for all of these. */
internal fun stemsFor(l: List<Pick>, done: () -> Unit) {
    if (l.isEmpty()) { State.toast = "Tick something first."; return }
    engine { Nav.box = { StemsSheet(l, done) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun StemsSheet(l: List<Pick>, done: () -> Unit) {
    var r by remember { mutableStateOf(l.firstOrNull { it.on && it.recipe != null }?.recipe ?: usual()) }
    ModalBottomSheet({ Nav.box = null }, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 24.dp), Arrangement.spacedBy(6.dp)) {
            Head(if (l.size == 1) "Stems" else "Stems for ${l.size} songs")
            PickRow("Engine", r.engine(), Prefs.engines, { it.label }, r.engine().about) { e -> val k = if (r.kind() in e.kinds()) r.kind() else Kind.FOUR; r = Recipe(e, k, if (k == r.kind()) r.parts() else k.parts, if (e == Engine.SPLEETER) Quality.NORMAL else r.quality(), r.format()) }
            PickRow("Split into", r.kind(), r.engine().kinds(), { it.label }) { r = Recipe(r.engine(), it, it.parts, r.quality(), r.format()) }
            Small("Keep these")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (p in r.kind().parts) { val on = p in r.parts(); FilterChip(on, { val n = r.kind().parts.filter { if (it == p) !on else it in r.parts() }; if (n.isNotEmpty()) r = Recipe(r.engine(), r.kind(), n, r.quality(), r.format()) }, { Text(p) }) } }
            if (r.engine() != Engine.SPLEETER) PickRow("Quality", r.quality(), Quality.entries, { it.label }, if (r.quality() == Quality.NORMAL) null else "Slightly cleaner, ${if (r.quality() == Quality.HIGH) "about 3 times" else "about 15 times"} the work") { r = Recipe(r.engine(), r.kind(), r.parts(), it, r.format()) }
            PickRow("Format", r.format(), Format.entries, { it.label }) { r = Recipe(r.engine(), r.kind(), r.parts(), r.quality(), it) }
            val need = Stems.size(Stems.missing(listOf(r)))
            Small("A 4-minute song takes about " + Stems.about(remember(r) { Stems.time(r, 240.0, Check(State.app).speed(r.engine())) }) + "." + if (need > 0) " Downloads ${mb(need)} once." else "")
            Btn("Done", Modifier.fillMaxWidth()) {
                l.forEach { it.on = true; it.recipe = r }
                Prefs.engine = r.engine(); Prefs.kind = r.kind(); Prefs.quality = r.quality(); Prefs.stemFormat = r.format()
                Nav.box = null; done(); State.touch()
            }
        }
    }
}

/** Gets to know a computer: waits until it is found, then both screens show a code to compare. */
@Composable internal fun PairBox(done: (String) -> Unit) {
    var code by remember { mutableStateOf<Pair<String, String>?>(null) }
    var agreed by remember { mutableStateOf(false) }
    var bad by remember { mutableStateOf<String?>(null) }
    var go by remember { mutableIntStateOf(0) }
    var unready by remember { mutableStateOf<String?>(null) }
    val reply = remember { java.util.concurrent.atomic.AtomicReference(java.util.concurrent.CompletableFuture<Boolean>()) }
    DisposableEffect(go) {
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        code = null; agreed = false; bad = null; reply.set(java.util.concurrent.CompletableFuture())
        val mine = reply.get()
        Thread({
            try {
                val n = Pc.pair(State.app, { name, c -> State.main.post { if (!stop.get()) code = name to c }; mine.get() }) { stop.get() }
                State.main.post { if (!stop.get()) { if (n == null) bad = "Not connected." else { State.touch(); if (Pc.ready) { Nav.box = null; State.toast = "Connected to $n."; done(n) } else unready = n } } }
            } catch (e: InterruptedException) { } catch (e: java.io.IOException) { State.main.post { if (!stop.get()) bad = e.message ?: e.toString() } }
        }, "pair").start()
        onDispose { stop.set(true); mine.complete(false) }
    }
    AlertDialog({ }, {
        val c = code
        val u = unready
        if (u != null) TextButton({ Nav.box = null; done(u) }) { Text("OK") }
        else if (bad != null) TextButton({ go++ }) { Text("Try again") }
        else if (c != null && !agreed) TextButton({ agreed = true; reply.get().complete(true) }) { Text("Yes, the same") }
    }, dismissButton = { if (unready == null) TextButton({ Nav.box = null }) { Text(if (code != null && bad == null && !agreed) "No" else "Cancel", color = muted()) } }, title = { Text("Connect a computer", fontSize = 20.sp) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
            val c = code; val b = bad
            if (unready != null) { Text("Connected to $unready. One thing is left to do there:"); Text("In Mixcarver on the computer, tick Split into stems and press Install.") }
            else if (b != null) Text(b)
            else if (c != null) {
                Text("Does ${c.first} show the same code?")
                Text(c.second.take(3) + " " + c.second.drop(3), color = MaterialTheme.colorScheme.primary, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                if (agreed) Text("Now press Yes on the computer too.") else Small("If the codes differ, another device may be in between. Tap No and try again.")
            } else {
                Text("1. Open Mixcarver on the computer"); Text("2. Press Phone… at the top right, then Pair a phone")
                Text("3. Use the same Wi-Fi on both, or a USB cable with USB tethering turned on")
                Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Small("Looking for the computer…") }
                Small("Songs go straight to the computer, encrypted. Nothing goes through the internet.")
            }
        }
    })
}

/** Shown before every job with stems: how long it takes, what is downloaded, and what stands in the way today. */
internal fun beforeStems(plan: Save.Plan, yes: () -> Unit, without: (() -> Unit)?) { Nav.box = { ReadyBox(plan, yes, without) } }

@Composable private fun ReadyBox(plan: Save.Plan, yes: () -> Unit, without: (() -> Unit)?) {
    val check = checked()
    val all = plan.stems
    val need = remember(plan) { Stems.missing(all.map { it.first }) }
    val away = all.any { it.first.engine() == Engine.PC }; val here = all.any { it.first.engine() != Engine.PC }
    val warn = check?.let { k ->
        val l = LinkedHashSet<String>()
        for (e in all.map { it.first.engine() }.distinct()) { l.addAll(k.worries(e)) }
        val long = all.maxBy { it.second }
        l.addAll(k.now(long.first, long.second, Stems.size(need)).filter { !it.startsWith("Android only lets") })
        if (all.sumOf { (r, s) -> Stems.time(r, s, k.speed(r.engine())) } > 5.5 * 3600) l.add("Android only lets this work run for 6 hours a day. Split fewer songs at once.")
        l.toList()
    }
    Ask("Split ${count(all.size, "song")} into stems?", if (warn.isNullOrEmpty()) "Start" else "Start anyway", yes, other = without?.let { "Save without stems" to it }) {
        if (check == null) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Small("Checking the phone…") }
        else {
            val time = all.groupBy { it.first.engine() }.map { (e, l) -> l.sumOf { (r, s) -> Stems.time(r, s, check.speed(e)) } }.sum()
            Text("About " + Stems.about(time) + (if (plan.more) " or more" else "") + " with " + all.map { it.first.engine().label }.distinct().joinToString(" and ") { if (it == Engine.PC.label) "your computer" else it } + ".")
            if (need.isNotEmpty()) Text("Downloads the model first: ${mb(Stems.size(need))}, once.")
            for (w in warn!!) Warning(w)
            val pc = Pc.name()
            if (here && pc != null) Quiet("Use $pc instead", Modifier.fillMaxWidth()) { State.engine(Engine.PC); beforeStems(Save.Plan(plan.source), yes, without) }
            if (here && pc == null && check.let { k -> all.sumOf { (r, s) -> Stems.time(r, s, k.speed(r.engine())) } } > 600) Quiet("Use a computer instead", Modifier.fillMaxWidth()) { Nav.box = { FirstBox { beforeStems(Save.Plan(plan.source), yes, without) } } }
            if (away) Small("Mixcarver has to be open on ${Pc.name() ?: "your computer"}, on the same Wi-Fi or connected by cable with USB tethering turned on.")
            if (here) Small("You can use the phone meanwhile. It gets warm, and the work pauses by itself if it gets too hot" + (if (Prefs.pauseLow) " or the battery drops to 20%" else "") + ".")
        }
    }
}
