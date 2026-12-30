package com.aliveharsh.davplayer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

class Frame(val offset: Long, val size: Int, val key: Boolean, val ms: Long, val date: Int)
class DavInfo(val video: List<Frame>, val audio: List<Frame>, val hevc: Boolean, val width: Int, val height: Int,
              val fps: Int, val channel: Int, val audioCodec: Int, val rate: Int, val channels: Int, val damaged: Int)

fun davDate(d: Int) = "%04d-%02d-%02d %02d:%02d:%02d".format(((d ushr 26) and 63) + 2000, (d ushr 22) and 15,
    (d ushr 17) and 31, (d ushr 12) and 31, (d ushr 6) and 63, d and 63)

fun read(ch: FileChannel, pos: Long, n: Int): ByteBuffer {
    val b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    while (b.hasRemaining()) if (ch.read(b, pos + b.position()) < 0) break
    b.flip(); return b
}

private const val MAGIC = 0x56414844 // "DHAV"

private fun findMagic(ch: FileChannel, from: Long): Long {
    var p = from
    while (p < ch.size() - 4) {
        val b = read(ch, p, 65536)
        for (i in 0..b.limit() - 4) if (b.getInt(i) == MAGIC) return p + i
        p += 65533
    }
    return -1
}

/** Frame layout follows FFmpeg's dhav.c: 24-byte header, extension tags, payload, 8-byte tail. */
fun parseDav(ch: FileChannel): DavInfo {
    val video = ArrayList<Frame>(); val audio = ArrayList<Frame>()
    var w = 0; var h = 0; var fps = 0; var codec = 0; var chan = -1
    var aCodec = 0; var rate = 8000; var chans = 1; var damaged = 0
    var last = -1; var ms = 0L
    var pos = findMagic(ch, 0)
    require(pos >= 0) { "No DHAV frames found. This DAV variant is unsupported or encrypted." }
    while (pos >= 0 && pos + 24 <= ch.size()) {
        val b = read(ch, pos, 24 + 255)
        val len = if (b.limit() >= 24) b.getInt(12) else 0
        if (b.getInt(0) != MAGIC || len < 32 || pos + len > ch.size()) {
            damaged++; pos = findMagic(ch, pos + 4); continue
        }
        val type = b.get(4).toInt() and 255
        val c = b.get(6).toInt() and 255
        val date = b.getInt(16)
        val ts = b.getShort(20).toInt() and 65535
        val ext = b.get(22).toInt() and 255
        var i = 24
        val end = minOf(24 + ext, b.limit())
        fun u(o: Int) = if (o < b.limit()) b.get(o).toInt() and 255 else 0
        while (i < end) {
            val tag = u(i)
            i += when (tag) {
                0x80 -> { w = u(i + 2) * 8; h = u(i + 3) * 8; 4 }
                0x81 -> { codec = u(i + 2); fps = u(i + 3); 4 }
                0x82 -> { if (i + 8 <= b.limit()) { w = b.getShort(i + 4).toInt() and 65535; h = b.getShort(i + 6).toInt() and 65535 }; 8 }
                0x83 -> { chans = u(i + 1).coerceIn(1, 2); aCodec = u(i + 2); rate = rateOf(u(i + 3)); 4 }
                0x8c -> { chans = u(i + 2).coerceIn(1, 2); aCodec = u(i + 3); rate = rateOf(u(i + 4)); 8 }
                0x88, 0x91, 0x92, 0x93, 0x95, 0x9a, 0x9b, 0xb3 -> 8
                0x84, 0x85, 0x8b, 0x94, 0x96, 0xa0, 0xb2, 0xb4 -> 4
                else -> end
            }
        }
        val start = pos + 24 + ext
        val size = len - 32 - ext
        if (size > 0 && (type == 0xfd || type == 0xfc)) {
            if (chan < 0) chan = c
            if (c == chan) {
                if (last >= 0) {
                    val d = (ts - last) and 65535
                    ms += if (d in 1..5000) d else 1000 / (if (fps > 0) fps else 25)
                }
                last = ts
                video.add(Frame(start, size, type == 0xfd, ms, date))
            }
        } else if (size > 0 && type == 0xf0 && c == chan) audio.add(Frame(start, size, false, ms, date))
        pos += len
    }
    require(video.any { it.key }) { "No playable video keyframe found (corrupted or unsupported file)." }
    var hevc = codec == 0x0c
    if (codec == 0) {
        val k = video.first { it.key }
        val s = read(ch, k.offset, minOf(k.size, 8))
        hevc = s.limit() > 4 && ((s.get(4).toInt() shr 1) and 63) in 32..34
    } else require(codec in listOf(2, 4, 8, 12)) { "Unsupported video codec id $codec (only H.264/H.265)." }
    return DavInfo(video, audio, hevc, if (w > 0) w else 1920, if (h > 0) h else 1080, fps, chan, aCodec, rate, chans, damaged)
}

private fun rateOf(i: Int) = intArrayOf(8000,4000,8000,11025,16000,20000,22050,32000,44100,48000,96000,192000,64000).getOrElse(i) { 8000 }
