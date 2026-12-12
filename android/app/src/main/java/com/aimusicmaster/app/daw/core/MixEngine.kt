package com.aimusicmaster.app.daw.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The studio's mixer: for any timeline position it builds every track (clips with gain and fades), runs the track's
 * effect chain, aligns tracks whose effects add delay, applies volume / pan / mute / solo, sums, then runs the
 * master chain and master volume. The same code plays in real time and renders exports.
 *
 * [setProject] may be called from any thread; [render] is called by one thread at a time (audio or export).
 */
class MixEngine(private val sources: (String) -> AudioSource?) {
    companion object {
        const val MAX_BLOCK = 4096
        private const val MAX_PDC = 1 shl 14
    }

    @Volatile private var pending: DawProject? = null
    private var project: DawProject? = null
    @Volatile var metronome = false
    /** Only these tracks (null = all) and whether the master chain runs: used to merge tracks. */
    var onlyTracks: Set<String>? = null
    var applyMaster = true

    private class FxState(var slot: FxSlot, val proc: FxProcessor)
    private inner class TrackState {
        val fx = HashMap<String, FxState>()
        var chain: List<FxState> = emptyList()
        var latency = 0
        val dl = FloatArray(MAX_PDC); val dr = FloatArray(MAX_PDC); var dw = 0
        var peakL = 0f; var peakR = 0f
    }

    private val tracks = HashMap<String, TrackState>()
    private val master = TrackState()
    private var lastBpm = 0f

    /** Total delay added by effects (frames): exports skip it, the playhead display subtracts it. */
    @Volatile var latency = 0; private set

    // meters: peak since the screen last read them (0..1+), by track id; "master" for the master bus
    private val meterL = java.util.concurrent.ConcurrentHashMap<String, Float>(); private val meterR = java.util.concurrent.ConcurrentHashMap<String, Float>()
    @Volatile var meters: Map<String, Pair<Float, Float>> = emptyMap(); private set

    private val tl = FloatArray(MAX_BLOCK); private val tr = FloatArray(MAX_BLOCK)
    private val cl = FloatArray(MAX_BLOCK); private val cr = FloatArray(MAX_BLOCK)

    fun setProject(p: DawProject) { pending = p }

    private fun syncChain(st: TrackState, slots: List<FxSlot>, bpm: Float, bpmChanged: Boolean) {
        val keep = HashSet<String>()
        val chain = ArrayList<FxState>(slots.size)
        var lat = 0
        for (s in slots) {
            keep += s.id
            var fs = st.fx[s.id]
            if (fs == null || fs.slot.type != s.type) {
                fs = FxState(s, createFx(s.type)).also { it.proc.update(s, bpm) }
                st.fx[s.id] = fs
            } else if (fs.slot !== s || bpmChanged) {
                if (fs.slot.enabled != s.enabled) fs.proc.reset()
                fs.slot = s
                fs.proc.update(s, bpm)
            }
            if (s.enabled) { chain += fs; lat += fs.proc.latency }
        }
        st.fx.keys.retainAll(keep)
        st.chain = chain
        st.latency = lat
    }

    private fun sync() {
        val p = pending ?: return
        if (p === project) return
        val bpmChanged = p.bpm != lastBpm
        lastBpm = p.bpm
        val ids = HashSet<String>()
        for (t in p.tracks) {
            ids += t.id
            val st = tracks.getOrPut(t.id) { TrackState() }
            syncChain(st, t.fx, p.bpm, bpmChanged)
        }
        tracks.keys.retainAll(ids)
        syncChain(master, p.masterFx, p.bpm, bpmChanged)
        val maxTrack = p.tracks.maxOfOrNull { tracks[it.id]!!.latency } ?: 0
        latency = maxTrack.coerceAtMost(MAX_PDC - 1) + master.latency
        project = p
    }

    /** Clears effect tails and delays (after a jump of the playhead). */
    fun reset() {
        sync()
        for (st in tracks.values + master) {
            st.fx.values.forEach { it.proc.reset() }
            st.dl.fill(0f); st.dr.fill(0f)
        }
    }

    /** Renders [n] frames (≤ [MAX_BLOCK]) of the timeline from [pos] into [outL]/[outR]. */
    fun render(pos: Long, n: Int, outL: FloatArray, outR: FloatArray) {
        require(n <= MAX_BLOCK)
        sync()
        outL.fill(0f, 0, n); outR.fill(0f, 0, n)
        val p = project ?: return
        val only = onlyTracks
        val anySolo = p.tracks.any { it.solo && (only == null || it.id in only) }
        val maxLat = p.tracks.maxOfOrNull { tracks[it.id]?.latency ?: 0 }?.coerceAtMost(MAX_PDC - 1) ?: 0
        val end = pos + n
        for (t in p.tracks) {
            val st = tracks[t.id] ?: continue
            val audible = (only == null || t.id in only) && !t.mute && (!anySolo || t.solo)
            if (!audible) { meterL[t.id] = 0f; meterR[t.id] = 0f; continue }
            tl.fill(0f, 0, n); tr.fill(0f, 0, n)
            var any = false
            for (c in t.clips) {
                if (c.end <= pos || c.start >= end) continue
                val src = sources(c.sourceId) ?: continue
                val from = max(pos, c.start); val to = min(end, c.end)
                val k = (to - from).toInt()
                src.read(c.offset + (from - c.start), k, cl, cr)
                val g = db(c.gainDb)
                val o = (from - pos).toInt()
                for (i in 0 until k) {
                    val f = from + i - c.start
                    var e = g
                    if (c.fadeIn > 0 && f < c.fadeIn) e *= f.toFloat() / c.fadeIn
                    val left = c.length - f
                    if (c.fadeOut > 0 && left < c.fadeOut) e *= left.toFloat() / c.fadeOut
                    tl[o + i] += cl[i] * e; tr[o + i] += cr[i] * e
                }
                any = true
            }
            // effects run even on silence so reverb / delay tails continue after a clip ends
            if (any || st.chain.isNotEmpty()) for (fs in st.chain) fs.proc.process(tl, tr, n)
            // delay compensation: a track with less effect delay waits for the slowest one
            val d = maxLat - st.latency
            if (d > 0) {
                for (i in 0 until n) {
                    st.dl[st.dw] = tl[i]; st.dr[st.dw] = tr[i]
                    var rd = st.dw - d; if (rd < 0) rd += MAX_PDC
                    tl[i] = st.dl[rd]; tr[i] = st.dr[rd]
                    st.dw = (st.dw + 1) and (MAX_PDC - 1)
                }
            }
            val v = db(t.volumeDb)
            // balance law: centre = unity on both sides
            val gl = v * min(1f, 1f - t.pan); val gr = v * min(1f, 1f + t.pan)
            var pl = 0f; var pr = 0f
            for (i in 0 until n) {
                val a = tl[i] * gl; val b = tr[i] * gr
                outL[i] += a; outR[i] += b
                val aa = abs(a); val bb = abs(b)
                if (aa > pl) pl = aa; if (bb > pr) pr = bb
            }
            meterL[t.id] = max(meterL[t.id] ?: 0f, pl); meterR[t.id] = max(meterR[t.id] ?: 0f, pr)
        }
        if (applyMaster) for (fs in master.chain) fs.proc.process(outL, outR, n)
        val mv = if (applyMaster) db(p.masterDb) else 1f
        var ml = 0f; var mr = 0f
        for (i in 0 until n) {
            outL[i] *= mv; outR[i] *= mv
            if (abs(outL[i]) > ml) ml = abs(outL[i]); if (abs(outR[i]) > mr) mr = abs(outR[i])
        }
        meterL["master"] = max(meterL["master"] ?: 0f, ml); meterR["master"] = max(meterR["master"] ?: 0f, mr)
        if (metronome) click(p, pos - latency, n, outL, outR)
    }

    private fun click(p: DawProject, pos: Long, n: Int, outL: FloatArray, outR: FloatArray) {
        val fpb = p.framesPerBeat
        val len = (0.03 * p.sampleRate).toInt()
        var beat = kotlin.math.floor(pos / fpb).toLong()
        while (true) {
            val start = (beat * fpb).toLong()
            if (start >= pos + n) break
            val accent = Math.floorMod(beat, p.beatsPerBar.toLong()) == 0L
            val f = if (accent) 1760.0 else 1175.0
            for (k in 0 until len) {
                val i = start + k - pos
                if (i < 0 || i >= n) continue
                val s = (sin(2 * PI * f * k / p.sampleRate) * exp(-k / (len / 4.0)) * 0.5).toFloat()
                outL[i.toInt()] += s; outR[i.toInt()] += s
            }
            beat++
        }
    }

    /** Peaks since the last call (the screen calls this ~30 times a second), then restarts the measure. */
    fun takeMeters(): Map<String, Pair<Float, Float>> {
        val m = HashMap<String, Pair<Float, Float>>()
        for ((k, v) in meterL) { m[k] = v to (meterR[k] ?: 0f); meterL[k] = 0f; meterR[k] = 0f }
        meters = m
        return m
    }

    /** Gain reduction of a track's compressor, if it has one (for the effect panel). */
    fun processor(trackId: String?, slotId: String): FxProcessor? =
        (if (trackId == null) master else tracks[trackId])?.fx?.get(slotId)?.proc
}
