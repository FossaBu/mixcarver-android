package mixcarver

import android.media.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import mixcarver.Model.*
import java.nio.file.*
import kotlin.math.*

/** Opens the cutter, after downloading the song if it comes from a link. */
internal fun listen(i: Item) {
    if (Work.busy) return
    if (i.file != null || i.heard(false)) { openCut(i); return }
    val a = MainActivity.here ?: return
    a.notifications {
        val m4a = Prefs.linkFormat == Exporter.Format.SAME
        if (i.preview) i.previewOk = true
        Work.done = null
        Work.run(a, false, "The download", { if (i.heard(false) && State.visible && Nav.pages.any { it is Page.Song && it.item === i }) { Work.done = null; openCut(i) } }) {
            val dir = Files.createTempDirectory(Files.createDirectories(Heard.dir ?: Tools.TMP), "part")
            Work.log("Downloading to listen: ${i.rawTitle}")
            var good = false
            try { val got = YouTube.download(i, dir, m4a, { m, f -> Work.status("${i.rawTitle}  ·  $m", f) }, { Work.cancel }); Heard.keep(i, got, m4a); good = i.audio == got } finally { if (!good) Exporter.deleteTree(dir) }
            Done("Downloaded. Saving uses the same download.", null, false)
        }
    }
}

private var changes by mutableIntStateOf(0)

private fun openCut(i: Item) {
    Start.stop()
    State.cutter?.shut()
    State.cutter = Cutter(i, i.file ?: i.audio, if (State.cutting(i) || i.marks().size > 1) i.marks() else listOf()) { changes++ }
    State.cutter?.readChat { MainActivity.here?.runOnUiThread(it) }
    Nav.open(Page.Cut)
}

private fun shut() { State.cutter?.shut(); State.cutter = null; focus.drop(); if (Nav.pages.last() == Page.Cut) Nav.back() }

internal fun leaveCut() {
    val c = State.cutter
    if (c == null || !c.edited) { shut(); return }
    if (c.player.playing()) c.toggle()
    Nav.box = { Ask("Use these cuts?", "Use them", { use(c) }, "Keep editing", "Discard changes" to { shut() }) { Text("You changed the cuts, names or fades of this mix.") } }
}

private fun use(c: Cutter) {
    val m = c.accept() ?: return
    val i = c.item
    shut()
    State.setMarks(i, m, if (!i.lists[i.use].isNullOrEmpty()) i.use else "By hand")
}

/** Plays the first seconds of a song from the list, to hear what it is. Of a song behind a link only those are downloaded. */
internal object Start {
    /** The one that is playing or on its way. */
    var of by mutableStateOf<Item?>(null); private set
    var playing by mutableStateOf(false); private set
    private var player: Player? = null
    @Volatile private var number = 0 // goes up with every tap, so an answer that comes too late is known

    fun can(i: Item) = !i.locked && i.error == null && (i.file == null || i.detailed) && State.ready

    fun tap(i: Item) {
        val again = of === i
        stop()
        if (again || !can(i)) return
        val no = number
        of = i
        State.pool.execute {
            var bad: String? = null; var file: java.nio.file.Path? = null
            try { file = Taste.get(i) { no != number } } catch (e: Throwable) { bad = (e as? Trouble ?: Trouble.of(i.site(), null, e.message)).why }
            State.main.post {
                if (no != number) return@post
                val f = file
                if (f == null) { stop(); Work.log("Couldn't play the start of ${i.rawTitle}: $bad"); State.toast = bad; return@post }
                player = Player(Tools.find("ffmpeg").toString(), f, { State.main.post { if (no == number) stop() } }, { m -> State.main.post { State.toast = m } }).also { it.until = Taste.SECONDS.toDouble(); focus.take(); it.play() }
                playing = true
            }
        }
    }

    fun stop() { number++; if (of == null) return; if (player != null) focus.drop(); player?.stop(); player = null; of = null; playing = false }
}

/** Pauses when a call comes in or another app starts to play. */
private object focus : AudioManager.OnAudioFocusChangeListener {
    private val m get() = State.app.getSystemService(AudioManager::class.java)
    private val ask = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).setOnAudioFocusChangeListener(this).build()
    private var held = false
    fun take() { if (!held) { held = true; m.requestAudioFocus(ask) } }
    fun drop() { if (held) { held = false; m.abandonAudioFocusRequest(ask) } }
    override fun onAudioFocusChange(f: Int) { if (f == AudioManager.AUDIOFOCUS_LOSS || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) { held = held && f != AudioManager.AUDIOFOCUS_LOSS; Start.stop(); State.cutter?.let { if (it.player.playing()) it.toggle() } } }
}

@Composable internal fun CutScreen() {
    val c = State.cutter
    if (c == null) { LaunchedEffect(Unit) { if (Nav.pages.last() == Page.Cut) Nav.back() }; return }
    changes
    val view = LocalView.current
    val playing = c.player.playing()
    DisposableEffect(playing) { view.keepScreenOn = playing; if (playing) focus.take(); onDispose { view.keepScreenOn = false } }
    // Drawn anew for every picture on the screen while something moves
    val frame = remember { mutableLongStateOf(0) }
    LaunchedEffect(c) { while (true) withFrameNanos { if (c.player.playing() || c.scrubbing()) frame.longValue = it } }
    var seconds by androidx.compose.runtime.saveable.rememberSaveable(c) { mutableDoubleStateOf(20.0) } // for every song, whatever the last one was looked at with
    Scaffold(topBar = { Bar(c.item.mix(), { leaveCut() }) { TextButton({ use(c) }) { Text("Use these cuts", fontWeight = FontWeight.SemiBold) } } }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        val wide = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
        val top: @Composable (Modifier) -> Unit = { m -> Column(m.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
            Clock(c, frame)
            CloseUp(c, frame, seconds, { seconds = it }, Modifier.fillMaxWidth().then(if (wide) Modifier.weight(1f) else Modifier.height(170.dp)))
            Whole(c, frame, Modifier.fillMaxWidth().height(52.dp))
            ChatRow(c)
            Controls(c, playing)
        } }
        val scroll = rememberLazyListState()
        val chosen = c.rows.indexOf(c.chosen)
        LaunchedEffect(c.chosen) { val v = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == chosen }; if (v == null || v.offset + v.size > scroll.layoutInfo.viewportEndOffset) scroll.animateScrollToItem(max(0, chosen - 1)) }
        val list: @Composable (Modifier) -> Unit = { m -> LazyColumn(m.imePadding(), scroll, contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            changes
            itemsIndexed(c.rows, { _, r -> System.identityHashCode(r) }) { n, r -> CutRow(c, r, n) }
        } }
        if (wide) Row(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) { top(Modifier.weight(1.3f).fillMaxHeight()); list(Modifier.weight(1f)) }
        else Column(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) { top(Modifier); list(Modifier.weight(1f)) }
    }
}

@Composable private fun Clock(c: Cutter, frame: LongState) = Row(verticalAlignment = Alignment.Bottom) {
    changes; frame.longValue
    val tenth = floor(c.line() * 10) / 10
    Text(Timestamps.show(floor(tenth)) + ".%d".format((tenth * 10).toInt() % 10), fontSize = 28.sp, fontWeight = FontWeight.SemiBold, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
    Text(" / " + long(c.length), color = muted(), modifier = Modifier.padding(bottom = 4.dp))
    Spacer(Modifier.width(10.dp))
    Small(c.note ?: "", Modifier.weight(1f).padding(bottom = 3.dp), lines = 2)
}

private fun loudest(b: ByteArray, known: Int, from: Double, to: Double): Float {
    var i = (from * Cutter.PER_SECOND).toInt().coerceAtLeast(0); val e = min(max(i + 1, ceil(to * Cutter.PER_SECOND).toInt()), min(known, b.size))
    var m = 0; while (i < e) { val v = b[i].toInt(); if (v > m) m = v; i++ }
    return m / 127f
}

/** The sound between two moments, each track in a colour of its own, as loud as it will be with its fades. */
private fun DrawScope.wave(c: Cutter, from: Double, to: Double, top: Float, step: Float, bottom: Float = size.height) {
    val b = c.loud; val known = c.known; val each = (to - from) / size.width; val mid = (top + bottom) / 2; val half = (bottom - top) / 2 - 2
    var r = 0; var x = 0f
    while (x < size.width) {
        val t = from + x * each
        if (t >= 0 && t <= c.length) {
            while (r + 1 < c.rows.size && c.rows[r + 1].start <= t) r++
            val h = max(1f, (loudest(b, known, t, t + step * each) * c.gain(t)).toFloat() * half)
            drawRect(tone(r).copy(alpha = if (c.rows[r] === c.chosen) 1f else 0.55f), Offset(x, mid - h), Size(max(1f, step - density * 0.6f), h * 2))
        }
        x += step
    }
}

/** The part around the line, which stays in the middle. Drag it like a tape, pinch to see more or less, or drag a numbered flag to move that cut. */
@Composable private fun CloseUp(c: Cutter, frame: LongState, seconds: Double, zoom: (Double) -> Unit, m: Modifier) {
    val span by rememberUpdatedState(seconds)
    val zooming by rememberUpdatedState(zoom)
    val text = rememberTextMeasurer()
    val feel = LocalHapticFeedback.current
    val line = MaterialTheme.colorScheme.onSurface; val back = MaterialTheme.colorScheme.surfaceContainerLow; val soft = muted()
    Box(m.clip(RoundedCornerShape(14.dp)).background(back).semantics { contentDescription = "Close-up of the sound. Drag to move, pinch to zoom." }) {
        Canvas(Modifier.fillMaxSize().pointerInput(c) {
            val slop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown()
                val each = { span / size.width }
                val start = c.line()
                val flag = if (down.position.y < 34.dp.toPx()) c.rows.drop(1).minByOrNull { abs((it.start - start) / each() + size.width / 2 - down.position.x) }?.takeIf { abs((it.start - start) / each() + size.width / 2 - down.position.x) < 26.dp.toPx() } else null
                var last = down.position; var moved = false; var pinch = false
                while (true) {
                    val e = awaitPointerEvent()
                    val on = e.changes.filter { it.pressed }
                    if (on.isEmpty()) break
                    if (on.size > 1) {
                        if (moved && !pinch && flag == null) c.drop()
                        pinch = true
                        val z = e.calculateZoom()
                        if (z != 1f) zooming((span / z).coerceIn(Cutter.NEAREST, Cutter.FARTHEST))
                    } else if (!pinch) {
                        val p = on[0].position
                        if (!moved && abs(p.x - down.position.x) > slop) {
                            moved = true; last = p
                            if (flag != null) { feel.performHapticFeedback(HapticFeedbackType.LongPress); c.chosen = flag } else c.grab(c.line())
                        }
                        if (moved) {
                            val by = (p.x - last.x) * each(); last = p
                            if (flag != null) { c.shift(flag, start + (p.x - size.width / 2) * each()); c.refresh() } else c.drag(c.line() - by)
                        }
                    }
                    e.changes.forEach { it.consume() }
                }
                if (pinch) return@awaitEachGesture
                if (!moved) { if (flag != null) c.choose(flag) else c.go(start + (down.position.x - size.width / 2) * each()) }
                else if (flag != null) c.changed(flag) else c.drop()
            }
        }) {
            changes; frame.longValue
            val at = c.line(); val from = at - span / 2; val each = span / size.width; val top = 26.dp.toPx()
            // Marks on the time line, at a distance that leaves room for the numbers
            val unit = listOf(0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0).first { it / each > 56.dp.toPx() || it == 300.0 }
            var t = ceil(max(0.0, from) / unit) * unit
            while (t < min(from + span, c.length)) {
                val x = ((t - from) / each).toFloat()
                drawLine(soft.copy(alpha = 0.25f), Offset(x, top), Offset(x, size.height))
                val l = text.measure(if (unit < 1) Timestamps.show(floor(t)) + ".%d".format((t * 10).roundToInt() % 10) else Timestamps.show(t), TextStyle(soft, 10.sp))
                if (x + l.size.width + 4 < size.width) drawText(l, topLeft = Offset(x + 3.dp.toPx(), size.height - l.size.height - 1.dp.toPx()))
                t += unit
            }
            wave(c, from, from + span, top, 3.dp.toPx(), size.height - 17.dp.toPx())
            for ((n, r) in c.rows.withIndex()) {
                val x = ((r.start - from) / each).toFloat()
                if (x < -40.dp.toPx() || x > size.width + 40.dp.toPx()) continue
                val mine = r === c.chosen
                val color = tone(n)
                drawLine(line, Offset(x, 4.dp.toPx()), Offset(x, size.height), (if (mine) 2.dp else 1.dp).toPx())
                val l = text.measure("${n + 1}", TextStyle(Color(0xFF14151B), 12.sp, FontWeight.Bold))
                drawRoundRect(color, Offset(x, 3.dp.toPx()), Size(l.size.width + 12.dp.toPx(), 20.dp.toPx()), CornerRadius(4.dp.toPx()))
                drawText(l, topLeft = Offset(x + 6.dp.toPx(), 3.dp.toPx() + (20.dp.toPx() - l.size.height) / 2))
            }
            val x = size.width / 2
            drawLine(CORAL, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
            drawCircle(CORAL, 5.dp.toPx(), Offset(x, size.height - 5.dp.toPx()))
        }
        Row(Modifier.align(Alignment.TopEnd).padding(end = 2.dp, top = 22.dp)) {
            @Composable fun z(s: String, name: String, by: Double) = Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClickLabel = name) { zoom((seconds * by).coerceIn(Cutter.NEAREST, Cutter.FARTHEST)) }.semantics { contentDescription = name }, Alignment.Center) { Box(Modifier.size(28.dp).background(back.copy(alpha = 0.8f), CircleShape), Alignment.Center) { Text(s, fontSize = 18.sp) } }
            z("−", "Zoom out", 1.6); z("+", "Zoom in", 1 / 1.6)
        }
    }
}

/** The whole mix in one strip. Tap or drag anywhere on it. */
@Composable private fun Whole(c: Cutter, frame: LongState, m: Modifier) {
    val chat = chatColor()
    val line = MaterialTheme.colorScheme.onSurface
    Canvas(m.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).semantics { contentDescription = "The whole mix. Tap or drag to go somewhere." }.pointerInput(c) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val at = { x: Float -> (x / size.width * c.length).coerceIn(0.0, c.length) }
            var moved = false
            while (true) {
                val e = awaitPointerEvent(); val p = e.changes.firstOrNull { it.id == down.id } ?: break
                if (!moved && abs(p.position.x - down.position.x) > viewConfiguration.touchSlop) { moved = true; c.grab(at(p.position.x)) }
                if (moved) c.drag(at(p.position.x))
                p.consume()
                if (!p.pressed) break
            }
            if (moved) c.drop() else { c.go(at(down.position.x)); c.readOut(at(down.position.x), 14.dp.toPx() / size.width * c.length) }
        }
    }) {
        changes; frame.longValue
        if (c.length <= 0) return@Canvas
        wave(c, 0.0, c.length, 0f, 2.dp.toPx())
        for (r in c.rows.drop(1)) { val x = (r.start / c.length * size.width).toFloat(); drawLine(line.copy(alpha = 0.8f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx()) }
        if (c.chatShown) for (n in c.chat) drawCircle(chat, 3.dp.toPx(), Offset((n.at() / c.length * size.width).toFloat(), size.height - 6.dp.toPx()))
        val x = (c.line() / c.length * size.width).toFloat()
        drawLine(CORAL, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    }
}

/** Shows or hides the comments, and says what the dots are. */
@Composable internal fun ChatRow(c: Cutter) {
    changes
    if (c.chat.isNotEmpty()) FilterChip(c.chatShown, { c.chatShown = !c.chatShown; c.say(if (c.chatShown) "Tap a dot in the top picture to read what was written there." else "") }, { Text(count(c.chat.size, "comment")) }, shape = RoundedCornerShape(10.dp),
        leadingIcon = { Box(Modifier.size(8.dp).background(chatColor(), CircleShape)) })
}
@Composable private fun chatColor() = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFFC4B5FD) else Color(0xFF7C3AED)

@Composable private fun Controls(c: Cutter, playing: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    changes
    var speeds by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilledIconButton({ c.toggle() }, Modifier.size(52.dp)) { Icon(if (playing) Icons.pause else Icons.play, if (playing) "Pause" else "Play") }
        Quiet("−5 s", Modifier.weight(1f)) { c.move(-5.0) }
        Quiet("+5 s", Modifier.weight(1f)) { c.move(5.0) }
        Box(Modifier.weight(1f)) {
            fun name(s: Double) = (if (s % 1.0 == 0.0) "%.0f" else if (s * 10 % 1.0 == 0.0) "%.1f" else "%.2f").format(s) + "×"
            Quiet(name(c.player.speed()), Modifier.fillMaxWidth()) { speeds = true }
            DropdownMenu(speeds, { speeds = false }) { for (s in Cutter.SPEEDS) DropdownMenuItem({ Text(name(s), color = if (s == c.player.speed()) MaterialTheme.colorScheme.primary else Color.Unspecified) }, { speeds = false; c.player.speed(s); c.refresh() }) }
        }
        Btn("Cut here", Modifier.weight(1.5f)) { c.cut() }
    }
    if (c.songs.isNotEmpty()) {
        val next = (c.rows.maxOf { it.listed } + 1).let { c.songs.getOrNull(it) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Show the tracklist") { Nav.box = { SongsBox(c) } }.padding(vertical = 8.dp, horizontal = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Small(if (next != null) "Next: $next" else "Every song on the tracklist has a cut", Modifier.weight(1f), lines = 1)
            Text("Tracklist", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
        }
    }
}

/** The songs of the mix. Tapping one names the chosen track after it. */
@Composable private fun SongsBox(c: Cutter) = Ask("Tracklist", "Close", {}, null) {
    changes
    val n = c.rows.indexOf(c.chosen) + 1
    Small("Tap a song to give its name to track $n. New cuts take the next song by themselves.")
    for ((i, s) in c.songs.withIndex()) {
        val used = c.rows.indexOfFirst { it.listed == i } + 1
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { c.give(i); Nav.box = null }.padding(4.dp, 9.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Text("${i + 1}", Modifier.width(26.dp), color = muted(), fontSize = 13.sp)
            Text(s, Modifier.weight(1f), fontSize = 14.sp, color = if (used > 0 && used != n) muted() else MaterialTheme.colorScheme.onSurface, fontWeight = if (used == n) FontWeight.SemiBold else null)
            if (used > 0) Small("Track $used")
        }
    }
}

@Composable private fun CutRow(c: Cutter, r: Cutter.Row, n: Int) {
    changes
    val mine = r === c.chosen
    var naming by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (mine) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow).then(if (mine) Modifier.border(1.dp, tone(n), RoundedCornerShape(12.dp)) else Modifier).clickable { c.choose(r) }.padding(12.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${n + 1}", Modifier.background(tone(n), RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 1.dp), color = Color(0xFF14151B), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Column(Modifier.weight(1f)) { Text(r.title, maxLines = 1, overflow = TextOverflow.Ellipsis); if (!r.artist.isNullOrBlank()) Small(r.artist, lines = 1) }
            Column(horizontalAlignment = Alignment.End) { Text(Timestamps.show(r.start), fontSize = 14.sp); Small(long(c.end(r) - r.start)) }
        }
        if (!mine) return@Column
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Quiet("Play this track", Modifier.weight(1.4f)) { c.hear() }
            Quiet("Edit", Modifier.weight(0.8f)) { naming = true }
            Quiet("Remove", Modifier.weight(1f), c.rows.size > 1) { c.remove(r) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Small("Move the cut", Modifier.weight(1f))
            for (d in listOf(-1.0, -0.1, 0.1, 1.0)) Quiet((if (d < 0) "−" else "+") + (if (abs(d) < 1) "0.1" else "1"), Modifier.width(56.dp)) { c.nudge(d) }
        }
        FadeRow("Fade in", r.fadeIn) { c.fade(it, null, false) }
        FadeRow("Fade out", r.fadeOut) { c.fade(null, it, false) }
        if (r.fadeIn > 0 || r.fadeOut > 0 || c.faded()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Quiet("Play the fade out", Modifier.weight(1f), r.fadeOut > 0) { c.hearFade() }
            Quiet("Same for every track", Modifier.weight(1f), c.rows.size > 1) { c.fade(r.fadeIn, r.fadeOut, true) }
        }
    }
    if (naming) {
        var start by remember { mutableStateOf(Timestamps.show(r.start)) }
        var bad by remember { mutableStateOf(false) }
        val was = remember { start }
        AlertDialog({ naming = false }, { TextButton({ if (start != was && !c.start(r, start)) bad = true else { naming = false; c.refresh() } }) { Text("Done") } }, title = { Text("Track ${n + 1}") }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Artist", r.artist ?: "", Modifier.fillMaxWidth()) { r.artist = it; c.edited = true; changes++ }
            Field("Title", r.title, Modifier.fillMaxWidth()) { r.title = it; c.edited = true; changes++ }
            OutlinedTextField(start, { start = it; bad = false }, Modifier.fillMaxWidth(), label = { Text("Starts at") }, singleLine = true, isError = bad, shape = RoundedCornerShape(12.dp), supportingText = { Text(if (bad) "That time can't be used. It has to be inside the mix, and not on another cut." else "Like 4:05 or 1:02:30.5") })
        } })
    }
}
