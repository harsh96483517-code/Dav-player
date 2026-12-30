package com.aliveharsh.davplayer
import android.content.*
import android.graphics.*
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.util.Size
import android.view.ViewGroup.LayoutParams
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.*
import androidx.media3.common.Player as Player_
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import java.io.*

val VIDEO_EXT = setOf("mp4","mkv","avi","mov","3gp","webm","m4v","ts","mts","m2ts","dav","dhav")
fun isDav(u: Uri) = u.lastPathSegment?.substringAfterLast('.')?.lowercase() in setOf("dav", "dhav")
var exo: ExoPlayer? = null

class Meta(val bmp: Bitmap?, val info: String)
private val gate = Semaphore(2)

private fun davThumb(f: File): Pair<Bitmap?, DavInfo> = FileInputStream(f).use { s ->
    val i = parseDav(s.channel)
    var bmp: Bitmap? = null
    var codec: MediaCodec? = null
    try {
        val mime = if (i.hevc) "video/hevc" else "video/avc"
        val k = i.video.first { it.key }
        codec = MediaCodec.createDecoderByType(mime)
        val fmt = MediaFormat.createVideoFormat(mime, i.width, i.height)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, k.size)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        codec.configure(fmt, null, null, 0); codec.start()
        val inp = codec.dequeueInputBuffer(100000)
        codec.getInputBuffer(inp)!!.put(read(s.channel, k.offset, k.size))
        codec.queueInputBuffer(inp, 0, k.size, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val out = MediaCodec.BufferInfo()
        for (n in 0 until 50) {
            val o = codec.dequeueOutputBuffer(out, 20000)
            if (o < 0) continue
            codec.getOutputImage(o)?.let { img ->
                val r = img.cropRect
                val w = r.width(); val h = r.height()
                val px = IntArray((w / 4) * (h / 4))
                val (y, u, v) = img.planes.toList()
                for (row in 0 until h / 4) for (col in 0 until w / 4) {
                    val x = r.left + col * 4; val yy = r.top + row * 4
                    val l = y.buffer.get(yy * y.rowStride + x * y.pixelStride).toInt() and 255
                    val c = (yy / 2) * u.rowStride + (x / 2) * u.pixelStride
                    val cb = (u.buffer.get(c).toInt() and 255) - 128
                    val cr = (v.buffer.get((yy / 2) * v.rowStride + (x / 2) * v.pixelStride).toInt() and 255) - 128
                    px[row * (w / 4) + col] = Color.rgb((l + 1.4f * cr).toInt().coerceIn(0, 255),
                        (l - .34f * cb - .71f * cr).toInt().coerceIn(0, 255), (l + 1.77f * cb).toInt().coerceIn(0, 255))
                }
                bmp = Bitmap.createBitmap(px, w / 4, h / 4, Bitmap.Config.ARGB_8888)
            }
            codec.releaseOutputBuffer(o, false); break
        }
    } catch (_: Exception) {
    } finally { runCatching { codec?.release() } }
    bmp to i
}

private fun load(c: Context, f: File): Meta {
    val key = "${f.path.hashCode()}_${f.lastModified()}"
    val jpg = File(c.cacheDir, "$key.jpg"); val txt = File(c.cacheDir, "$key.txt")
    if (txt.exists()) return Meta(BitmapFactory.decodeFile(jpg.path), txt.readText())
    var bmp: Bitmap? = null
    var info = ""
    runCatching {
        if (isDav(Uri.fromFile(f))) {
            val (b, i) = davThumb(f); bmp = b
            info = "${time(i.video.last().ms)} · ${i.width}×${i.height}"
        } else MediaMetadataRetriever().let { r ->
            try {
                r.setDataSource(f.path)
                fun m(k: Int) = r.extractMetadata(k) ?: "?"
                info = "${time(m(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0)} · " +
                    "${m(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)}×${m(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)}"
                bmp = if (Build.VERSION.SDK_INT >= 29) ThumbnailUtils.createVideoThumbnail(f, Size(480, 270), null)
                    else r.frameAtTime?.let { Bitmap.createScaledBitmap(it, 480, 480 * it.height / it.width, true) }
            } finally { r.release() }
        }
    }
    bmp?.let { b -> runCatching { jpg.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) } } }
    if (bmp != null) runCatching { txt.writeText(info) }
    return Meta(bmp, info)
}

private fun time(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Library(favOnly: Boolean, open: (Uri, List<Uri>) -> Unit) {
    val c = LocalContext.current
    val cfg = remember { c.getSharedPreferences("cfg", 0) }
    var tick by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val allowed = remember(tick, resumes) {
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else c.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == 0
    }
    var files by remember { mutableStateOf(emptyList<File>()) }
    var query by remember { mutableStateOf("") }
    var grid by remember { mutableStateOf(cfg.getBoolean("grid", true)) }
    var sort by remember { mutableIntStateOf(cfg.getInt("sort", 0)) }
    var filter by remember { mutableIntStateOf(0) }
    var info by remember { mutableStateOf<File?>(null) }
    var list by remember { mutableStateOf(playlist(c)) }
    var times by remember { mutableStateOf(emptyMap<String, Long>()) }
    var favs by remember { mutableStateOf(cfg.getStringSet("favs", emptySet())!!.toSet()) }
    LaunchedEffect(allowed, tick) {
        times = withContext(Dispatchers.IO) { durations(c) }
        if (allowed) files = withContext(Dispatchers.IO) {
            c.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/")) }.flatMap { root ->
                root.walkTopDown().onEnter { it.name != "Android" && !it.name.startsWith(".") }
                    .filter { it.isFile && it.extension.lowercase() in VIDEO_EXT }.toList()
            }
        }
    }
    val recent = remember(resumes) { c.getSharedPreferences("recent", 0).getString("list", "")!!.split("\n") }
    val shown = files.filter {
        it.path.contains(query, true) && (!favOnly || it.path in favs) &&
            (filter != 1 || Uri.fromFile(it).toString() in recent) && (filter != 2 || isDav(Uri.fromFile(it))) && (filter != 3 || it.path in list)
    }.let { l -> when (sort) { 0 -> l.sortedByDescending { it.lastModified() }; 1 -> l.sortedBy { it.name.lowercase() }
        2 -> l.sortedByDescending { it.length() }; else -> l.sortedByDescending { times[it.path] ?: 0 } } }.let { l -> if (filter == 3) l.sortedBy { list.indexOf(it.path) } else l }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        if (!allowed) Button({
            if (Build.VERSION.SDK_INT >= 30) c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}")))
            else ask.launch(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }) { Text("Allow file access to see videos") }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search name or folder") },
            singleLine = true, shape = RoundedCornerShape(24.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Recent", "DAV", "Playlist").forEachIndexed { n, s -> FilterChip(filter == n, { filter = n }, { Text(s) }) }
            AssistChip({ sort = (sort + 1) % 4; cfg.edit().putInt("sort", sort).apply() }, { Text(listOf("Newest", "A–Z", "Largest", "Longest")[sort]) })
            AssistChip({ grid = !grid; cfg.edit().putBoolean("grid", grid).apply() }, { Text(if (grid) "List" else "Grid") })
            AssistChip({ tick++ }, { Text("Refresh") })
        }
        info?.let { f ->
            val text by produceState("Loading…", f) { value = withContext(Dispatchers.IO) { details(f) } }
            AlertDialog({ info = null }, { TextButton({ info = null }) { Text("Close") } },
                dismissButton = { TextButton({ togglePlaylist(c, f.path); list = playlist(c); info = null }) {
                    Text(if (f.path in list) "Remove from playlist" else "Add to playlist") } },
                title = { Text("Video info") }, text = { Text(text, Modifier.verticalScroll(rememberScrollState())) })
        }
        LazyVerticalGrid(if (grid) GridCells.Adaptive(160.dp) else GridCells.Fixed(1),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(shown, key = { it.path }) { f ->
                val meta by produceState<Meta?>(null, f) { value = gate.withPermit { withContext(Dispatchers.IO) { load(c, f) } } }
                Card(Modifier.combinedClickable(onLongClick = { info = f }) { open(Uri.fromFile(f), shown.map(Uri::fromFile)) }, shape = RoundedCornerShape(16.dp)) {
                    val thumb: @Composable (Modifier) -> Unit = { m ->
                        Box(m.aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                            val b = meta?.bmp
                            if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            if (meta == null) CircularProgressIndicator() else Text(if (b == null) "No preview" else "▶")
                        }
                    }
                    val text: @Composable (Modifier) -> Unit = { m ->
                        Row(m.padding(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${meta?.info ?: ""}\n%.1f MB · %s".format(f.length() / 1048576.0, f.extension.uppercase()),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Text(if (f.path in favs) "♥" else "♡", Modifier.clickable {
                                favs = if (f.path in favs) favs - f.path else favs + f.path
                                cfg.edit().putStringSet("favs", favs).apply()
                            }.padding(6.dp))
                        }
                    }
                    if (grid) { thumb(Modifier.fillMaxWidth()); text(Modifier) }
                    else Row { thumb(Modifier.width(140.dp)); text(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
fun VideoPlayer(start: Uri, list: List<Uri>, back: () -> Unit) {
    val c = LocalContext.current
    val cfg = remember { c.getSharedPreferences("cfg", 0) }
    val pos = remember { c.getSharedPreferences("resume", 0) }
    var error by remember { mutableStateOf("") }
    var mode by remember { mutableIntStateOf(cfg.getInt("aspect", 0)) }
    var locked by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    var view by remember { mutableStateOf<PlayerView?>(null) }
    var controls by remember { mutableStateOf(true) }
    val player = remember(start) {
        ExoPlayer.Builder(c).setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).build().apply {
            val queue = list.filter { !isDav(it) }.ifEmpty { listOf(start) }
            val at = queue.indexOf(start).coerceAtLeast(0)
            setMediaItems(queue.map { MediaItem.fromUri(it) }, at, if (cfg.getBoolean("resume", true)) pos.getLong(start.toString(), 0) else 0)
            pauseAtEndOfMediaItems = !cfg.getBoolean("next", true)
            setPlaybackSpeed(cfg.getFloat("speed", 1f)); volume = if (cfg.getBoolean("muted", false)) 0f else 1f
            addListener(object : Player_.Listener {
                override fun onPlayerError(e: PlaybackException) { error = "Cannot play this video: ${e.errorCodeName}" }
            })
            prepare(); play()
        }
    }
    DisposableEffect(player) {
        exo = player; addRecent(c, start)
        val win = (c as android.app.Activity).window
        onDispose {
            win.attributes = win.attributes.apply { screenBrightness = -1f }
            player.currentMediaItem?.localConfiguration?.uri?.let {
                pos.edit().putLong(it.toString(), if (player.playbackState == Player_.STATE_ENDED) 0 else player.currentPosition).apply()
            }
            player.release(); exo = null
        }
    }
    BackHandler(onBack = back)
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        val shape = if (mode < 3) Modifier.fillMaxSize() else Modifier.align(Alignment.Center).aspectRatio(if (mode == 3) 16f / 9f else 4f / 3f)
        AndroidView({ PlayerView(it).apply {
            this.player = player; keepScreenOn = true
            setShowSubtitleButton(true); setShowShuffleButton(true)
            setRepeatToggleModes(Player_.REPEAT_MODE_ONE or Player_.REPEAT_MODE_ALL)
            controllerShowTimeoutMs = 3000
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> controls = v == android.view.View.VISIBLE })
            if (cfg.getBoolean("gestures", true)) gestures(this) { h -> hint = h }
            view = this
        } }, shape, update = {
            it.resizeMode = when (mode) { 0 -> 0; 2 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; else -> AspectRatioFrameLayout.RESIZE_MODE_FILL }
        })
        if (locked) Box(Modifier.fillMaxSize().clickable { controls = !controls })
        if (controls) Row(Modifier.align(Alignment.TopEnd)) {
            if (!locked) {
                TextButton({ mode = (mode + 1) % 5; cfg.edit().putInt("aspect", mode).apply() }) { Text(listOf("Fit", "Stretch", "Crop", "16:9", "4:3")[mode]) }
                TextButton({ view?.let { capture(it) } }) { Text("Shot") }
            }
            TextButton({ locked = !locked; view?.useController = !locked; controls = true }) { Text(if (locked) "Unlock" else "Lock") }
        }
        if (hint.isNotEmpty()) Text(hint, Modifier.align(Alignment.Center), color = androidx.compose.ui.graphics.Color.White,
            style = MaterialTheme.typography.headlineSmall)
        if (error.isNotEmpty()) Text(error, Modifier.align(Alignment.Center), color = androidx.compose.ui.graphics.Color.White)
    }
}
