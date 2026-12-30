package com.aliveharsh.davplayer
import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.*
import java.io.FileInputStream

class PlayerModel(app: Application) : AndroidViewModel(app) {
    var info by mutableStateOf<DavInfo?>(null); private set
    var status by mutableStateOf("Open a CP Plus .dav recording")
    var frame by mutableIntStateOf(0)
    var ended by mutableIntStateOf(0)
    var playing by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var muted by mutableStateOf(false)
    var player: Player? = null; private set
    private var pfd: ParcelFileDescriptor? = null
    private var stream: FileInputStream? = null
    private var surface: Surface? = null
    private var key = ""
    private var job: Job? = null
    private val prefs = app.getSharedPreferences("resume", 0)

    fun open(uri: Uri) {
        addRecent(getApplication(), uri)
        val cfg = getApplication<Application>().getSharedPreferences("cfg", 0)
        speed = cfg.getFloat("speed", 1f); muted = cfg.getBoolean("muted", false)
        job?.cancel(); release(); info = null; playing = false; key = uri.toString(); status = "Analysing file…"
        job = viewModelScope.launch {
            try {
                val (p, s, i) = withContext(Dispatchers.IO) {
                    val p = getApplication<Application>().contentResolver.openFileDescriptor(uri, "r")!!
                    val s = FileInputStream(p.fileDescriptor)
                    Triple(p, s, parseDav(s.channel))
                }
                stream?.close(); pfd?.close(); pfd = p; stream = s
                frame = (if (cfg.getBoolean("resume", true)) prefs.getInt(key, 0) else 0).coerceIn(0, i.video.lastIndex); info = i; status = ""; playing = true; start()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Cannot open file" }
        }
    }
    fun attach(s: Surface?) { if (s == null) release(); surface = s; start() }
    private fun start() {
        val i = info ?: return; val s = surface ?: return; val c = stream?.channel ?: return
        if (player != null) return
        player = Player(c, i, s, frame, { frame = it }, { playing = false; ended++ }, { status = it; playing = false })
            .also { it.speed = speed; it.muted = muted; it.playing = playing; it.start() }
    }
    fun release() {
        player?.close(); player = null; playing = false
        if (key.isNotEmpty() && info != null) prefs.edit().putInt(key, if (frame >= info!!.video.lastIndex) 0 else frame).apply()
    }
    fun toggle() {
        val p = player ?: return
        if (!playing && frame >= info!!.video.lastIndex) p.seek = 0
        playing = !playing; p.playing = playing
    }
    fun seek(f: Int) { frame = f; player?.seek = f }
    fun pause() { playing = false; player?.playing = false }
    override fun onCleared() { release(); stream?.close(); pfd?.close() }
}

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<Uri?>(null)
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (b == null) incoming = intent.data
        setContent {
            val p = getSharedPreferences("cfg", 0)
            val tick = themeTick
            val theme = remember(tick) { p.getInt("theme", 1) }
            val accent = remember(tick) { Color(ACCENTS[p.getInt("accent", 0) % ACCENTS.size]) }
            val dark = theme == 1 || theme == 0 && isSystemInDarkTheme()
            MaterialTheme(if (dark) darkColorScheme(primary = accent) else lightColorScheme(primary = accent)) { App(incoming, { incoming = null }) }
        }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); incoming = i.data }

    override fun onResume() { super.onResume(); resumes++ }

    private fun screenshot(t: TextureView) {
        val bmp = t.bitmap ?: return
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "dav_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        }
        val ok = runCatching {
            val u = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
            contentResolver.openOutputStream(u)!!.use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }.isSuccess
        Toast.makeText(this, if (ok) "Screenshot saved" else "Screenshot failed", Toast.LENGTH_SHORT).show()
    }

    @Composable
    private fun App(uri: Uri?, consumed: () -> Unit, m: PlayerModel = viewModel()) {
        var tab by remember { mutableIntStateOf(0) }
        var playing by remember { mutableStateOf<Uri?>(null) }
        var queue by remember { mutableStateOf(emptyList<Uri>()) }
        val open = { u: Uri, l: List<Uri> -> queue = l; m.open(u); playing = u }
        LaunchedEffect(uri) { if (uri != null) { m.open(uri); playing = uri; consumed() } }
        val full = playing != null
        val light = MaterialTheme.colorScheme.background.red > .5f
        LaunchedEffect(full, resumes, light, playing) {
            val w = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
            if (full) w.hide(bars) else w.show(bars)
            w.isAppearanceLightStatusBars = light && playing == null
        }
        Updater()
        Scaffold(bottomBar = {
            if (playing == null) NavigationBar {
                listOf("Library", "Folders", "Favorites", "Settings").forEachIndexed { n, s ->
                    NavigationBarItem(tab == n, { tab = n }, { Text(listOf("▶", "▤", "♥", "⚙")[n]) }, label = { Text(s) })
                }
            }
        }) { pad ->
            Box(Modifier.padding(if (playing == null) pad else PaddingValues())) {
                val current = playing
                if (current == null) when (tab) {
                    0 -> Library(false, open)
                    1 -> Folders { open(it, listOf(it)) }
                    2 -> Library(true, open)
                    else -> Settings()
                } else DavScreen(m, queue, current, { open(it, queue) }, { playing = null }, ::screenshot)
            }
        }
    }

    override fun onStop() { super.onStop(); androidx.lifecycle.ViewModelProvider(this)[PlayerModel::class.java].pause() }
}
