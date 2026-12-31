package mixcarver

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import mixcarver.Model.*

@Composable internal fun HomeScreen() {
    State.tick
    val s = State.current
    val snack = remember { SnackbarHostState() }
    Toasts(snack)
    Scaffold(topBar = { Bar("Mixcarver", null) { IconBtn(Icons.log, "Log") { Nav.open(Page.Log) }; IconBtn(Icons.gear, "Settings") { Nav.open(Page.Settings) } } },
        bottomBar = { Bottom(s) }, snackbarHost = { SnackbarHost(snack) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding(), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            State.tick // read in here as well, or the list keeps what it had
            item("add") { AddBox() }
            if (State.sources.isNotEmpty()) item("sources") { Sources(s) }
            if (s == null) { item("empty") { Welcome() }; return@LazyColumn }
            item("head") { SourceHead(s) }
            s.note?.let { item("note") { TroubleCard(it, null) } }
            if (s.lists()) items(if (s.items == null) listOf() else s.found, contentType = { "found" }) { FoundRow(it) }
            else s.items?.let { l ->
                val words = Sift.words(State.sift)
                val shown = if (words.isEmpty()) l else l.filter { Sift.has(it, words) }
                if (words.isNotEmpty()) item("sifted") {
                    val hidden = l.count { it.checked } - shown.count { it.checked }
                    Small((if (shown.isEmpty()) "No song in this list has that in it" else "${shown.size} of ${l.size} songs shown") + if (hidden == 0) "" else ". $hidden ticked ${if (hidden == 1) "one is" else "ones are"} hidden, but will be saved too")
                }
                items(shown, { System.identityHashCode(it) }, { "song" }) { SongRow(s, it) }
            }
            if (s.search && Search.goesOn(s)) item("more") { State.tick; Quiet(if (s.more) "Loading…" else "Show more", Modifier.fillMaxWidth(), !s.more) { State.more(s) } }
        }
    }
}

@Composable private fun AddBox() {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    fun go() { val t = text.trim(); if (t.isEmpty()) return; if (State.add(t)) { text = ""; focus.clearFocus() } else State.toast = "That isn't a link the app understands." }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Paste a link, or search") }, singleLine = true, shape = RoundedCornerShape(14.dp),
            trailingIcon = { Row { if (text.isNotEmpty()) IconBtn(Icons.close, "Clear the box") { text = "" }; IconBtn(Icons.go, "Load") { go() } } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions { go() })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Small("Find")
            for (l in listOf(false, true)) FilterChip(Prefs.findLists == l, { Prefs.findLists = l }, { Text(if (l) "Playlists" else "Songs") }, shape = RoundedCornerShape(10.dp))
            AssistChip({ Nav.box = { SitesBox() } }, { Text(Search.label(Prefs.findLists, Prefs.searchOff) + " ▾", maxLines = 1) }, shape = RoundedCornerShape(10.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Quiet("Add files", Modifier.weight(1f)) { MainActivity.here?.pickMusic() }
            Quiet("Add a folder", Modifier.weight(1f)) { MainActivity.here?.pickMusicFolder() }
        }
    }
}

@Composable private fun Sources(now: Source?) {
  val row = androidx.compose.foundation.lazy.rememberLazyListState()
  // The row keeps its place when an entry is added in front, which would leave the new one out of sight.
  LaunchedEffect(now) { val i = State.sources.indexOfFirst { it === now }; if (i >= 0 && row.layoutInfo.let { l -> l.visibleItemsInfo.none { it.index == i && it.offset >= l.viewportStartOffset && it.offset + it.size <= l.viewportEndOffset } }) row.animateScrollToItem(i) }
  LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    items(State.sources, { System.identityHashCode(it) }) { s ->
        State.tick
        FilterChip(s === now, { State.show(s) }, { Text(if (s.local) "Files (${s.items.size})" else s.title, Modifier.widthIn(max = 190.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) }, shape = RoundedCornerShape(10.dp),
            leadingIcon = if (s.loading) ({ CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }) else if (s.error != null) ({ Text("!", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }) else null)
    }
  }
}

@Composable private fun Welcome() = Panel(Modifier.padding(top = 12.dp), 10.dp) {
    Head("Cut mixes into tracks, split songs into stems")
    Text("Paste a link to a song, mix, playlist or album, or type what to search for. You can also share a link to Mixcarver from another app.")
    Text("Or add music that is already on this phone: a mix with a tracklist becomes separate songs, and any song can be split into vocals, drums, bass and the rest.")
    Small("Only save music you have the right to. Everything happens on this phone, or on your own computer if you connect one.")
    State.broken?.let { Text("The engine couldn't be unpacked: $it", color = MaterialTheme.colorScheme.error) }
}

@Composable internal fun TroubleCard(t: Trouble, again: (() -> Unit)?, link: String? = null) = Panel {
    Text(t.title, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
    Text(t.why); if (!t.fix.isNullOrBlank()) Small(t.fix.replace("press ", "tap ").replace("Press ", "Tap "))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (again != null) Quiet("Try again", click = again)
        if (link != null) Quiet("Open in browser") { MainActivity.here?.web(link) }
    }
}

@Composable private fun SourceHead(s: Source) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    State.tick
    val l = s.items
    val finding = LocalFocusManager.current
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (s.error != null && !s.search) s.site().name() else s.title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (l != null && s.lists()) Small("${s.found.size} found. Tap one to open it." + (s.missed?.let { " $it" } ?: ""))
            else if (l != null) Small(count(l.size, "song") + l.sumOf { it.duration }.let { if (it > 0) " · " + long(it) else "" } + " · ${l.count { it.checked }} ticked" + (if (s.local) "" else if (s.search) " · " + (Search.of(s.url).`in`().singleOrNull()?.label ?: "Several sites") else " · " + s.site().name()) + (s.missed?.let { ". $it" } ?: ""))
        }
        Box {
            IconBtn(Icons.more, "More for this list") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                @Composable fun entry(name: String, on: Boolean = true, f: () -> Unit) = DropdownMenuItem({ Text(name) }, { menu = false; f() }, enabled = on)
                if (l != null && !s.lists()) {
                    entry("Stems for the ticked songs…", l.any { it.checked }) { stemsForAll(l.filter { it.checked && (it.file == null || it.detailed) }) }
                    entry("Stems off for all", l.any { i -> i.stems.on || i.marks().any { it.stems.on } }) { l.forEach { i -> i.stems.on = false; i.marks().forEach { it.stems.on = false } }; State.touch() }
                    entry("Find covers on Deezer…") { Nav.box = { Ask("Find covers on Deezer", "Release covers", { State.findArt(s, Cover.Mode.RELEASE, false) }, other = "Artist photos" to { State.findArt(s, Cover.Mode.ARTIST, false) }) {
                        Text("Looks up artist and title at Deezer, for this list and any other. Files that already have a cover keep it. Settings has the choice to go back to the original covers.") } } }
                    if (s.local) entry("Replace covers from Deezer") { State.findArt(s, if (Prefs.art.online()) Prefs.art else Cover.Mode.RELEASE, true) }
                }
                if (!s.local) { if (!s.search) entry("Open in browser") { MainActivity.here?.web(s.url) }; entry("Load again", !s.loading && !Work.busy) { s.items = null; State.show(s) } }
                if (s.local) entry("Remove ticked from the list", !Work.busy && l!!.any { it.checked }) { val gone = l!!.filter { it.checked }; Nav.box = { Ask("Remove ${count(gone.size, "file")} from the list?", "Remove", { State.remove(gone) }) { Text("The files themselves stay where they are.") } } }
                entry("Remove this list", !Work.busy) { if (s.local) Nav.box = { Ask("Remove all files from the list?", "Remove", { State.drop(s) }) { Text("The files themselves stay where they are.") } } else State.drop(s) }
            }
        }
    }
    if (s.loading || l == null && s.error == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); Small(if (State.ready) "Reading the list… This takes a few seconds." else State.broken ?: "Getting the engine ready…") }
    s.error?.let { TroubleCard(it, { State.show(s) }, if (s.search) null else s.url) }
    if (l != null && l.size > 1) OutlinedTextField(State.sift, { State.sift = it }, Modifier.fillMaxWidth(), placeholder = { Text("Find in this list") }, singleLine = true, shape = RoundedCornerShape(14.dp),
        trailingIcon = if (State.sift.isEmpty()) null else ({ IconBtn(Icons.close, "Show all songs") { State.sift = "" } }), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false), keyboardActions = KeyboardActions { finding.clearFocus() })
    if (!l.isNullOrEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        fun shown() = Sift.words(State.sift).let { w -> l.filter { Sift.has(it, w) } }
        Quiet("Tick all", Modifier.weight(1f)) { shown().forEach { if (!it.locked && !it.preview && (it.file == null || it.detailed)) it.checked = true }; State.touch() }
        Quiet("Clear ticks", Modifier.weight(1f)) { shown().forEach { it.checked = false }; State.touch() }
    }
}

/** Which sites a search asks. */
@Composable private fun SitesBox() = Ask(if (Prefs.findLists) "Find playlists on" else "Find songs on", "Done", {}, null) {
    val lists = Prefs.findLists; val on = Search.on(lists, Prefs.searchOff)
    for (i in Search.In.values()) SwitchRow(i.title(lists), if (lists && i == Search.In.ARCHIVE) "Concerts, albums and other recordings" else null, i in on, i.has(lists)) { Prefs.searchOff = Search.flip(i, lists, Prefs.searchOff) }
    Small("At least one stays on.")
}

@Composable private fun FoundRow(f: Found) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).clickable { State.add(f.url) }.padding(14.dp, 12.dp), Arrangement.spacedBy(2.dp)) {
    Text(f.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 19.sp)
    Small(f.about(), lines = 1)
}

@Composable private fun SongRow(s: Source, i: Item) {
    State.tick
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).clickable { Nav.open(Page.Song(i)) }.padding(end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(i.checked, { State.check(i, it) }, enabled = i.file == null || i.detailed)
        Picture(i, null, 52.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp), Arrangement.spacedBy(2.dp)) {
            Text(i.title.ifBlank { i.rawTitle }, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 19.sp)
            Small(listOf(if (s.mixed()) i.site().name() else "", i.artist, if (i.duration > 0) long(i.duration) else if (i.file != null && !i.detailed && i.error == null) "Reading…" else "").filter { it.isNotBlank() }.joinToString(" · "), lines = 1)
            val tracks = i.marks().size; val stems = State.picks(i).count { it.on }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (i.error != null) Badge("Can't be read", MaterialTheme.colorScheme.error)
                if (i.locked) Badge("Locked", MaterialTheme.colorScheme.error)
                if (i.preview) Badge("Preview only", MaterialTheme.colorScheme.tertiary)
                if (State.unread.containsKey(i)) Badge("Couldn't load", MaterialTheme.colorScheme.error)
                if (State.cutting(i)) Badge("Cut into " + count(i.marks().count { it.on }, "track"), MaterialTheme.colorScheme.primary) else if (Tracklist.tag(i).isNotEmpty()) Badge(Tracklist.tag(i), MaterialTheme.colorScheme.primary)
                if (stems > 0) Badge(if (State.cutting(i)) "Stems for $stems" else "Stems", MaterialTheme.colorScheme.tertiary)
            }
        }
        if (Start.can(i)) {
            val mine = Start.of === i
            if (mine && !Start.playing) IconButton({ Start.tap(i) }) { CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = "Getting the first seconds. Tap to cancel" }, strokeWidth = 2.dp) }
            else IconBtn(if (mine) Icons.stop else Icons.play, if (mine) "Stop" else "Hear the first ${Taste.SECONDS} seconds") { Start.tap(i) }
        }
    }
}

@Composable private fun Bottom(s: Source?) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
    State.tick
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
        if (Work.busy) { Progress(); Waiting(s); return@Column }
        val d = Work.done
        if (d != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(d.text, Modifier.weight(1f), color = if (d.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, fontSize = 14.sp)
            if (d.failed) TextButton({ Nav.open(Page.Log) }) { Text("Log") }
            if (d.folder != null) TextButton({ MainActivity.here?.openFolder(d.folder) }) { Text("Open folder") }
            IconBtn(Icons.close, "Hide this message") { Work.done = null }
        }
        if (s?.items == null || s.lists()) Waiting(null)
        if (s?.items == null) { if (d == null) Small("Nothing on the list yet."); return@Column }
        if (s.lists()) { if (d == null) Small("Open a playlist to choose its songs."); return@Column }
        val plan = Save.Plan(s); val link = !s.local
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { Nav.box = { SaveSheet(link) } }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Small("${plan.options.format.label(link).substringBefore(" (")}  ·  ${shown(plan.options.outDir.toString())}", Modifier.weight(1f), lines = 1)
            Text("Change", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
        }
        Btn(plan.button, Modifier.fillMaxWidth(), !plan.empty && State.ready) { begin(plan) }
        Waiting(s)
    }
}

/** The queue: a button to add what is ticked, and one that shows what waits. */
@Composable private fun Waiting(s: Source?) {
    State.tick; Later.tick
    val plan = if (s?.items == null || s.lists()) null else Save.Plan(s)
    val n = Later.waiting
    if (plan == null && n == 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (plan != null) Quiet("Add to queue", Modifier.weight(1f), !plan.empty && State.ready && Later.queue != null) { Later.add(plan) }
        Quiet(if (n == 0) "Queue" else "Queue ($n)", Modifier.weight(1f), Later.queue != null) { Nav.open(Page.Queue) }
    }
}

@Composable internal fun Progress() {
    val why = Work.waiting
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable { Nav.open(Page.Log) }) { if (why != null) Text(why, color = MaterialTheme.colorScheme.tertiary, fontSize = 14.sp); Text(Work.label + (if (Work.part >= 0) "  ·  ${(Work.part * 100).toInt()}%" else ""), maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 14.sp) }
        if (Work.canPause && !Work.cancel) TextButton({ Work.userPause = !Work.userPause }) { Text(if (Work.userPause) "Go on" else "Pause") }
        TextButton({ Work.stop() }, enabled = !Work.cancel) { Text("Cancel", color = MaterialTheme.colorScheme.error) }
    }
    if (Work.part >= 0) LinearProgressIndicator({ Work.part }, Modifier.fillMaxWidth(), drawStopIndicator = {}) else LinearProgressIndicator(Modifier.fillMaxWidth())
}

/** Everything that has to be settled before the work starts: where it may be saved, and whether the phone is up to it. */
private fun begin(plan: Save.Plan) {
    val a = MainActivity.here ?: return
    if (!Save.writable(plan.options.outDir)) { askAccess("Android doesn't let apps save music in " + shown(plan.options.outDir.toString()) + " without it."); return }
    fun start(stems: Boolean) = a.notifications { Work.done = null; Save.run(a, plan, stems) }
    if (plan.stems.isEmpty()) start(false) else beforeStems(plan, { start(true) }, if (plan.saves > 0) ({ start(false) }) else null)
}

internal fun askAccess(why: String) { Nav.box = { Ask("All files access", "Open Android's settings", { MainActivity.here?.allowAll() }, "Not now") {
    Text(why); Text("Android calls the permission \"All files access\". Turn it on for Mixcarver and come back.")
    Small("The app only uses it for the folders you choose. You can keep it off: the Download and Documents folders work without it.") } } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun SaveSheet(link: Boolean) = ModalBottomSheet({ Nav.box = null }, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 24.dp), Arrangement.spacedBy(6.dp)) {
        Head(if (link) "Saving downloads" else "Saving files")
        SaveOptions(link); CutOptions()
        Small("The other choices are in Settings.")
    }
}

@Composable internal fun SaveOptions(link: Boolean) {
    PickRow("Format", if (link) Prefs.linkFormat else Prefs.fileFormat, Exporter.Format.entries.filter { !link || it != Exporter.Format.FLAC }, { it.label(link) }) { if (link) Prefs.linkFormat = it else Prefs.fileFormat = it }
    val dir = if (link) Prefs.linkDir else Prefs.fileDir
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text("Folder"); Small(shown(dir)) }
        if (dir != Prefs.home) TextButton({ if (link) Prefs.linkDir = Prefs.home else Prefs.fileDir = Prefs.home }) { Text("Reset") }
        Quiet("Choose") { MainActivity.here?.pickFolder { u ->
            val p = Intake.path(android.provider.DocumentsContract.getTreeDocumentId(u))
            if (p == null) State.toast = "That place can't be used. Choose a folder on the phone or its SD card."
            else { if (link) Prefs.linkDir = p.toString() else Prefs.fileDir = p.toString(); if (!Save.writable(p)) askAccess("To save in " + shown(p.toString()) + ", Android wants you to allow it. Otherwise choose a folder inside Download or Documents.") }
        } }
    }
    Small(if (link) "Each playlist gets its own folder in there. Single songs and songs from a search go into a folder called Singles." else "Files are saved straight into this folder. A mix that is cut gets its own folder in it.")
    SwitchRow("Square covers", if (link) "Cuts off the sides of wide video pictures" else "Cuts covers to a square", if (link) Prefs.linkSquare else Prefs.fileSquare) { if (link) Prefs.linkSquare = it else Prefs.fileSquare = it; State.touch() }
}

@Composable internal fun CutOptions() {
    SwitchRow("Cut mixes into tracks", "When there are timestamps", Prefs.split) { Prefs.split = it; State.touch() }
    SwitchRow("Keep the uncut mix too", "With a cue sheet", Prefs.full, Prefs.split) { Prefs.full = it; State.touch() }
    SwitchRow("Skip what is already saved", null, Prefs.skip) { Prefs.skip = it }
}
