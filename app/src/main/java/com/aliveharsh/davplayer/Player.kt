package com.aliveharsh.davplayer
import android.media.*
import android.view.Surface
import java.nio.channels.FileChannel
import kotlin.math.abs

class Player(private val ch: FileChannel, private val info: DavInfo, private val surface: Surface, start: Int,
             private val onFrame: (Int) -> Unit, private val onEnd: () -> Unit, private val onError: (String) -> Unit) : Thread() {
    @Volatile var playing = false
    @Volatile var speed = 1f
    @Volatile var muted = false
    @Volatile var seek = start
    @Volatile var step = 0
    @Volatile private var alive = true
    fun close() { alive = false; join(1000) }

    override fun run() {
        var codec: MediaCodec? = null
        var track: AudioTrack? = null
        var aac: MediaCodec? = null
        try {
            val mime = if (info.hevc) "video/hevc" else "video/avc"
            codec = MediaCodec.createDecoderByType(mime)
            val f = MediaFormat.createVideoFormat(mime, info.width, info.height)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, info.video.maxOf { it.size })
            codec.configure(f, surface, null, 0); codec.start()
            if (info.audioCodec in listOf(10, 12, 14, 16, 22) && info.audio.isNotEmpty()) {
                val mask = if (info.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
                track = AudioTrack.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(info.rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
                    .setBufferSizeInBytes(info.rate * info.channels).build().also { it.play() }
            }
            if (info.audioCodec == 0x1a && info.audio.isNotEmpty()) runCatching {
                val h = read(ch, info.audio[0].offset, 7).array()
                val profile = ((h[2].toInt() and 255) shr 6) + 1
                val freq = (h[2].toInt() shr 2) and 15
                val chans = ((h[2].toInt() and 1) shl 2) or ((h[3].toInt() and 255) shr 6)
                val rate = intArrayOf(96000,88200,64000,48000,44100,32000,24000,22050,16000,12000,11025,8000)[freq]
                val af = MediaFormat.createAudioFormat("audio/mp4a-latm", rate, chans)
                af.setInteger(MediaFormat.KEY_IS_ADTS, 1)
                af.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(byteArrayOf(((profile shl 3) or (freq shr 1)).toByte(), (((freq and 1) shl 7) or (chans shl 3)).toByte())))
                aac = MediaCodec.createDecoderByType("audio/mp4a-latm").apply { configure(af, null, null, 0); start() }
                val mask = if (chans == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
                track = AudioTrack.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
                    .setBufferSizeInBytes(rate * chans).build().also { it.play() }
            }
            val out = MediaCodec.BufferInfo()
            var next = 0; var audio = 0; var skip = 0L; var eos = false; var preview = false
            var base = -1L; var baseMs = 0L; var lastSpeed = speed
            while (alive) {
                val s = seek
                if (s >= 0) {
                    seek = -1
                    val t = s.coerceIn(0, info.video.lastIndex)
                    var k = t
                    while (k > 0 && !info.video[k].key) k--
                    codec.flush(); aac?.flush(); track?.pause(); track?.flush(); track?.play()
                    next = k; skip = info.video[t].ms; eos = false; base = -1; preview = true
                    audio = info.audio.indexOfFirst { it.ms >= skip }.let { if (it < 0) info.audio.size else it }
                }
                if (!playing && !preview && step == 0) { base = -1; sleep(10); continue }
                if (!eos) {
                    val i = codec.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        if (speed >= 8f && playing) while (next <= info.video.lastIndex && !info.video[next].key) next++
                        if (next > info.video.lastIndex) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eos = true
                        } else {
                            val v = info.video[next++]
                            val buf = codec.getInputBuffer(i)!!
                            buf.clear(); buf.put(read(ch, v.offset, v.size))
                            codec.queueInputBuffer(i, 0, v.size, v.ms * 1000, 0)
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(out, 5000)
                if (o < 0) continue
                val ms = out.presentationTimeUs / 1000
                val end = out.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (out.size == 0 || ms < skip) codec.releaseOutputBuffer(o, false)
                else {
                    if (playing) {
                        if (base < 0 || speed != lastSpeed) { base = System.nanoTime(); baseMs = ms; lastSpeed = speed }
                        var wait = ((ms - baseMs) / speed).toLong() - (System.nanoTime() - base) / 1_000_000
                        while (wait > 0 && alive && playing && seek < 0) { sleep(minOf(wait, 20)); wait -= 20 }
                    }
                    codec.releaseOutputBuffer(o, true)
                    onFrame(info.video.binarySearchBy(ms) { it.ms }.let { abs(if (it < 0) it + 1 else it) })
                    preview = false
                    if (step > 0) step--
                    while (audio < info.audio.size && info.audio[audio].ms <= ms) {
                        val a = info.audio[audio++]
                        if (playing && speed == 1f && !muted) track?.let {
                            val d = aac
                            if (d != null) playAac(d, it, a) else {
                                val pcm = decode(a); it.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
                            }
                        }
                    }
                }
                if (end) { playing = false; step = 0; preview = false; onEnd() }
            }
        } catch (e: Exception) {
            if (alive) onError("Decoder failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { codec?.release() }; runCatching { aac?.release() }; runCatching { track?.release() }
        }
    }

    private fun playAac(d: MediaCodec, t: AudioTrack, a: Frame) {
        val src = read(ch, a.offset, a.size).array()
        var p = 0
        val out = MediaCodec.BufferInfo()
        while (p + 7 <= src.size) {
            val len = ((src[p+3].toInt() and 3) shl 11) or ((src[p+4].toInt() and 255) shl 3) or ((src[p+5].toInt() and 255) shr 5)
            if (len < 7 || p + len > src.size) return
            val i = d.dequeueInputBuffer(2000)
            if (i >= 0) { d.getInputBuffer(i)!!.apply { clear(); put(src, p, len) }; d.queueInputBuffer(i, 0, len, a.ms * 1000, 0) }
            var o = d.dequeueOutputBuffer(out, 2000)
            while (o >= 0) {
                t.write(d.getOutputBuffer(o)!!, out.size, AudioTrack.WRITE_NON_BLOCKING)
                d.releaseOutputBuffer(o, false); o = d.dequeueOutputBuffer(out, 0)
            }
            p += len
        }
    }

    private fun decode(a: Frame): ByteArray {
        val src = read(ch, a.offset, a.size).array()
        if (info.audioCodec == 12 || info.audioCodec == 16) return src
        val alaw = info.audioCodec != 10
        val dst = ByteArray(src.size * 2)
        for (i in src.indices) {
            val x = src[i].toInt() and 255
            val v = if (alaw) {
                val y = x xor 0x55; val e = (y shr 4) and 7
                var m = ((y and 15) shl 4) + 8
                if (e > 0) m = (m + 256) shl (e - 1)
                if (y and 128 != 0) m else -m
            } else {
                val y = x.inv() and 255
                val m = ((((y and 15) shl 3) + 132) shl ((y shr 4) and 7)) - 132
                if (y and 128 != 0) -m else m
            }
            dst[i * 2] = v.toByte(); dst[i * 2 + 1] = (v shr 8).toByte()
        }
        return dst
    }
}
