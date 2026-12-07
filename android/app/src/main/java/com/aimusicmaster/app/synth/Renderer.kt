package com.aimusicmaster.app.synth

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class RenderCancelled : Exception("cancelled")

/**
 * Renders a composition to 16-bit stereo PCM in small blocks (low memory: a 3-minute song never sits in RAM),
 * with per-instrument reverb send, a master limiter and fades. [sink] receives interleaved samples.
 */
/** [vocal]: optional mono voice track at [SR], same timeline as the music; the music is ducked under it. */
class Renderer(private val comp: Composition, private val vocal: FloatArray? = null) {
    private val block = 2048

    fun render(sink: (ShortArray, Int) -> Unit, progress: (Float) -> Unit = {}, isCancelled: () -> Boolean = { false }) {
        val events = comp.events
        val active = ArrayList<Pair<Voice, Int>>(64)     // voice, start sample
        val reverb = Reverb()
        val mixL = FloatArray(block); val mixR = FloatArray(block)
        val sendL = FloatArray(block); val sendR = FloatArray(block)
        val out = ShortArray(block * 2)
        val rv = FloatArray(2)
        var next = 0
        var env = 0f
        var duck = 0f
        val total = comp.totalSamples
        val fadeOut = (comp.fadeOutSec * SR).toInt()
        var seed = 1
        var blockStart = 0
        var lastReport = -1
        while (blockStart < total) {
            if (isCancelled()) throw RenderCancelled()
            val n = minOf(block, total - blockStart)
            val blockEnd = blockStart + n
            while (next < events.size && events[next].start < blockEnd) {
                val e = events[next++]
                active += makeVoice(e.inst, e.pitch, e.dur, e.vel, e.pan, seed++) to e.start
            }
            java.util.Arrays.fill(mixL, 0f); java.util.Arrays.fill(mixR, 0f)
            java.util.Arrays.fill(sendL, 0f); java.util.Arrays.fill(sendR, 0f)
            val it = active.iterator()
            while (it.hasNext()) {
                val (v, start) = it.next()
                val angle = (v.pan.coerceIn(-1f, 1f) + 1f) * (PI.toFloat() / 4f)
                val gl = cos(angle) * v.inst.gain * 1.41f
                val gr = sin(angle) * v.inst.gain * 1.41f
                val send = v.inst.reverb
                var i = maxOf(0, start - blockStart)
                while (i < n && !v.done) {
                    val s = v.next()
                    val l = s * gl; val r = s * gr
                    mixL[i] += l; mixR[i] += r
                    sendL[i] += l * send; sendR[i] += r * send
                    i++
                }
                if (v.done) it.remove()
            }
            for (i in 0 until n) {
                reverb.process(sendL[i], sendR[i], rv)
                var l = (mixL[i] + rv[0]) * 0.42f
                var r = (mixR[i] + rv[1]) * 0.42f
                if (vocal != null) {
                    val idx = blockStart + i
                    val v = if (idx < vocal.size) vocal[idx] else 0f
                    // envelope follower on the voice: music goes down ~45 % while words are heard
                    val a = abs(v)
                    duck = if (a > duck) duck + (a - duck) * 0.01f else duck * 0.99985f
                    val g = 1f - 0.45f * (duck * 6f).coerceAtMost(1f)
                    l = l * g + v * 0.62f
                    r = r * g + v * 0.62f
                }
                // limiter: fast attack, slow release
                val peak = maxOf(abs(l), abs(r))
                env = if (peak > env) peak else env * 0.99992f
                if (env > 0.85f) { val g = 0.85f / env; l *= g; r *= g }
                val abs = blockStart + i
                val fade = when {
                    abs < 220 -> abs / 220f
                    abs > total - fadeOut -> ((total - abs).toFloat() / fadeOut).coerceIn(0f, 1f)
                    else -> 1f
                }
                out[2 * i] = (softClip(l * fade) * 32000f).toInt().toShort()
                out[2 * i + 1] = (softClip(r * fade) * 32000f).toInt().toShort()
            }
            sink(out, n)
            blockStart = blockEnd
            val pct = (blockStart * 100L / total).toInt()
            if (pct != lastReport) { lastReport = pct; progress(pct / 100f) }
        }
    }
}
