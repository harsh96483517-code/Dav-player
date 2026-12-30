package com.aliveharsh.davplayer
import android.content.*
import android.net.Uri
import android.provider.DocumentsContract as D
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

data class Item(val uri: Uri, val name: String, val size: Long, val date: Long, val dir: Boolean)

fun addRecent(c: Context, u: Uri) {
    val p = c.getSharedPreferences("recent", 0)
    val list = listOf(u.toString()) + p.getString("list", "")!!.split("\n").filter { it.isNotEmpty() && it != u.toString() }
    p.edit().putString("list", list.take(20).joinToString("\n")).apply()
}

private fun list(c: Context, tree: Uri, id: String): List<Item> {
    val out = ArrayList<Item>()
    val cols = arrayOf(D.Document.COLUMN_DOCUMENT_ID, D.Document.COLUMN_DISPLAY_NAME, D.Document.COLUMN_SIZE,
        D.Document.COLUMN_LAST_MODIFIED, D.Document.COLUMN_MIME_TYPE)
    c.contentResolver.query(D.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use {
        while (it.moveToNext()) {
            val dir = it.getString(4) == D.Document.MIME_TYPE_DIR
            val name = it.getString(1)
            if (dir || name.substringAfterLast('.').lowercase() in VIDEO_EXT)
                out.add(Item(D.buildDocumentUriUsingTree(tree, it.getString(0)), name, it.getLong(2), it.getLong(3), dir))
        }
    }
    return out
}

private fun share(c: Context, u: List<Uri>) {
    val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType("application/octet-stream")
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(u)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri("", u[0]).apply { u.drop(1).forEach { addItem(ClipData.Item(it)) } }
    c.startActivity(Intent.createChooser(i, "Share"))
}

val SPEEDS = listOf(.25f, .5f, 1f, 2f, 3f, 4f, 8f, 16f, 32f)

@Composable
fun Folders(open: (Uri) -> Unit) {
    val c = LocalContext.current
    val p = remember { c.getSharedPreferences("cfg", 0) }
    var tree by remember { mutableStateOf(p.getString("tree", null)?.let(Uri::parse)) }
    var stack by remember(tree) { mutableStateOf(listOfNotNull(tree?.let { D.getTreeDocumentId(it) })) }
    var files by remember { mutableStateOf(emptyList<Item>()) }
    var sel by remember { mutableStateOf(emptySet<Uri>()) }
    var sort by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Item?>(null) }
    var newName by remember { mutableStateOf("") }
    fun fail() = Toast.makeText(c, "Action failed", Toast.LENGTH_SHORT).show()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) {
            c.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            p.edit().putString("tree", it.toString()).apply(); tree = it
        }
    }
    LaunchedEffect(tree, stack, reload) {
        sel = emptySet()
        val t = tree
        files = if (t == null || stack.isEmpty()) emptyList()
            else withContext(Dispatchers.IO) { runCatching { list(c, t, stack.last()) }.getOrDefault(emptyList()) }
    }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row {
            TextButton({ pick.launch(null) }) { Text("Choose folder / SD") }
            if (stack.size > 1) TextButton({ stack = stack.dropLast(1) }) { Text("Back") }
            TextButton({ sort = (sort + 1) % 3 }) { Text("Sort: " + listOf("Name", "Size", "Date")[sort]) }
        }
        if (sel.isNotEmpty()) Row {
            TextButton({ share(c, sel.toList()) }) { Text("Share (${sel.size})") }
            TextButton({ confirm = true }) { Text("Delete") }
            if (sel.size == 1) TextButton({ renaming = files.first { it.uri in sel }; newName = renaming!!.name }) { Text("Rename") }
        }
        if (files.isEmpty()) Text("No videos or folders here", color = MaterialTheme.colorScheme.onBackground)
        val sorted = when (sort) { 0 -> files.sortedBy { it.name.lowercase() }; 1 -> files.sortedByDescending { it.size }
            else -> files.sortedByDescending { it.date } }.sortedByDescending { it.dir }
        LazyColumn {
            items(sorted) { f ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable {
                    if (f.dir) stack = stack + D.getDocumentId(f.uri) else open(f.uri)
                }) {
                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!f.dir) Checkbox(f.uri in sel, { sel = if (it) sel + f.uri else sel - f.uri })
                        Column {
                            Text(if (f.dir) "📁 ${f.name}" else f.name)
                            if (!f.dir) Text("%.1f MB · %s".format(f.size / 1048576.0,
                                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(f.date))))
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog({ confirm = false }, {
        TextButton({
            sel.forEach { if (!runCatching { D.deleteDocument(c.contentResolver, it) }.getOrDefault(false)) fail() }
            confirm = false; reload++
        }) { Text("Delete") }
    }, dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } }, title = { Text("Delete ${sel.size} file(s) permanently?") })
    renaming?.let { f -> AlertDialog({ renaming = null }, {
        TextButton({
            if (runCatching { D.renameDocument(c.contentResolver, f.uri, newName) }.isFailure) fail()
            renaming = null; reload++
        }) { Text("Rename") }
    }, title = { Text("Rename") }, text = { OutlinedTextField(newName, { newName = it }) }) }
}

@Composable
fun Recent(open: (Uri) -> Unit) {
    val c = LocalContext.current
    val items = remember {
        c.getSharedPreferences("recent", 0).getString("list", "")!!.split("\n").filter { it.isNotEmpty() }.map { s ->
            val u = Uri.parse(s)
            val name = runCatching {
                c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            u to (name ?: u.lastPathSegment ?: "Unavailable file")
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        items(items) { (u, n) -> Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { open(u) }) { Text(n, Modifier.padding(16.dp)) } }
    }
}

@Composable
fun Settings() {
    val p = LocalContext.current.getSharedPreferences("cfg", 0)
    var resume by remember { mutableStateOf(p.getBoolean("resume", true)) }
    var muted by remember { mutableStateOf(p.getBoolean("muted", false)) }
    var speed by remember { mutableFloatStateOf(p.getFloat("speed", 1f)) }
    val color = MaterialTheme.colorScheme.onBackground
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row { Text("Resume playback", Modifier.weight(1f), color); Switch(resume, { resume = it; p.edit().putBoolean("resume", it).apply() }) }
        Row { Text("Start muted", Modifier.weight(1f), color); Switch(muted, { muted = it; p.edit().putBoolean("muted", it).apply() }) }
        for ((k, label) in listOf("scan" to "Auto scan DAV files", "update" to "Auto update check")) {
            var on by remember { mutableStateOf(p.getBoolean(k, true)) }
            Row { Text(label, Modifier.weight(1f), color); Switch(on, { on = it; p.edit().putBoolean(k, it).apply() }) }
        }
        Button({
            val all = SPEEDS
            speed = all[(all.indexOf(speed) + 1) % all.size]; p.edit().putFloat("speed", speed).apply()
        }) { Text("Default speed: ${speed}x") }
        val c = LocalContext.current
        for ((k, label) in listOf("gestures" to "Gesture controls", "next" to "Auto-play next")) {
            var on by remember { mutableStateOf(p.getBoolean(k, true)) }
            Row { Text(label, Modifier.weight(1f), color); Switch(on, { on = it; p.edit().putBoolean(k, it).apply() }) }
        }
        var theme by remember { mutableIntStateOf(p.getInt("theme", 1)) }
        Button({ theme = (theme + 1) % 3; p.edit().putInt("theme", theme).apply(); themeTick++ }) { Text("Theme: " + listOf("System", "Dark", "Light")[theme]) }
        Button({ p.edit().putInt("accent", (p.getInt("accent", 0) + 1) % ACCENTS.size).apply(); themeTick++ }) { Text("Change accent color") }
        Button({
            for (n in listOf("recent", "resume")) c.getSharedPreferences(n, 0).edit().clear().apply()
            Toast.makeText(c, "History cleared", Toast.LENGTH_SHORT).show()
        }) { Text("Clear history") }
        HorizontalDivider()
        Text("About\nDAV Player ${BuildConfig.VERSION_NAME} by ALIVE HARSH\nPlays DHAV recordings (H.264/H.265).", color = color)
    }
}
