package com.aimusicmaster.app.singer

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.remix.core.Fft
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.singer.core.TimedLine
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lyric video (MP4, H.264 720x1280 portrait + AAC): animated background that breathes with the music, an audio
 * visualizer from the song's own spectrum, and karaoke lyrics (the line being sung fills in gold). Everything is
 * drawn and encoded on the phone (Android's video encoder), from the exact audio that is exported.
 */
object LyricVideo {
    private const val W = 720
    private const val H = 1280
    private const val FPS = 24
    private const val BARS = 40

    fun render(audioWav: File, lines: List<TimedLine>, title: String, out: File, work: File,
               progress: (Float) -> Unit, cancelled: () -> Boolean) {
        work.mkdirs()
        // 1) audio track (AAC) and the per-frame spectrum for the visualizer
        val m4a = File(work, "audio.m4a")
        val (bands, level, durationSec) = analyse(audioWav, m4a)
        progress(0.15f)
        val frames = (durationSec * FPS).toInt().coerceAtLeast(1)

        // 2) video encoder fed through a Surface we draw on
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 3_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = enc.createInputSurface()
        enc.start()
        val tmp = File(out.path + ".tmp")
        val muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val ex = MediaExtractor().apply { setDataSource(m4a.absolutePath) }
        val audioIndex = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(audioIndex)
        val audioTrack = muxer.addTrack(ex.getTrackFormat(audioIndex))
        var videoTrack = -1
        var started = false
        val info = MediaCodec.BufferInfo()
        val painter = Painter(title, lines)
        // frames drawn through a Canvas carry wall-clock times: the video clock is rebuilt from the frame count
        var outFrames = 0L

        fun drain(eos: Boolean) {
            while (true) {
                val idx = enc.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!eos) return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        videoTrack = muxer.addTrack(enc.outputFormat); muxer.start(); started = true
                    }
                    idx >= 0 -> {
                        val buf = enc.getOutputBuffer(idx)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && started) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            info.presentationTimeUs = outFrames * 1_000_000L / FPS
                            outFrames++
                            muxer.writeSampleData(videoTrack, buf, info)
                        }
                        enc.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        try {
            for (f in 0 until frames) {
                if (cancelled()) throw InterruptedException()
                val t = f.toDouble() / FPS
                val c = surface.lockHardwareCanvas()
                try {
                    painter.draw(c, t, durationSec, bands.getOrNull(f) ?: FloatArray(BARS), level.getOrElse(f) { 0f })
                } finally {
                    surface.unlockCanvasAndPost(c)
                }
                drain(false)
                if (f % 24 == 0) progress(0.15f + 0.8f * f / frames)
            }
            enc.signalEndOfInputStream()
            drain(true)
            // 3) the audio samples, copied as they are
            val buf = ByteBuffer.allocate(1 shl 18)
            val ai = MediaCodec.BufferInfo()
            while (true) {
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                ai.set(0, n, ex.sampleTime, ex.sampleFlags)
                if (started) muxer.writeSampleData(audioTrack, buf, ai)
                ex.advance()
            }
        } finally {
            try { enc.stop() } catch (_: Exception) {}
            enc.release(); surface.release(); ex.release()
            try { if (started) muxer.stop() } catch (_: Exception) {}
            muxer.release()
        }
        if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
        m4a.delete()
        progress(1f)
    }

    /** AAC file + for each video frame: BARS log-spaced band levels (0..1) and the overall level (0..1). */
    private fun analyse(wav: File, m4a: File): Triple<List<FloatArray>, FloatArray, Double> {
        val n = 2048
        val fft = Fft(n)
        val win = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
        val bands = ArrayList<FloatArray>()
        val levels = ArrayList<Float>()
        var dur: Double
        WavReader(wav).use { r ->
            dur = r.durationSec
            val sr = r.sampleRate
            val ch = r.channels
            val hop = sr / FPS
            // log-spaced band edges 60 Hz .. 12 kHz
            val edges = IntArray(BARS + 1) { i -> (60.0 * Math.pow(200.0, i / BARS.toDouble()) * n / sr).toInt().coerceIn(1, n / 2) }
            AudioTools.AacWriter(m4a, sr, min(2, ch), 192_000).use { aac ->
                val block = FloatArray(hop * ch)
                val ring = FloatArray(n)
                val re = FloatArray(n); val im = FloatArray(n)
                var pos = 0L
                val smooth = FloatArray(BARS)
                while (pos < r.frames) {
                    val k = min(hop.toLong(), r.frames - pos).toInt()
                    r.read(pos, k, block)
                    var s2 = 0.0
                    System.arraycopy(ring, k, ring, 0, n - k)
                    for (i in 0 until k) {
                        val l = block[i * ch]; val rr = if (ch > 1) block[i * ch + 1] else l
                        aac.write(if (ch > 1) floatArrayOf(l * 32767f, rr * 32767f) else floatArrayOf(l * 32767f))
                        val m = (l + rr) * 0.5f
                        ring[n - k + i] = m
                        s2 += m * m
                    }
                    for (i in 0 until n) { re[i] = ring[i] * win[i]; im[i] = 0f }
                    fft.transform(re, im)
                    val b = FloatArray(BARS)
                    for (j in 0 until BARS) {
                        var e = 0.0
                        for (q in edges[j] until max(edges[j] + 1, edges[j + 1])) e += re[q] * re[q] + im[q] * im[q]
                        val db = 10 * ln(e + 1e-9) / ln(10.0)
                        val v = ((db + 10) / 60).toFloat().coerceIn(0f, 1f)
                        smooth[j] = max(v, smooth[j] * 0.82f)
                        b[j] = smooth[j]
                    }
                    bands += b
                    levels += sqrt(s2 / k).toFloat().coerceIn(0f, 1f)
                    pos += k
                }
            }
        }
        val peak = levels.maxOrNull()?.takeIf { it > 0 } ?: 1f
        return Triple(bands, FloatArray(levels.size) { levels[it] / peak }, dur)
    }

    private class Painter(val title: String, val lines: List<TimedLine>) {
        val bg = Paint().apply { shader = LinearGradient(0f, 0f, 0f, H.toFloat(), Color.rgb(27, 16, 51), Color.BLACK, Shader.TileMode.CLAMP) }
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        val gold = Color.rgb(212, 175, 55)
        val titleP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = gold; textSize = 40f; typeface = Typeface.DEFAULT_BOLD }
        val now = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 58f; typeface = Typeface.DEFAULT_BOLD }
        val nowGold = TextPaint(now).apply { color = gold }
        val dim = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 200, 200, 215); textSize = 40f }
        val cache = HashMap<String, StaticLayout>()

        fun layout(text: String, p: TextPaint, key: String): StaticLayout = cache.getOrPut(key + text) {
            StaticLayout.Builder.obtain(text, 0, text.length, p, W - 100).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        }

        fun draw(c: Canvas, t: Double, dur: Double, bands: FloatArray, level: Float) {
            c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), bg)
            // breathing glow, slowly orbiting
            val gx = W / 2f + 180f * sin(t * 0.35).toFloat(); val gy = H * 0.42f + 120f * cos(t * 0.27).toFloat()
            val rad = 380f + 260f * level
            glow.shader = RadialGradient(gx, gy, rad, Color.argb((70 + 120 * level).toInt().coerceAtMost(255), 124, 58, 237), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(gx, gy, rad, glow)
            glow.shader = RadialGradient(W - gx, H - gy, rad * 0.7f, Color.argb((50 + 90 * level).toInt().coerceAtMost(255), 212, 175, 55), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(W - gx, H - gy, rad * 0.7f, glow)
            // title
            val tl = layout(title, titleP, "t")
            c.save(); c.translate(50f, 90f); tl.draw(c); c.restore()
            // visualizer (mirrored bars at the bottom)
            val bw = (W - 80f) / BARS
            for (i in 0 until BARS) {
                val h = 18f + 260f * bands[i]
                bar.color = blend(Color.rgb(124, 58, 237), gold, i / BARS.toFloat())
                val x = 40f + i * bw
                c.drawRoundRect(x + 2, H - 120f - h, x + bw - 2, H - 120f, 6f, 6f, bar)
            }
            // progress line
            bar.color = gold
            c.drawRect(40f, H - 80f, 40f + (W - 80f) * (t / dur).toFloat().coerceIn(0f, 1f), H - 74f, bar)
            // karaoke
            if (lines.isEmpty()) return
            var cur = lines.indexOfLast { it.start <= t }
            if (cur < 0) cur = -1
            val cy = H * 0.45f
            if (cur >= 1) drawCentered(c, layout(lines[cur - 1].text, dim, "d"), cy - 150f)
            if (cur >= 0) {
                val l = lines[cur]
                val lay = layout(l.text, now, "n")
                val top = cy - lay.height / 2f
                drawCentered(c, lay, top)
                // gold fill follows the singing (right-to-left for Arabic)
                val frac = ((t - l.start) / max(0.3, l.end - l.start)).toFloat().coerceIn(0f, 1f)
                val gl = layout(l.text, nowGold, "g")
                val rtl = l.text.any { it in '؀'..'ۿ' }
                c.save()
                if (rtl) c.clipRect(W * (1 - frac), 0f, W.toFloat(), H.toFloat()) else c.clipRect(0f, 0f, W * frac, H.toFloat())
                drawCentered(c, gl, top)
                c.restore()
            }
            var y = cy + 120f
            for (k in 1..2) {
                val nx = lines.getOrNull(cur + k) ?: break
                val lay = layout(nx.text, dim, "d")
                drawCentered(c, lay, y); y += lay.height + 24f
            }
        }

        fun drawCentered(c: Canvas, l: StaticLayout, top: Float) { c.save(); c.translate(50f, top); l.draw(c); c.restore() }

        fun blend(a: Int, b: Int, f: Float) = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())
    }
}
