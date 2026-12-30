package com.aliveharsh.davplayer
import android.Manifest
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.net.URL

var resumes by mutableIntStateOf(0)

@Composable
fun Files(open: (Uri) -> Unit) {
    var all by remember { mutableStateOf(true) }
    Column {
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(all, { all = true }, { Text("All DAV") })
            FilterChip(!all, { all = false }, { Text("Folders") })
        }
        if (all) AllDav(open) else Folders(open)
    }
}

@Composable
private fun AllDav(open: (Uri) -> Unit) {
    val c = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val allowed = remember(tick, resumes) {
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == 0
    }
    var files by remember { mutableStateOf(emptyList<File>()) }
    var busy by remember { mutableStateOf(false) }
    val auto = c.getSharedPreferences("cfg", 0).getBoolean("scan", true)
    LaunchedEffect(allowed, tick) {
        if (!allowed || (!auto && tick == 0)) return@LaunchedEffect
        busy = true
        files = withContext(Dispatchers.IO) {
            c.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/")) }.flatMap { root ->
                root.walkTopDown().onEnter { it.name != "Android" }.filter { it.isFile && it.extension.equals("dav", true) }.toList()
            }.sortedByDescending { it.lastModified() }
        }
        busy = false
    }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        if (!allowed) Button({
            if (Build.VERSION.SDK_INT >= 30) c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}")))
            else ask.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }) { Text("Allow file access to auto scan") }
        else {
            TextButton({ tick++ }) { Text(if (busy) "Scanning…" else "Rescan · ${files.size} files") }
            LazyColumn {
                items(files) { f ->
                    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { open(Uri.fromFile(f)) }) {
                        Column(Modifier.padding(12.dp)) { Text(f.name); Text("%.1f MB · %s".format(f.length() / 1048576.0, f.parent)) }
                    }
                }
            }
        }
    }
}

private var checked = false

@Composable
fun Updater() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (checked || BuildConfig.REPO.isEmpty() || !c.getSharedPreferences("cfg", 0).getBoolean("update", true)) return@LaunchedEffect
        checked = true
        found = withContext(Dispatchers.IO) {
            runCatching {
                val j = JSONObject(URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").readText())
                j.getString("tag_name").drop(1).toInt() to j.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
            }.getOrNull()?.takeIf { it.first > BuildConfig.VERSION_CODE }
        }
    }
    val u = found ?: return
    AlertDialog({ found = null }, {
        TextButton({
            if (!busy) scope.launch {
                busy = true
                val dm = c.getSystemService(DownloadManager::class.java)
                val id = dm.enqueue(DownloadManager.Request(Uri.parse(u.second))
                    .setDestinationInExternalFilesDir(c, null, "update-${u.first}-${System.currentTimeMillis()}.apk"))
                var state = 0
                while (state != DownloadManager.STATUS_SUCCESSFUL && state != DownloadManager.STATUS_FAILED) {
                    delay(500)
                    dm.query(DownloadManager.Query().setFilterById(id)).use {
                        state = if (it.moveToFirst()) it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else DownloadManager.STATUS_FAILED
                    }
                }
                if (state == DownloadManager.STATUS_SUCCESSFUL) c.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(dm.getUriForDownloadedFile(id), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                busy = false
            }
        }) { Text(if (busy) "Downloading…" else "Update") }
    }, title = { Text("New version available") }, dismissButton = { TextButton({ found = null }) { Text("Later") } })
}
