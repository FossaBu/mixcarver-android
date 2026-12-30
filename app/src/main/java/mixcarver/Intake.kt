package mixcarver

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.*
import java.io.IOException
import java.nio.file.*

/** Turns what Android's file picker gives into files. A file that can be read where it is stays there; any other is copied into the app. */
internal object Intake {
    /** The app may use any folder. */
    fun allowed(): Boolean = Environment.isExternalStorageManager()

    fun add(c: Context, uris: List<Uri>) = State.pool.execute {
        try { State.add(uris.mapNotNull { file(c, it) }) } catch (e: IOException) { State.main.post { State.toast = "Couldn't read that: ${e.message}" } }
    }

    fun folder(c: Context, tree: Uri) = State.pool.execute {
        val p = path(DocumentsContract.getTreeDocumentId(tree))
        if (p != null && allowed()) { State.add(listOf(p)); return@execute }
        try {
            val out = ArrayList<Path>()
            State.main.post { State.toast = "Looking for audio files…" }
            walk(c, tree, DocumentsContract.getTreeDocumentId(tree), out, p)
            State.add(out)
        } catch (e: Exception) { State.main.post { State.toast = "Couldn't read that folder: ${e.message}" } }
    }

    /** Without the right to read whole folders, each file is asked for one by one. */
    private fun walk(c: Context, tree: Uri, id: String, out: MutableList<Path>, at: Path?) {
        val inner = ArrayList<Pair<String, String>>()
        val files = ArrayList<Pair<String, String>>()
        c.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use {
            while (it.moveToNext()) (if (it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) inner else files).add(it.getString(0) to it.getString(1))
        }
        val lists = files.filter { (_, n) -> n.endsWith(".cue", true) || n.endsWith(".txt", true) || n.matches(Regex("(?i)(cover|folder|front)\\.(jpg|png)")) }
        for ((doc, name) in files.sortedBy { it.second.lowercase() }) {
            if (!Media.audio(Paths.get(Exporter.safe(name, 200)))) continue
            val direct = at?.resolve(name)
            if (direct != null && lists.isEmpty() && Files.isReadable(direct)) { out.add(direct); continue }
            val copy = copy(c, DocumentsContract.buildDocumentUriUsingTree(tree, doc), name) ?: continue
            for ((d, n) in lists) copy(c, DocumentsContract.buildDocumentUriUsingTree(tree, d), n, copy.parent) // a tracklist or cover next to it
            out.add(copy)
            if (out.size >= 1000) return
        }
        for ((doc, name) in inner.sortedBy { it.second.lowercase() }) walk(c, tree, doc, out, at?.resolve(name))
    }

    private fun file(c: Context, u: Uri): Path? {
        if (u.scheme == "file") { val p = Paths.get(u.path!!); val debug = c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0; return if (debug || !p.normalize().startsWith(c.dataDir.toPath())) p else null }
        direct(c, u)?.let { if (Files.isReadable(it)) return it }
        return copy(c, u, name(c, u))
    }

    fun name(c: Context, u: Uri): String = try { c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } } catch (e: RuntimeException) { null } ?: u.lastPathSegment ?: "file"

    private fun direct(c: Context, u: Uri): Path? = try {
        val id = if (DocumentsContract.isDocumentUri(c, u)) DocumentsContract.getDocumentId(u) else null
        when {
            u.authority == "com.android.externalstorage.documents" && id != null -> path(id)
            id != null && id.startsWith("raw:") -> Paths.get(id.substring(4))
            id != null && id.matches(Regex("(audio|msf|document):\\d+")) -> stored(c, android.content.ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id.substringAfter(':').toLong()))
            u.authority == MediaStore.AUTHORITY -> stored(c, u)
            else -> null
        }
    } catch (e: RuntimeException) { null }

    @Suppress("DEPRECATION")
    private fun stored(c: Context, u: Uri): Path? = c.contentResolver.query(u, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0)?.let { s -> Paths.get(s) } else null }

    /** "primary:Music/Sets" is a folder on the phone; other names are SD cards. */
    fun path(id: String): Path? {
        val i = id.indexOf(':'); if (i < 0) return null
        val root = if (id.startsWith("primary:")) Environment.getExternalStorageDirectory().path else "/storage/" + id.substring(0, i)
        return Paths.get(root, id.substring(i + 1))
    }

    private fun copy(c: Context, u: Uri, name: String, into: Path? = null): Path? {
        val clean = Exporter.safe(name, 180)
        val dir = into ?: Files.createDirectories(Tools.HOME.resolve("files").resolve(Net.hex(java.security.MessageDigest.getInstance("SHA-1").digest(u.toString().toByteArray())).take(16)))
        val to = dir.resolve(clean)
        val part = dir.resolve("$clean.part")
        try { (c.contentResolver.openInputStream(u) ?: return null).use { Files.copy(it, part, StandardCopyOption.REPLACE_EXISTING) } } catch (e: SecurityException) { return null }
        return Files.move(part, to, StandardCopyOption.REPLACE_EXISTING)
    }
}
