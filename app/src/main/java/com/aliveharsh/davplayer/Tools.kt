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
    val base = "${f.name}\nSize: ${f.length() / 1048576} MB\nLocation: ${f.parent}"
    return runCatching {
        java.io.FileInputStream(f).use {
            val i = parseDav(it.channel)
            "$base\nDuration: ${i.video.last().ms / 1000} s\nResolution: ${i.width}×${i.height}\nCodec: ${if (i.hevc) "H.265" else "H.264"}\nStart: ${davDate(i.video.first().date)}"
        }
    }.getOrDefault("$base\nDetails could not be read")
}
