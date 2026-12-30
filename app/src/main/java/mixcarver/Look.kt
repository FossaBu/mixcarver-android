package mixcarver

import kotlinx.coroutines.launch
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import mixcarver.Model.*

internal val MINT = Color(0xFF5EEAD4)
internal val SKY = Color(0xFF7DD3FC)
internal val CORAL = Color(0xFFFB7185)
internal val YELLOW = Color(0xFFFACC15)
private val BRIGHT = listOf(MINT, SKY, CORAL, YELLOW)
private val DEEP = listOf(Color(0xFF14B8A6), Color(0xFF38A3DB), Color(0xFFF0526B), Color(0xFFD9A406)) // the same ones for a light background
private var light by mutableStateOf(false)
/** The colour of a track in Listen and cut. */
internal fun tone(n: Int) = (if (light) DEEP else BRIGHT)[n % 4]

private val DARK = darkColorScheme(primary = MINT, onPrimary = Color(0xFF07332D), primaryContainer = Color(0xFF1D4742), onPrimaryContainer = Color(0xFFD5FBF4),
    secondary = SKY, onSecondary = Color(0xFF06303F), secondaryContainer = Color(0xFF1D4742), onSecondaryContainer = Color(0xFFD5FBF4), tertiary = YELLOW, error = CORAL, onError = Color(0xFF3F0812),
    background = Color(0xFF14151B), onBackground = Color(0xFFE8E9F0), surface = Color(0xFF14151B), onSurface = Color(0xFFE8E9F0), surfaceVariant = Color(0xFF282A35), onSurfaceVariant = Color(0xFF9FA2B4),
    surfaceContainerLowest = Color(0xFF14151B), surfaceContainerLow = Color(0xFF1E1F27), surfaceContainer = Color(0xFF1E1F27), surfaceContainerHigh = Color(0xFF23242E), surfaceContainerHighest = Color(0xFF282A35), outline = Color(0xFF5A5D70), outlineVariant = Color(0xFF343640))
private val LIGHT = lightColorScheme(primary = Color(0xFF0F766E), onPrimary = Color.White, primaryContainer = Color(0xFFCDEFE9), onPrimaryContainer = Color(0xFF07332D),
    secondary = Color(0xFF0369A1), onSecondary = Color.White, secondaryContainer = Color(0xFFCDEFE9), onSecondaryContainer = Color(0xFF07332D), tertiary = Color(0xFF8A6500), error = Color(0xFFBE123C), onError = Color.White,
    background = Color(0xFFF5F6FA), onBackground = Color(0xFF1B1B2F), surface = Color(0xFFF5F6FA), onSurface = Color(0xFF1B1B2F), surfaceVariant = Color(0xFFE8EAF2), onSurfaceVariant = Color(0xFF5D6072),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE8EAF2), outline = Color(0xFF8A8DA0), outlineVariant = Color(0xFFDADCE6))

@Composable internal fun dark() = when (Prefs.look) { Prefs.Look.DARK -> true; Prefs.Look.LIGHT -> false; Prefs.Look.PHONE -> isSystemInDarkTheme() }

@Composable internal fun Theme(content: @Composable () -> Unit) { val d = dark(); SideEffect { light = !d }; MaterialTheme(if (dark()) DARK else LIGHT) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content) } }

/** Material's own icon shapes, only the few that are used. */
internal object Icons {
    private fun icon(d: String) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(Color.Black)).build()
    val back = icon("M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20z")
    val gear = icon("M3,17v2h6v-2H3zM3,5v2h10V5H3zM13,21v-2h8v-2h-8v-2h-2v6H13zM7,9v2H3v2h4v2h2V9H7zM21,13v-2H11v2H21zM15,9h2V7h4V5h-4V3h-2V9z")
    val log = icon("M4,18h10v-2H4V18zM4,13h16v-2H4V13zM4,6v2h16V6H4z")
    val more = icon("M12,8a2,2 0,1 0,0 -4a2,2 0,1 0,0 4zM12,14a2,2 0,1 0,0 -4a2,2 0,1 0,0 4zM12,20a2,2 0,1 0,0 -4a2,2 0,1 0,0 4z")
    val play = icon("M8,5v14l11,-7z")
    val stop = icon("M6,6h12v12H6z")
    val pause = icon("M6,19h4V5H6v14zM14,5v14h4V5h-4z")
    val close = icon("M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z")
    val go = icon("M12,4l-1.41,1.41L16.17,11H4v2h12.17l-5.58,5.59L12,20l8,-8z")
    val down = icon("M7,10l5,5 5,-5z")
}

@Composable internal fun muted() = MaterialTheme.colorScheme.onSurfaceVariant
@Composable internal fun Small(s: String, m: Modifier = Modifier, color: Color = muted(), lines: Int = Int.MAX_VALUE) = Text(s, m, color = color, fontSize = 13.sp, lineHeight = 18.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
@Composable internal fun Head(s: String, m: Modifier = Modifier) = Text(s, m.semantics { heading() }, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)

@Composable internal fun Panel(m: Modifier = Modifier, gap: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) =
    Surface(m.fillMaxWidth(), RoundedCornerShape(16.dp), MaterialTheme.colorScheme.surfaceContainerLow, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) { Column(Modifier.padding(14.dp), Arrangement.spacedBy(gap), content = content) }

@Composable internal fun IconBtn(icon: ImageVector, name: String, m: Modifier = Modifier, on: Boolean = true, click: () -> Unit) = IconButton(click, m, on) { Icon(icon, name) }
@Composable internal fun Btn(s: String, m: Modifier = Modifier, on: Boolean = true, click: () -> Unit) = Button(click, m.heightIn(min = 48.dp), on, RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 16.dp)) { Text(s, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
@Composable internal fun Quiet(s: String, m: Modifier = Modifier, on: Boolean = true, click: () -> Unit) = OutlinedButton(click, m.heightIn(min = 44.dp), on, RoundedCornerShape(12.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(s, maxLines = 1, overflow = TextOverflow.Ellipsis) }

@Composable internal fun SwitchRow(title: String, note: String?, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).then(if (enabled) Modifier.clickable(role = Role.Switch) { change(!on) } else Modifier.alpha(0.5f)).padding(vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); if (note != null) Small(note) }
        Switch(on, null, enabled = enabled, colors = SwitchDefaults.colors(uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant))
    }

/** A setting with a few choices, opened by tapping. */
@Composable internal fun <T> PickRow(title: String, value: T, all: List<T>, label: (T) -> String, note: String? = null, enabled: Boolean = true, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).then(if (enabled) Modifier.clickable { open = true } else Modifier.alpha(0.5f)).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); if (note != null) Small(note) }
        Box(Modifier.widthIn(max = 190.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Text(label(value), Modifier.weight(1f, false), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp); Icon(Icons.down, null, tint = MaterialTheme.colorScheme.primary) }
            DropdownMenu(open, { open = false }) { for (x in all) DropdownMenuItem({ Text(label(x), color = if (x == value) MaterialTheme.colorScheme.primary else Color.Unspecified) }, { open = false; choose(x) }) }
        }
    }
}

/** Keeps its own text while it is being typed in, and takes a new value from outside otherwise. */
@Composable internal fun Field(label: String, value: String, m: Modifier = Modifier, type: KeyboardType = KeyboardType.Text, one: Boolean = true, change: (String) -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue(value)) }
    if (text.text != value) text = TextFieldValue(value, TextRange(value.length))
    OutlinedTextField(text, { text = it; if (it.text != value) change(it.text) }, m, label = { Text(label) }, singleLine = one, maxLines = if (one) 1 else 8, shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = if (one) ImeAction.Next else ImeAction.Default))
}

@Composable internal fun Badge(s: String, color: Color) = Text(s, Modifier.background(color.copy(alpha = 0.16f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp), color = color, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)

@Composable internal fun Picture(i: Item, m: Mark?, size: Dp, round: Dp = 8.dp) {
    State.tick
    val px = with(LocalDensity.current) { size.roundToPx() }
    val b = State.picture(i, m, px)
    val square = if (i.file == null) Prefs.linkSquare else Prefs.fileSquare
    Box(Modifier.size(size).clip(RoundedCornerShape(round)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = if (square) ContentScale.Crop else ContentScale.Fit)
        else Image(androidx.compose.ui.res.painterResource(io.github.fossabu.mixcarver.R.drawable.ic_logo), null, Modifier.fillMaxSize(0.55f), alpha = 0.45f)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Bar(title: String, back: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) = TopAppBar(
    { if (back == null) Row(verticalAlignment = Alignment.CenterVertically) { Image(androidx.compose.ui.res.painterResource(io.github.fossabu.mixcarver.R.drawable.ic_logo), null, Modifier.size(34.dp).background(Color(0xFF1B1B2F), RoundedCornerShape(9.dp)).padding(3.dp)); Spacer(Modifier.width(10.dp)); Text(title, fontWeight = FontWeight.SemiBold) } else Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 18.sp) },
    navigationIcon = { if (back != null) IconBtn(Icons.back, "Back", click = back) }, actions = actions, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))

/** A box with a question. Shown by putting it in Nav.box. */
@Composable internal fun Ask(title: String, yes: String, act: () -> Unit, no: String? = "Cancel", other: Pair<String, () -> Unit>? = null, body: @Composable ColumnScope.() -> Unit) = AlertDialog({ Nav.box = null },
    { Column(horizontalAlignment = Alignment.End) { TextButton({ Nav.box = null; act() }) { Text(yes) }; if (other != null) TextButton({ Nav.box = null; other.second() }) { Text(other.first) }; if (no != null) TextButton({ Nav.box = null }) { Text(no, color = muted()) } } },
    title = { Text(title, fontSize = 20.sp) }, text = { Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), content = body) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)

internal fun tell(title: String, text: String) { Nav.box = { Ask(title, "OK", {}, null) { Text(text) } } }
internal fun long(s: Double): String { val t = Math.round(s); return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }

/** Shows State.toast. Not keyed on the text itself: clearing it would stop the message before anyone sees it. */
@Composable internal fun Toasts(snack: SnackbarHostState) = LaunchedEffect(snack) {
    androidx.compose.runtime.snapshotFlow { State.toast }.collect { m ->
        if (m != null) { State.toast = null; snack.currentSnackbarData?.dismiss(); launch { snack.showSnackbar(m) } }
    }
}
