package mixcarver

import android.content.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import mixcarver.Stems.*

@Composable internal fun SettingsScreen() {
    State.tick
    val snack = remember { SnackbarHostState() }
    var updated by remember { mutableStateOf(false) }
    Toasts(snack)
    Scaffold(topBar = { Bar("Settings", { Nav.back() }) }, snackbarHost = { SnackbarHost(snack) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Panel { PickRow("Theme", Prefs.look, Prefs.Look.entries, { it.label }) { Prefs.look = it } } }
            item { Panel { Head("Saving downloads"); SaveOptions(true) } }
            item { Panel { Head("Saving files from this phone"); SaveOptions(false) } }
            item { Panel {
                Head("Songs and mixes"); CutOptions()
                PickRow("Covers", Prefs.art, Cover.Mode.entries, { it.label }) { Prefs.art = it; State.touch() }
                Field("File names", Prefs.pattern, Modifier.fillMaxWidth()) { Prefs.pattern = it }
                Small("{nn} is the track number. {artist}, {title} and {album} can be used too.")
                Shift()
            } }
            item { StemSettings() }
            item { Panel {
                Head("Downloads engine")
                Small("yt-dlp ${Tools.version()}. When links stop working, a newer one usually helps. It comes straight from the yt-dlp project on GitHub, so the store you got Mixcarver from hasn't checked it.")
                Quiet("Update engine", Modifier.fillMaxWidth(), !Work.busy && State.ready) { Work.done = null; updated = true; Work.run(State.app, false, "Updating") { Done(Tools.update({ m, f -> Work.status(m, f) }, { Work.cancel }), null, false) } }
                if (Work.busy) Progress() else if (updated) Work.done?.let { Text(it.text, color = if (it.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, fontSize = 14.sp) }
            } }
            item { Panel {
                Head("Folders and storage")
                val all = Intake.allowed()
                SwitchRow("All files access", if (all) "The app can save in any folder and use files where they lie" else "Not needed for Download and Documents. Turn it on to save anywhere else.", all) { MainActivity.here?.allowAll() }
                val kept by produceState<String?>(null, State.tick) { State.pool.execute { val s = Heard.size(); State.main.post { value = s } } }
                Small("Your list, edits and cuts are kept until you clear them." + (kept?.let { " Kept for Listen and cut: $it." } ?: ""))
                Quiet("Clear my work", Modifier.fillMaxWidth(), !Work.busy) { Nav.box = { Ask("Clear your work?", "Clear", { State.clear(); State.toast = "Cleared." }) {
                    Text("Takes files off the list and forgets edits, cuts and stem choices." + (kept?.let { " $it downloaded for Listen and cut will be deleted too." } ?: "")); Text("Your links, settings, music files and everything you saved stay.") } } }
            } }
            item { Panel {
                Head("About"); Small("Mixcarver " + State.app.packageManager.getPackageInfo(State.app.packageName, 0).versionName + ". Free and open source, no ads, no tracking.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Quiet("Licences", Modifier.weight(1f)) { tell("Licences", State.app.assets.open("licences.txt").use { String(Net.all(it)) }) }
                    Quiet("Website", Modifier.weight(1f)) { MainActivity.here?.web("https://github.com/FossaBu/mixcarver-android") }
                }
            } }
        }
    }
}

@Composable private fun Shift() = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Column(Modifier.weight(1f)) { Text("Shift all cuts"); Small("For tracklists that run early or late") }
    fun step(d: Double) { State.shift = (Math.round((State.shift + d) * 2) / 2.0).coerceIn(-120.0, 120.0) }
    Quiet("−") { step(-0.5) }; Text("%.1f s".format(State.shift), Modifier.widthIn(min = 48.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center); Quiet("+") { step(0.5) }
}

@Composable private fun StemSettings() = Panel {
    State.tick
    Head("Stems")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text("Engine: " + Prefs.engine.label); Small(Prefs.engine.about) }
        Quiet("Compare") { Nav.box = { EngineBox { State.touch() } } }
    }
    val pc = Pc.name()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text("Computer"); Small(if (pc == null) "Let Mixcarver on a computer split the songs" else "Connected to $pc") }
        if (pc == null) Quiet("Connect", on = !Work.busy) { Nav.box = { PairBox { State.engine(Engine.PC) } } }
        else Quiet("Disconnect", on = !Work.busy) { Nav.box = { Ask("Disconnect $pc?", "Disconnect", { State.disconnect() }) { Text("Songs are then split on the phone. You can connect it again at any time.") } } }
    }
    PickRow("Stem folders", Prefs.folders, Folders.entries, { it.label }) { Prefs.folders = it; Stems.folders = it }
    SwitchRow("Pause at 20% battery", "It goes on when you plug the phone in", Prefs.pauseLow) { Prefs.pauseLow = it }
    SwitchRow("Only while charging", null, Prefs.onlyCharging) { Prefs.onlyCharging = it }
    for (e in Engine.entries) {
        val l = Stems.installed(e)
        if (l.isEmpty()) continue
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("${e.label} models"); Small("%.0f MB on this phone".format(l.sumOf { it.room() } / 1e6)) }
            Quiet("Delete", on = !Work.busy) { Nav.box = { Ask("Delete the ${e.label} models?", "Delete", { State.pool.execute { try { Stems.delete(e) } catch (x: java.io.IOException) { State.main.post { State.toast = x.message } }; State.main.post { State.touch() } } }) { Text("They are downloaded again when you next use them. Stems you made stay.") } } }
        }
    }
}

@Composable internal fun LogScreen() {
    val list = rememberLazyListState()
    LaunchedEffect(Work.log.size) { if (Work.log.isNotEmpty()) list.scrollToItem(Work.log.size - 1) }
    Scaffold(topBar = { Bar("Log", { Nav.back() }) { TextButton({ State.app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Log", Work.log.joinToString("\n"))) }, enabled = Work.log.isNotEmpty()) { Text("Copy") } } },
        bottomBar = { if (Work.busy) Column(Modifier.navigationBarsPadding().padding(12.dp)) { Progress() } }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        if (Work.log.isEmpty()) Small("Nothing has happened yet.", Modifier.padding(pad).padding(16.dp))
        SelectionContainer { LazyColumn(Modifier.fillMaxSize().padding(pad), list, PaddingValues(14.dp, 4.dp, 14.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { items(Work.log.size) { Text(Work.log.getOrElse(it) { "" }, fontSize = 13.sp, lineHeight = 18.sp) } } }
    }
}
