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
                frame = (if (cfg.getBoolean("resume", true)) prefs.getInt(key, 0) else 0).coerceIn(0, i.video.lastIndex); info = i; status = ""; start()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Cannot open file" }
        }
    }
    fun attach(s: Surface?) { if (s == null) release(); surface = s; start() }
    private fun start() {
        val i = info ?: return; val s = surface ?: return; val c = stream?.channel ?: return
        if (player != null) return
        player = Player(c, i, s, frame, { frame = it }, { playing = false }, { status = it; playing = false })
            .also { it.speed = speed; it.muted = muted; it.start() }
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
        val open = { u: Uri, l: List<Uri> -> queue = l; if (isDav(u) || u.scheme == "content" && u.lastPathSegment?.contains('.') != true) m.open(u); playing = u }
        LaunchedEffect(uri) { if (uri != null) { m.open(uri); playing = uri; consumed() } }
        val dav = playing?.let { isDav(it) || it.lastPathSegment?.contains('.') != true } == true
        val land = androidx.compose.ui.platform.LocalConfiguration.current.orientation == 2
        val full = playing != null && (land || !dav)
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
            Box(Modifier.padding(pad)) {
                val current = playing
                if (current == null) when (tab) {
                    0 -> Library(false, open)
                    1 -> Folders { open(it, listOf(it)) }
                    2 -> Library(true, open)
                    else -> Settings()
                } else if (dav) {
                    androidx.activity.compose.BackHandler { playing = null }
                    Screen(m)
                } else VideoPlayer(current, queue) { playing = null }
            }
        }
    }

    @Composable
    private fun Screen(m: PlayerModel) {
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) {
            runCatching { contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            m.open(it) } }
        var view by remember { mutableStateOf<TextureView?>(null) }
        var turn by remember { mutableIntStateOf(0) }
        var details by remember { mutableStateOf(false) }
        val i = m.info
        val land = androidx.compose.ui.platform.LocalConfiguration.current.orientation == 2
        var show by remember { mutableStateOf(true) }
        Column(Modifier.fillMaxSize().background(Color(0xFF05080C)).padding(12.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth().clickable { show = !show }, contentAlignment = Alignment.Center) {
                if (i != null) {
                    val ratio = i.width.toFloat() / i.height
                    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val side = turn % 180 != 0
                        val w = if (side) minOf(maxHeight, maxWidth * ratio) else minOf(maxWidth, maxHeight * ratio)
                        AndroidView({ c -> TextureView(c).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                var s: Surface? = null
                                override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { s = Surface(t); m.attach(s) }
                                override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
                                override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { m.attach(null); s?.release(); return true }
                                override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
                            }
                            view = this
                        } }, Modifier.requiredSize(w, w / ratio).rotate(turn.toFloat()))
                    }
                }
                if (m.status.isNotEmpty()) Text(m.status, color = Color.White)
            }
            if (!land || show || i == null) Column(Modifier.fillMaxWidth().background(Color(0x1AFFFFFF), RoundedCornerShape(28.dp))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(28.dp)).padding(12.dp)) {
                if (i != null) {
                    val f = i.video[m.frame.coerceIn(0, i.video.lastIndex)]
                    Text(davDate(f.date), color = Color.White)
                    Slider(m.frame.toFloat(), { m.seek(it.toInt()) }, valueRange = 0f..i.video.lastIndex.coerceAtLeast(1).toFloat())
                    val n = SPEEDS.indexOf(m.speed).coerceAtLeast(0)
                    Text("Speed ${m.speed}x" + if (m.speed >= 8f) " (keyframes only)" else "", color = Color.White)
                    Slider(n.toFloat(), { m.speed = SPEEDS[Math.round(it)]; m.player?.speed = m.speed },
                        valueRange = 0f..SPEEDS.lastIndex.toFloat(), steps = SPEEDS.size - 2)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ m.toggle() }) { Text(if (m.playing) "Pause" else "Play") }
                        TextButton({ m.pause(); m.seek((m.frame - 1).coerceAtLeast(0)) }) { Text("◀ Frame") }
                        TextButton({ m.pause(); m.player?.step = 1 }) { Text("Frame ▶") }
                        FilterChip(m.muted, { m.muted = !m.muted; m.player?.muted = m.muted }, { Text("Mute") })
                        TextButton({ view?.let { screenshot(it) } }) { Text("Shot") }
                        TextButton({ turn = (turn + 90) % 360 }) { Text("Rotate") }
                        TextButton({
                            requestedOrientation = if (resources.configuration.orientation == 1)
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        }) { Text("Landscape") }
                        TextButton({ details = true }) { Text("Info") }
                    }
                }
                Button({ pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) { Text("Open DAV file") }
            }
        }
        if (details && i != null) AlertDialog({ details = false }, { TextButton({ details = false }) { Text("OK") } },
            title = { Text("Recording info") }, text = {
                Text("Channel: ${i.channel + 1}\nStart: ${davDate(i.video.first().date)}\nEnd: ${davDate(i.video.last().date)}\n" +
                    "Duration: ${i.video.last().ms / 1000} s\nResolution: ${i.width}×${i.height}\nFPS: ${if (i.fps > 0) i.fps else "unknown"}\n" +
                    "Codec: ${if (i.hevc) "H.265" else "H.264"}\nAudio: ${if (i.audio.isEmpty()) "none" else if (i.audioCodec in listOf(10, 12, 14, 16, 22, 26)) "${i.rate} Hz" else "unsupported codec"}\n" +
                    "Damaged sections skipped: ${i.damaged}")
            })
    }
    override fun onStop() { super.onStop(); exo?.pause(); androidx.lifecycle.ViewModelProvider(this)[PlayerModel::class.java].pause() }
}
