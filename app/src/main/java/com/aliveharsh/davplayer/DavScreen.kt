package com.aliveharsh.davplayer
import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlin.math.abs

private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
private fun Btn(text: String, big: Boolean = false, on: () -> Unit) =
    TextButton(on, Modifier.then(if (big) Modifier.size(72.dp).background(Color(0x66000000), CircleShape) else Modifier)) {
        Text(text, color = Color.White, style = if (big) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium)
    }

@Composable
fun DavScreen(m: PlayerModel, queue: List<Uri>, current: Uri, open: (Uri) -> Unit, back: () -> Unit, shot: (TextureView) -> Unit) {
    val a = LocalContext.current as Activity
    val cfg = remember { a.getSharedPreferences("cfg", 0) }
    val audio = remember { a.getSystemService(AudioManager::class.java) }
    var view by remember { mutableStateOf<TextureView?>(null) }
    var show by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    var touch by remember { mutableIntStateOf(0) }
    var turn by remember { mutableIntStateOf(0) }
    var mode by remember { mutableIntStateOf(cfg.getInt("aspect", 0)) }
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    val i = m.info
    val at = queue.indexOf(current)
    fun go(d: Int) { queue.getOrNull(at + d)?.takeIf { at >= 0 }?.let(open) }
    fun pos() = m.info?.let { it.video[m.frame.coerceIn(0, it.video.lastIndex)].ms } ?: 0L
    fun seekMs(ms: Long) {
        val v = m.info?.video ?: return
        val n = v.binarySearchBy(ms) { it.ms }
        m.seek((if (n < 0) -n - 1 else n).coerceIn(0, v.lastIndex))
        touch++
    }
    DisposableEffect(Unit) {
        onDispose {
            a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            a.window.attributes = a.window.attributes.apply { screenBrightness = -1f }
        }
    }
    LaunchedEffect(show, m.playing, touch, menu) { if (show && m.playing && !menu) { delay(3500); show = false } }
    val startEnded = remember(current) { m.ended }
    LaunchedEffect(m.ended) {
        if (m.ended > startEnded) { show = true; if (cfg.getBoolean("next", true)) go(1) }
    }
    BackHandler { if (!locked) back() else show = true }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).clipToBounds(), contentAlignment = Alignment.Center) {
        if (i != null) {
            val ratio = when (mode) { 3 -> 16f / 9f; 4 -> 4f / 3f; else -> i.width.toFloat() / i.height }
            val side = turn % 180 != 0
            val boxW = if (side) maxHeight else maxWidth
            val boxH = if (side) maxWidth else maxHeight
            val w = when (mode) { 1 -> boxW; 2 -> maxOf(boxW, boxH * ratio); else -> minOf(boxW, boxH * ratio) }
            val h = if (mode == 1) boxH else w / ratio
            AndroidView({ c -> TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    var s: Surface? = null
                    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { s = Surface(t); m.attach(s) }
                    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { m.attach(null); s?.release(); return true }
                    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
                }
                view = this
            } }, Modifier.requiredSize(w, h).rotate(turn.toFloat()))
        }
        val gestures = cfg.getBoolean("gestures", true)
        Box(Modifier.fillMaxSize()
            .pointerInput(locked) {
                detectTapGestures(onTap = { show = !show }, onDoubleTap = { o ->
                    if (!locked && gestures) when {
                        o.x < size.width / 3 -> seekMs(pos() - 10000)
                        o.x > size.width * 2 / 3 -> seekMs(pos() + 10000)
                        else -> m.toggle()
                    }
                })
            }
            .pointerInput(locked) {
                if (locked || !gestures) return@pointerInput
                var axis = 0; var x = 0f; var y = 0f; var left = true; var from = 0L; var vol = 0; var light = .5f
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                fun target() = (from + (x / size.width * 90000).toLong()).coerceIn(0, m.info?.video?.last()?.ms ?: 0)
                detectDragGestures(
                    onDragStart = { o ->
                        axis = 0; x = 0f; y = 0f; left = o.x < size.width / 2; from = pos()
                        vol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        light = a.window.attributes.screenBrightness.takeIf { it >= 0 } ?: .5f
                    },
                    onDragEnd = { if (axis == 1) seekMs(target()); hint = "" },
                    onDragCancel = { hint = "" }
                ) { change, d ->
                    change.consume(); x += d.x; y -= d.y
                    if (axis == 0) axis = if (abs(x) > abs(y)) 1 else if (left) 2 else 3
                    hint = when (axis) {
                        1 -> "Seek ${clock(target())}"
                        2 -> {
                            val b = (light + y / size.height).coerceIn(.02f, 1f)
                            a.window.attributes = a.window.attributes.apply { screenBrightness = b }
                            "Brightness ${(b * 100).toInt()}%"
                        }
                        else -> {
                            val v = (vol + y / size.height * max).toInt().coerceIn(0, max)
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                            "Volume ${v * 100 / max}%"
                        }
                    }
                }
            })
        if (m.status.isNotEmpty()) Text(m.status, color = Color.White)
        if (hint.isNotEmpty()) Text(hint, color = Color.White, style = MaterialTheme.typography.headlineSmall)
        if (show && locked) Box(Modifier.align(Alignment.TopEnd).padding(16.dp)) { Btn("Unlock") { locked = false } }
        if (show && !locked) {
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x99000000)), verticalAlignment = Alignment.CenterVertically) {
                Btn("←") { back() }
                Text(i?.let { davDate(it.video.first().date) } ?: "", Modifier.weight(1f), Color.White, maxLines = 1)
                Btn("Lock") { locked = true }
                Btn("ⓘ") { details = true }
            }
            if (i != null) {
                if (hint.isEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Btn("⏮\uFE0E") { go(-1) }
                    Btn("-10") { seekMs(pos() - 10000) }
                    Btn(if (m.playing) "⏸\uFE0E" else "▶\uFE0E", true) { m.toggle(); touch++ }
                    Btn("+10") { seekMs(pos() + 10000) }
                    Btn("⏭\uFE0E") { go(1) }
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 12.dp)) {
                    Slider(m.frame.toFloat(), { m.seek(it.toInt()); touch++ }, valueRange = 0f..i.video.lastIndex.coerceAtLeast(1).toFloat())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${clock(pos())} / ${clock(i.video.last().ms)}", Modifier.weight(1f), Color.White)
                        Box {
                            Btn("${m.speed}x") { menu = true }
                            DropdownMenu(menu, { menu = false }) {
                                SPEEDS.forEach { s -> DropdownMenuItem({ Text("${s}x") }, { m.speed = s; m.player?.speed = s; menu = false }) }
                            }
                        }
                        Btn(if (m.muted) "🔇" else "🔊") { m.muted = !m.muted; m.player?.muted = m.muted }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Btn(listOf("Fit", "Stretch", "Crop", "16:9", "4:3")[mode]) { mode = (mode + 1) % 5; cfg.edit().putInt("aspect", mode).apply() }
                        Btn("Shot") { view?.let(shot) }
                        Btn("Rotate") { turn = (turn + 90) % 360 }
                        Btn("⛶") {
                            a.requestedOrientation = if (a.resources.configuration.orientation == 1)
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        }
                        Btn("◂F") { m.pause(); m.seek((m.frame - 1).coerceAtLeast(0)) }
                        Btn("F▸") { m.pause(); m.player?.step = 1 }
                    }
                }
            }
        }
    }
    if (details && i != null) AlertDialog({ details = false }, { TextButton({ details = false }) { Text("OK") } },
        title = { Text("Recording info") }, text = {
            Text("Channel: ${i.channel + 1}\nStart: ${davDate(i.video.first().date)}\nEnd: ${davDate(i.video.last().date)}\n" +
                "Resolution: ${i.width}×${i.height}\nFPS: ${if (i.fps > 0) i.fps else "unknown"}\nCodec: ${if (i.hevc) "H.265" else "H.264"}\n" +
                "Audio: ${if (i.audio.isEmpty()) "none" else "${i.rate} Hz"}\nDamaged sections skipped: ${i.damaged}")
        })
}
