package mixcarver

import android.Manifest
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.*
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import mixcarver.Model.*
import java.nio.file.*

internal sealed interface Page {
    data object Home : Page
    class Song(val item: Item) : Page
    data object Cut : Page
    data object Settings : Page
    data object Log : Page
    data object Queue : Page
}

internal object Nav {
    val pages = mutableStateListOf<Page>(Page.Home)
    /** A question or a sheet over the screen. */
    var box by mutableStateOf<(@Composable () -> Unit)?>(null)
    fun open(p: Page) { if (pages.last() != p) pages.add(p) }
    fun back() { if (pages.size > 1) pages.removeAt(pages.size - 1) }
}

class MainActivity : ComponentActivity() {
    private var got: (List<Uri>) -> Unit = {}
    private val files = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) got(it) }
    private val one = registerForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) got(listOf(it)) }
    private val folder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) got(listOf(it)) }
    private var then: () -> Unit = {}
    private val allow = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { then() }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        here = this
        setContent {
            val dark = dark()
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                enableEdgeToEdge(style, style)
            }
            Theme { App() }
        }
        if (saved == null) take(intent)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }
    override fun onStart() { super.onStart(); here = this; State.visible = true; State.touch() }
    override fun onStop() { super.onStop(); State.visible = false; if (!isChangingConfigurations) Start.stop(); if (!isChangingConfigurations) State.cutter?.let { if (it.player.playing()) it.toggle() }; State.autosave() }
    override fun onDestroy() { if (here === this) here = null; super.onDestroy() }

    /** Something shared from another app. */
    private fun take(i: Intent) {
        @Suppress("DEPRECATION")
        val l = when (i.action) {
            Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { listOf(it) }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            else -> return
        }
        while (Nav.pages.size > 1 && Nav.pages.last() != Page.Cut) Nav.back()
        if (!l.isNullOrEmpty()) Intake.add(this, l) else i.getStringExtra(Intent.EXTRA_TEXT)?.let { if (!State.add(it)) State.toast = "There is no link in what was shared." }
        setIntent(Intent())
    }

    private fun need(vararg p: String, go: () -> Unit) {
        val missing = p.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) go() else { then = go; allow.launch(missing.toTypedArray()) }
    }
    /** With this, music is used where it lies. Without it, each file is copied into the app first. */
    private val music = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun pickMusic() = need(music) { got = { Intake.add(this, it) }; start { files.launch(arrayOf("audio/*", "application/ogg", "application/octet-stream")) } }
    fun pickMusicFolder() = need(music) { got = { Intake.folder(this, it[0]) }; start { folder.launch(null) } }
    fun pickFolder(use: (Uri) -> Unit) { got = { use(it[0]) }; start { folder.launch(null) } }
    fun pickFile(vararg type: String, use: (Uri) -> Unit) { got = { use(it[0]) }; start { one.launch(arrayOf(*type)) } }
    private fun start(f: () -> Unit) { try { f() } catch (e: ActivityNotFoundException) { State.toast = "This phone has no file picker." } }

    fun notifications(go: () -> Unit) {
        if (Build.VERSION.SDK_INT < 33 || Prefs.p.getBoolean("askedNotify", false)) { go(); return }
        Prefs.p.edit().putBoolean("askedNotify", true).apply()
        need(Manifest.permission.POST_NOTIFICATIONS, go = go)
    }

    fun allowAll() {
        try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (e: ActivityNotFoundException) { try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (e: ActivityNotFoundException) { State.toast = "Allow it in the phone's settings, under Special app access." } }
    }

    fun web(url: String) { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: ActivityNotFoundException) { State.toast = "No app can open that link." } }

    fun share(title: String, text: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text), title))

    fun openFolder(p: Path) {
        val root = Environment.getExternalStorageDirectory().toPath()
        val id = if (p.startsWith(root)) "primary:" + root.relativize(p) else if (p.nameCount > 2) p.getName(1).toString() + ":" + (if (p.nameCount > 2) p.subpath(2, p.nameCount) else "") else return
        val u = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", id)
        // Without a grant flag: this app does not own the address, so Android refuses the whole thing. The file manager needs none.
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: RuntimeException) { Work.log("Open folder: ${e.message}"); State.toast = "It is in " + shown(p.toString()) }
    }

    companion object { internal var here: MainActivity? = null }
}

/** A folder as people know it: "Download/Mixcarver". */
internal fun shown(p: String): String { val root = Environment.getExternalStorageDirectory().path; return if (p.startsWith("$root/")) p.substring(root.length + 1) else if (p == root) "Phone storage" else p.removePrefix("/storage/") }

@Composable private fun App() {
    val page = Nav.pages.last()
    BackHandler(Nav.pages.size > 1) { if (page == Page.Cut) leaveCut() else Nav.back() }
    val keep = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    keep.SaveableStateProvider(when (page) { is Page.Song -> "song" + System.identityHashCode(page.item); else -> page.toString() }) {
        when (page) { Page.Home -> HomeScreen(); is Page.Song -> SongScreen(page.item); Page.Cut -> CutScreen(); Page.Settings -> SettingsScreen(); Page.Log -> LogScreen(); Page.Queue -> QueueScreen() }
    }
    Nav.box?.invoke()
    val q = Work.question
    if (q != null) AlertDialog({ }, { androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.End) { q.answers.forEachIndexed { n, a -> TextButton({ q.reply.complete(n) }) { Text(a) } } } }, title = { Text(q.title) }, text = { Text(q.text) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
}
