package mixcarver

import android.content.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import mixcarver.Model.*

@Composable internal fun SongScreen(i: Item) {
    State.tick
    LaunchedEffect(i, State.ready) { State.details(i) { Nav.pages.any { it is Page.Song && it.item === i } }; State.large(i) }
    val snack = remember { SnackbarHostState() }
    Toasts(snack)
    val cutting = State.cutting(i)
    Scaffold(topBar = { Bar(i.title.ifBlank { i.rawTitle }, { Nav.back() }) { if (i.file == null) TextButton({ MainActivity.here?.web(i.link()) }) { Text("Open page") } } },
        bottomBar = { if (Work.busy) Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) { Column(Modifier.navigationBarsPadding().padding(12.dp)) { Progress() } } },
        snackbarHost = { SnackbarHost(snack) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            State.tick
            item("state") {
                val bad = State.unread[i]
                if (i.error != null) Panel { Text("This file can't be read", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold); Text(i.error) }
                else if (bad != null) TroubleCard(bad, { State.details(i) { true }; State.touch() }, i.link())
                else if (!i.detailed) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { LinearProgressIndicator(Modifier.fillMaxWidth()); Small("Reading tags and timestamps…") }
            }
            item("tags") { Tags(i) }
            item("times") { Times(i, cutting) }
            if (cutting || i.marks().isNotEmpty()) itemsIndexed(i.marks(), { _, m -> System.identityHashCode(m) }) { n, m -> TrackRow(i, m, n, cutting) }
            if (!cutting) item("stems") { Panel { StemSwitch("Split this song into stems", i.stems, i.file == null || i.detailed) { State.stemsChanged(i, null, i.stems) } } }
        }
    }
}

@Composable private fun Tags(i: Item) = Panel(gap = 10.dp) {
    State.tick
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Picture(i, null, 104.dp, 12.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) { Small(i.cover.source(i, null, Prefs.art)); Quiet("Change cover") { Nav.box = { CoverSheet(i, null) } } }
    }
    fun set(f: () -> Unit) { f(); i.edited = true; State.touch() }
    Field("Artist", i.artist, Modifier.fillMaxWidth()) { set { i.artist = it } }
    Field("Title", i.title, Modifier.fillMaxWidth()) { set { i.title = it } }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Album", i.album, Modifier.weight(1f)) { set { i.album = it } }
        Field("Year", i.year, Modifier.width(92.dp), KeyboardType.Number) { set { i.year = it } }
    }
    Quiet("Swap artist and title") { set { val a = i.artist; i.artist = i.title; i.title = a } }
}

@Composable private fun Times(i: Item, cutting: Boolean) = Panel {
    State.tick
    var more by remember { mutableStateOf(false) }
    val list = Tracklist.text(i); val tag = Tracklist.tag(i)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Head(if (i.marks().isEmpty() && tag.isEmpty()) "Is it a mix?" else "Tracks") }
        if (tag.isNotEmpty()) Badge(tag, MaterialTheme.colorScheme.primary)
    }
    if (i.marks().isEmpty()) Small(if (i.tracklist.isNotEmpty()) "The page lists ${i.tracklist.size} songs, but not when they start. Listen to it and tap where each one starts, and the cuts get their names." else if (i.detailed) "No timestamps were found. Listen to it and tap where each track starts, or paste a tracklist." else "Timestamps show up here once they are read.")
    else {
        SwitchRow("Cut into ${count(i.marks().size, "track")}", if (!Prefs.split) "Cutting is off in the save options" else if (i.use == Tracklist.MIXCLOUD) "Mixcloud's times may be a few seconds off. Check them in Listen and cut." else null, cutting, Prefs.split) { i.cutChoice = it; i.edited = true; i.moveStems(State.cutting(i)); State.touch() }
        if (i.lists.size > 1) PickRow("Timestamps from", i.use ?: "", i.lists.keys.toList(), { it }) { i.use = it; i.edited = true; i.moveStems(State.cutting(i)); State.touch() }
    }
    Btn("Listen and cut", Modifier.fillMaxWidth(), !Work.busy && State.ready && (i.file == null || i.detailed) && !i.locked) { listen(i) }
    if (i.file == null) Small(if (i.heard(false)) "Already downloaded. Saving uses the same download." else "Downloads the song first. Saving uses the same download.")
    if (list.isNotEmpty()) Quiet("Show tracklist", Modifier.fillMaxWidth()) { Nav.box = { Ask("Tracklist", "Close", {}, null, "Copy" to { MainActivity.here?.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Tracklist", list)); State.toast = "Copied." }) { androidx.compose.foundation.text.selection.SelectionContainer { Text(list, fontSize = 14.sp, lineHeight = 22.sp) } } } }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Quiet("Paste tracklist", Modifier.weight(1f)) { Nav.box = { PasteBox(i) } }
        Box(Modifier.weight(1f)) {
            Quiet("More", Modifier.fillMaxWidth()) { more = true }
            DropdownMenu(more, { more = false }) {
                @Composable fun entry(name: String, on: Boolean = true, f: () -> Unit) = DropdownMenuItem({ Text(name) }, { more = false; f() }, enabled = on)
                entry("Load a .cue or .txt file") { MainActivity.here?.pickFile("*/*") { u ->
                    State.pool.execute { try {
                        val f = Files2.temp(u); val t = Media.text(f); f.toFile().delete()
                        State.main.post { if (!State.useText(i, t, "Loaded")) State.toast = "No list of at least two timestamps was found there." }
                    } catch (e: Exception) { State.main.post { State.toast = "Couldn't read that file: ${e.message}" } } } } }
                entry(if (i.marks().isEmpty()) "Type them in by hand" else "Add a track at the end") { State.addMark(i, null) }
                if (i.marks().isNotEmpty()) {
                    entry("Tick all tracks") { i.marks().forEach { it.on = true }; i.checked = true; i.edited = true; State.touch() }
                    entry("Swap artist and title of all") { i.marks().forEach { val a = it.artist; it.artist = it.title; it.title = a ?: "" }; i.edited = true; State.touch() }
                    if (cutting) entry("Stems for all ticked tracks…") { stemsFor(i.marks().filter { it.on }.map { it.stems }) { i.checked = true } }
                    if (cutting) entry("Stems off for all") { i.marks().forEach { it.stems.on = false }; State.touch() }
                    entry("Copy as text") { val c = MainActivity.here?.getSystemService(ClipboardManager::class.java); c?.setPrimaryClip(ClipData.newPlainText("Tracklist", i.marks().joinToString("\n") { Timestamps.show(it.start) + " " + it.display() })); State.toast = "Copied." }
                    entry("Remove all timestamps") { Nav.box = { Ask("Remove these ${i.marks().size} timestamps?", "Remove", { i.lists.remove(i.use); i.use = i.lists.keys.firstOrNull(); if (i.use == null) i.cutChoice = null; i.edited = true; State.touch() }) {} } }
                }
            }
        }
    }
}

internal object Files2 { fun temp(u: android.net.Uri): java.nio.file.Path { val f = java.nio.file.Files.createTempFile("tags-", ".txt"); State.app.contentResolver.openInputStream(u)!!.use { java.nio.file.Files.copy(it, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }; return f } }

@Composable private fun TrackRow(i: Item, m: Mark, n: Int, cutting: Boolean) {
    State.tick
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).clickable { Nav.box = { TrackSheet(i, m) } }.alpha(if (cutting) 1f else 0.6f).padding(end = 10.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (cutting) Checkbox(m.on && i.checked, { State.check(i, m, it) }) else Spacer(Modifier.width(12.dp))
        Picture(i, m, 40.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text("${n + 1}. ${m.title}", maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 19.sp)
            Small((m.artist ?: ""), lines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (m.fadeIn > 0 || m.fadeOut > 0) Badge("Fade " + listOfNotNull(if (m.fadeIn > 0) "in" else null, if (m.fadeOut > 0) "out" else null).joinToString(" + "), MaterialTheme.colorScheme.secondary)
                if (m.stems.on) Badge("Stems", MaterialTheme.colorScheme.tertiary)
            }
        }
        Small(Timestamps.show(m.start))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun TrackSheet(i: Item, m: Mark) = ModalBottomSheet({ Nav.box = null }, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
    State.tick
    fun set(f: () -> Unit) { f(); i.edited = true; State.touch() }
    var start by remember { mutableStateOf(Timestamps.show(m.start)) }
    val typed = Timestamps.parseTime(start)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 24.dp).imePadding(), Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Picture(i, m, 72.dp, 10.dp); Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) { Small(m.cover.source(i, m, Prefs.art)); Quiet("Change cover") { Nav.box = { CoverSheet(i, m) } } } }
        Field("Artist", m.artist ?: "", Modifier.fillMaxWidth()) { set { m.artist = it } }
        Field("Title", m.title, Modifier.fillMaxWidth()) { set { m.title = it } }
        OutlinedTextField(start, { start = it; Timestamps.parseTime(it)?.let { t -> if (i.duration <= 0 || t < i.duration) set { m.start = t; i.marks().sortBy { x -> x.start } } } }, Modifier.fillMaxWidth(), label = { Text("Starts at") }, isError = typed == null || i.duration > 0 && typed >= i.duration, singleLine = true, shape = RoundedCornerShape(12.dp), supportingText = { Text("Like 4:05 or 1:02:30.5. To find it by ear, use Listen and cut.") })
        Text("Fades"); FadeRow("In", m.fadeIn) { set { m.fadeIn = it } }; FadeRow("Out", m.fadeOut) { set { m.fadeOut = it } }
        StemSwitch("Split this track into stems", m.stems, State.cutting(i)) { State.stemsChanged(i, m, m.stems) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Quiet("Add one after", Modifier.weight(1f)) { Nav.box = null; State.addMark(i, m) }
            Quiet("Remove track", Modifier.weight(1f)) { Nav.box = null; State.removeMark(i, m) }
        }
        Small("A removed track becomes part of the one before it. To leave its sound out, untick it instead.")
    }
}

/** 0 is no fade; the steps get larger as it gets longer. */
internal val FADES = listOf(0.0, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0, 12.0, 15.0, 20.0, 30.0, 45.0, 60.0)
@Composable internal fun FadeRow(name: String, value: Double, m: Modifier = Modifier, change: (Double) -> Unit) = Row(m.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    val at = FADES.indexOfLast { it <= value + 0.001 }.coerceAtLeast(0)
    Text(name, Modifier.width(if (name.length > 3) 60.dp else 34.dp), fontSize = 14.sp, maxLines = 1)
    Slider(at.toFloat(), { val v = FADES[Math.round(it)]; if (v != FADES[at]) change(v) }, Modifier.weight(1f).height(36.dp), valueRange = 0f..(FADES.size - 1).toFloat(), steps = FADES.size - 2, colors = SliderDefaults.colors(activeTickColor = androidx.compose.ui.graphics.Color.Transparent, inactiveTickColor = androidx.compose.ui.graphics.Color.Transparent, inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant))
    Text(if (value <= 0) "None" else (if (value % 1.0 == 0.0) "%.0f s" else "%.1f s").format(value), Modifier.width(48.dp), fontSize = 14.sp, color = if (value > 0) MaterialTheme.colorScheme.onSurface else muted())
}

@Composable private fun PasteBox(i: Item) {
    var text by remember { mutableStateOf("") }
    var bad by remember { mutableStateOf(false) }
    AlertDialog({ Nav.box = null }, { TextButton({ if (State.useText(i, text, "Pasted")) Nav.box = null else bad = true }, enabled = text.isNotBlank()) { Text("Use it") } }, dismissButton = { TextButton({ Nav.box = null }) { Text("Cancel") } }, title = { Text("Paste a tracklist") }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(text, { text = it; bad = false }, Modifier.fillMaxWidth().height(220.dp), placeholder = { Text("0:00 Artist - Title\n3:45 Artist - Title") }, isError = bad)
            if (bad) Text("No list of at least two timestamps was found in this.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            TextButton({ val c = MainActivity.here?.getSystemService(ClipboardManager::class.java); c?.primaryClip?.getItemAt(0)?.coerceToText(MainActivity.here)?.let { text = it.toString(); bad = false } }) { Text("Paste from the clipboard") }
        } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun CoverSheet(i: Item, m: Mark?) = ModalBottomSheet({ Nav.box = null }, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
    State.tick
    val c = m?.cover ?: i.cover
    fun set(p: Cover.Pick) { c.pick = p; i.edited = true; State.touch() }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 24.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Picture(i, m, 240.dp, 14.dp)
        Small(c.source(i, m, Prefs.art))
        Btn("Search Deezer", Modifier.fillMaxWidth(), !c.searching) { i.edited = true; State.pool.execute { c.again(i, m); State.main.post { State.touch() } } }
        Quiet("Choose a picture", Modifier.fillMaxWidth()) { MainActivity.here?.pickFile("image/*") { u -> State.pool.execute {
            val b = try { State.app.contentResolver.openInputStream(u)!!.use { Exporter.jpeg(Net.all(it), false) } } catch (e: Exception) { null }
            State.main.post { if (b == null) State.toast = "That picture can't be read." else { c.custom = b; set(Cover.Pick.CUSTOM) } } } } }
        if (c.pick != Cover.Pick.AUTO) Quiet(if (m != null) "Use the picture of the mix" else "Back to the original", Modifier.fillMaxWidth()) { set(if (m == null) Cover.Pick.FILE else Cover.Pick.AUTO) }
    }
}
