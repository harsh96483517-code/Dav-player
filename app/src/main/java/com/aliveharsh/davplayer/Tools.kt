package com.aliveharsh.davplayer
import android.app.Activity
import android.content.*
import android.graphics.Bitmap
import android.media.*
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.media3.ui.PlayerView
import java.io.File
import kotlin.math.abs

var themeTick by mutableIntStateOf(0)
val ACCENTS = listOf(0xFF38E1C6, 0xFF5B8DEF, 0xFFFF6B6B, 0xFFFFB84D)

fun playlist(c: Context) = c.getSharedPreferences("cfg", 0).getString("playlist", "")!!.split("\n").filter { it.isNotEmpty() }
fun togglePlaylist(c: Context, path: String) {
    val l = playlist(c)
    c.getSharedPreferences("cfg", 0).edit().putString("playlist", (if (path in l) l - path else l + path).joinToString("\n")).apply()
}

fun durations(c: Context): Map<String, Long> {
    val m = HashMap<String, Long>()
    runCatching {
        c.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf("_data", "duration"), null, null, null)?.use {
            while (it.moveToNext()) m[it.getString(0)] = it.getLong(1)
        }
    }
    return m
}

fun details(f: File): String {
    val out = StringBuilder("${f.name}\nFormat: ${f.extension.uppercase()}\nSize: ${f.length() / 1048576} MB\nLocation: ${f.parent}")
    val x = MediaExtractor()
    runCatching {
        x.setDataSource(f.path)
        for (i in 0 until x.trackCount) {
            val t = x.getTrackFormat(i)
            out.append("\n\nTrack ${i + 1}: ${t.getString(MediaFormat.KEY_MIME)}")
            fun add(k: String, label: String) { if (t.containsKey(k)) out.append("\n$label: ${runCatching { t.getInteger(k).toString() }.getOrElse { t.getFloat(k).toString() }}") }
            add("width", "Width"); add("height", "Height"); add("frame-rate", "FPS"); add("bitrate", "Bitrate")
            add("sample-rate", "Sample rate"); add("channel-count", "Channels")
            if (t.containsKey("durationUs")) out.append("\nDuration: ${t.getLong("durationUs") / 1000000} s")
        }
    }
    x.release()
    return out.toString()
}

fun gestures(view: PlayerView, show: (String) -> Unit) {
    val a = view.context as Activity
    val audio = a.getSystemService(AudioManager::class.java)
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    var axis = 0; var startPos = 0L; var target = 0L; var startVol = 0; var startBright = .5f
    val d = GestureDetector(a, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            axis = 0
            startPos = view.player?.currentPosition ?: 0
            startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            startBright = a.window.attributes.screenBrightness.takeIf { it >= 0 } ?: .5f
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (view.isControllerFullyVisible) view.hideController() else view.showController()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val p = view.player ?: return true
            when {
                e.x < view.width / 3 -> { p.seekBack(); show("-10 s") }
                e.x > view.width * 2 / 3 -> { p.seekForward(); show("+10 s") }
                p.isPlaying -> p.pause()
                else -> p.play()
            }
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val s = e1 ?: return false
            val x = e2.x - s.x; val y = s.y - e2.y
            if (axis == 0) axis = if (abs(x) > abs(y)) 1 else if (s.x < view.width / 2) 2 else 3
            val frac = y / view.height
            when (axis) {
                1 -> {
                    val end = view.player?.duration?.coerceAtLeast(0) ?: 0
                    target = (startPos + (x / view.width * 90000).toLong()).coerceIn(0, end)
                    show("Seek ${target / 60000}:%02d".format(target / 1000 % 60))
                }
                2 -> {
                    val b = (startBright + frac).coerceIn(.02f, 1f)
                    a.window.attributes = a.window.attributes.apply { screenBrightness = b }
                    show("Brightness ${(b * 100).toInt()}%")
                }
                else -> {
                    val v = (startVol + frac * max).toInt().coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                    show("Volume ${v * 100 / max}%")
                }
            }
            return true
        }
    })
    view.setOnTouchListener { _, e ->
        d.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (axis == 1 && e.actionMasked == MotionEvent.ACTION_UP) view.player?.seekTo(target)
            show("")
        }
        true
    }
}

fun capture(view: PlayerView) {
    val c = view.context
    fun toast(s: String) = Toast.makeText(c, s, Toast.LENGTH_SHORT).show()
    val s = view.videoSurfaceView as? SurfaceView
    val size = view.player?.videoSize
    if (s == null || size == null || size.width == 0) { toast("Screenshot failed"); return }
    val bmp = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    PixelCopy.request(s, bmp, { r ->
        val ok = r == PixelCopy.SUCCESS && runCatching {
            val v = ContentValues().apply { put("_display_name", "video_${System.currentTimeMillis()}.png"); put("mime_type", "image/png") }
            val u = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
            c.contentResolver.openOutputStream(u)!!.use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }.isSuccess
        toast(if (ok) "Screenshot saved" else "Screenshot failed")
    }, Handler(Looper.getMainLooper()))
}
