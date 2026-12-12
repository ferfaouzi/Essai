package com.aimusicmaster.app.daw

import android.content.Context
import android.net.Uri
import android.util.Log
import com.aimusicmaster.app.daw.core.Clip
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.daw.core.Edit
import com.aimusicmaster.app.daw.core.FxType
import com.aimusicmaster.app.daw.core.History
import com.aimusicmaster.app.daw.core.MixEngine
import com.aimusicmaster.app.daw.core.Peaks
import com.aimusicmaster.app.daw.core.Render
import com.aimusicmaster.app.daw.core.RenderCancelled
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.daw.core.SourceInfo
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.remix.core.DemucsSeparator
import com.aimusicmaster.app.remix.core.OrtDemucs
import com.aimusicmaster.app.remix.core.SeparationCancelled
import com.aimusicmaster.app.remix.core.WavWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job as CJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/**
 * The open multitrack project and everything around it: undo history, selection, clipboard, player, recorder and
 * long jobs (import, export, separation, tempo / key changes). Lives as long as the app, so a job keeps running
 * when the screen changes. Every edit is saved automatically.
 */
object DawSession {
    private const val TAG = "DawSession"

    data class Job(val label: String, val progress: Float = 0f, val detail: String = "")

    data class Ui(
        val project: DawProject? = null,
        val canUndo: Boolean = false,
        val canRedo: Boolean = false,
        val selectedClip: String? = null,
        val selectedTrack: String? = null,
        val clipboard: Clip? = null,
        val playing: Boolean = false,
        val recording: Boolean = false,
        val metronome: Boolean = false,
        val snap: Boolean = true,
        val job: Job? = null,
        /** Text key of an error to show once. */
        val error: String? = null,
        /** Text key of an info message to show once. */
        val info: String? = null,
        val lastExport: ExportResult? = null,
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui
    /** Playhead (timeline frame), updated ~30 times a second while playing. */
    private val _pos = MutableStateFlow(0L)
    val position: StateFlow<Long> = _pos
    private val _meters = MutableStateFlow<Map<String, Pair<Float, Float>>>(emptyMap())
    val meters: StateFlow<Map<String, Pair<Float, Float>>> = _meters
    private val _recLevel = MutableStateFlow(0f)
    val recordLevel: StateFlow<Float> = _recLevel

    private lateinit var ctx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var cache: SourceCache; private set
    private lateinit var engine: MixEngine
    private lateinit var player: DawPlayer
    private val recorder = DawRecorder()
    private val history = History()
    private var saveJob: CJob? = null
    private var ticker: CJob? = null
    private var jobRun: CJob? = null
    private var mergeKey: String? = null
    private var mergeAt = 0L
    private var recordStart = 0L
    /** Timeline frame where the current take started (for drawing it). */
    val recordingStart: Long get() = recordStart
    private var recordTrack: String? = null

    fun init(c: Context) {
        if (::ctx.isInitialized) return
        ctx = c.applicationContext
        cache = SourceCache(ctx)
        engine = MixEngine { cache.get(it) }
        player = DawPlayer(engine)
        player.onEnd = { scope.launch { stop() } }
    }

    val project: DawProject? get() = _ui.value.project

    // ------------------------------------------------------------ projects

    fun open(id: String) {
        if (project?.id == id) return
        close()
        val p = DawStore.load(ctx, id)
        cache.use(p)
        engine.setProject(p)
        history.clear()
        _pos.value = 0
        _ui.value = Ui(project = p, metronome = _ui.value.metronome, snap = _ui.value.snap)
    }

    fun close() {
        stopTransport()
        val p = project ?: return
        saveJob?.cancel()
        try { DawStore.save(ctx, p); DawStore.cleanUnused(ctx, p) } catch (e: Exception) { Log.w(TAG, "save on close", e) }
        cache.closeAll()
        history.clear()
        _ui.value = Ui(metronome = _ui.value.metronome, snap = _ui.value.snap)
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(500)
            project?.let { p -> try { DawStore.save(ctx, p) } catch (e: Exception) { Log.w(TAG, "autosave", e) } }
        }
    }

    /**
     * Applies an edit. [merge]: repeated edits with the same key within 1.5 s (a slider being dragged) make one undo step.
     */
    @Synchronized
    fun edit(merge: String? = null, f: (DawProject) -> DawProject) {
        val p = project ?: return
        val n = f(p)
        if (n === p || n == p) return
        val now = System.currentTimeMillis()
        if (merge == null || merge != mergeKey || now - mergeAt > 1500) history.push(p)
        mergeKey = merge; mergeAt = now
        apply(n)
    }

    private fun apply(n: DawProject) {
        cache.use(n)
        engine.setProject(n)
        _ui.update { u ->
            u.copy(project = n, canUndo = history.canUndo, canRedo = history.canRedo,
                selectedClip = u.selectedClip?.takeIf { n.clip(it) != null },
                selectedTrack = u.selectedTrack?.takeIf { n.track(it) != null })
        }
        scheduleSave()
    }

    @Synchronized
    fun undo() { val p = project ?: return; history.undo(p)?.let { mergeKey = null; apply(it) } }
    @Synchronized
    fun redo() { val p = project ?: return; history.redo(p)?.let { mergeKey = null; apply(it) } }

    fun rename(name: String) = edit { it.copy(name = name.trim().ifEmpty { it.name }.take(80)) }
    fun setBpm(bpm: Float) = edit("bpm") { it.copy(bpm = bpm.coerceIn(30f, 300f)) }

    fun select(clipId: String?, trackId: String? = null) = _ui.update {
        it.copy(selectedClip = clipId, selectedTrack = trackId ?: clipId?.let { c -> it.project?.clip(c)?.first?.id } ?: it.selectedTrack)
    }

    fun toggleSnap() = _ui.update { it.copy(snap = !it.snap) }
    fun toggleMetronome() {
        _ui.update { it.copy(metronome = !it.metronome) }
        engine.metronome = _ui.value.metronome
    }
    fun consumeMessages() = _ui.update { it.copy(error = null, info = null) }
    private fun error(key: String) = _ui.update { it.copy(error = key) }
    private fun info(key: String) = _ui.update { it.copy(info = key) }

    // ------------------------------------------------------------ clip editing

    fun snapFrame(f: Long): Long { val p = project ?: return f; return if (_ui.value.snap) Edit.snap(p, f, 4) else f.coerceAtLeast(0) }

    /** Split the selected clip (or every clip under the playhead on the selected track) at the playhead. */
    fun splitAtPlayhead() {
        val p = project ?: return
        val at = _pos.value
        val id = _ui.value.selectedClip?.takeIf { c -> p.clip(c)?.second?.let { at > it.start && at < it.end } == true }
            ?: p.tracks.firstOrNull { it.id == _ui.value.selectedTrack }?.clips?.firstOrNull { at > it.start && at < it.end }?.id
            ?: p.tracks.flatMap { it.clips }.firstOrNull { at > it.start && at < it.end }?.id
        if (id == null) { info("msg_nothing_under_playhead"); return }
        var right: String? = null
        edit { val (n, r) = Edit.split(it, id, at); right = r; n }
        if (right != null) select(right)
    }

    fun copy() {
        val p = project ?: return
        val c = _ui.value.selectedClip?.let { p.clip(it)?.second } ?: run { info("msg_select_clip"); return }
        _ui.update { it.copy(clipboard = c) }
        info("msg_copied")
    }

    fun cut() {
        val p = project ?: return
        val c = _ui.value.selectedClip?.let { p.clip(it)?.second } ?: run { info("msg_select_clip"); return }
        _ui.update { it.copy(clipboard = c) }
        edit { Edit.deleteClip(it, c.id) }
        select(null)
    }

    fun paste() {
        val p = project ?: return
        val c = _ui.value.clipboard ?: run { info("msg_clipboard_empty"); return }
        val track = _ui.value.selectedTrack?.takeIf { p.track(it) != null } ?: p.tracks.firstOrNull()?.id ?: return
        var id: String? = null
        edit { val (n, i) = Edit.paste(it, c, track, _pos.value); id = i; n }
        id?.let { select(it) }
    }

    fun deleteSelected() {
        val id = _ui.value.selectedClip ?: run { info("msg_select_clip"); return }
        edit { Edit.deleteClip(it, id) }
        select(null)
    }

    fun duplicateSelected() {
        val id = _ui.value.selectedClip ?: run { info("msg_select_clip"); return }
        var n: String? = null
        edit { val (p, i) = Edit.duplicateClip(it, id); n = i; p }
        n?.let { select(it) }
    }

    fun moveClip(id: String, start: Long, track: String?) = edit("move:$id") { Edit.moveClip(it, id, start, track) }
    fun trimStart(id: String, at: Long) = edit("trims:$id") { Edit.trimStart(it, id, at) }
    fun trimEnd(id: String, at: Long) = edit("trime:$id") { Edit.trimEnd(it, id, at) }
    fun setClip(id: String, key: String, f: (Clip) -> Clip) = edit("clip:$key:$id") { Edit.updateClip(it, id, f) }

    // ------------------------------------------------------------ tracks / fx

    fun addEmptyTrack(name: String): String {
        var id = ""
        edit { val (p, t) = Edit.addTrack(it, name); id = t.id; p }
        _ui.update { it.copy(selectedTrack = id) }
        return id
    }

    fun setTrack(id: String, key: String? = null, f: (com.aimusicmaster.app.daw.core.Track) -> com.aimusicmaster.app.daw.core.Track) =
        edit(key?.let { "$it:$id" }) { Edit.updateTrack(it, id, f) }

    fun arm(id: String) = edit { Edit.arm(it, id) }
    fun removeTrack(id: String) = edit { Edit.removeTrack(it, id) }
    fun duplicateTrack(id: String, suffix: String) = edit { Edit.duplicateTrack(it, id, suffix) }
    fun moveTrack(id: String, d: Int) = edit { Edit.moveTrack(it, id, d) }
    fun setMaster(db: Float) = edit("master") { it.copy(masterDb = db) }

    fun addFx(track: String?, type: FxType): String { var id = ""; edit { val (p, s) = Edit.addFx(it, track, type); id = s.id; p }; return id }
    fun removeFx(track: String?, slot: String) = edit { Edit.removeFx(it, track, slot) }
    fun moveFx(track: String?, slot: String, d: Int) = edit { Edit.moveFx(it, track, slot, d) }
    fun toggleFx(track: String?, slot: String) = edit { Edit.setFx(it, track, slot) { s -> s.copy(enabled = !s.enabled) } }
    fun setParam(track: String?, slot: String, key: String, v: Float) = edit("fx:$slot:$key") { Edit.setParam(it, track, slot, key, v) }
    fun resetFx(track: String?, slot: String) = edit { Edit.setFx(it, track, slot) { s -> s.copy(params = emptyMap()) } }

    fun processor(track: String?, slot: String) = engine.processor(track, slot)

    // ------------------------------------------------------------ transport

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                _pos.value = player.heardPosition
                _meters.value = engine.takeMeters()
                _recLevel.value = recorder.level
                delay(33)
            }
        }
    }

    fun play() {
        val p = project ?: return
        if (_ui.value.playing) return
        if (_pos.value >= p.length && p.length > 0 && !_ui.value.recording) _pos.value = 0
        player.stopAt = if (_ui.value.recording) Long.MAX_VALUE else p.length + SR
        player.play(_pos.value)
        _ui.update { it.copy(playing = true) }
        startTicker()
    }

    fun pause() = stopTransport()

    /** Stop button: stops; a second press goes back to the start. */
    fun stop() {
        if (_ui.value.playing || _ui.value.recording) stopTransport() else seek(0)
    }

    fun togglePlay() = if (_ui.value.playing) pause() else play()

    private fun stopTransport() {
        if (::player.isInitialized && player.playing) {
            val heard = player.heardPosition
            player.stop()
            _pos.value = heard
        }
        ticker?.cancel(); ticker = null
        _meters.value = emptyMap()
        if (_ui.value.recording) finishRecording()
        _ui.update { it.copy(playing = false, recording = false) }
    }

    fun seek(frame: Long) {
        val wasPlaying = _ui.value.playing && !_ui.value.recording
        if (wasPlaying) { player.stop(); ticker?.cancel() }
        _pos.value = frame.coerceAtLeast(0)
        if (wasPlaying) { _ui.update { it.copy(playing = false) }; play() }
    }

    fun nudge(seconds: Double) = seek(_pos.value + (seconds * SR).toLong())

    // ------------------------------------------------------------ recording

    /** Starts recording on the armed track (a new "Voice" track if none is armed). Needs RECORD_AUDIO. */
    fun record(newTrackName: String) {
        val p = project ?: return
        if (_ui.value.recording) { stopTransport(); return }
        if (_ui.value.playing) stopTransport()
        val armed = p.tracks.firstOrNull { it.armed }?.id ?: run {
            val id = addEmptyTrack(newTrackName)
            edit { Edit.arm(it, id) }
            id
        }
        recordTrack = armed
        val file = File(DawStore.dir(ctx, p.id), "take-${System.currentTimeMillis()}.wav")
        recordStart = _pos.value
        if (!recorder.start(file)) { error("err_mic"); return }
        _ui.update { it.copy(recording = true) }
        play()
    }

    private fun finishRecording() {
        val wav = recorder.stop()
        val p = project ?: return
        val trackId = recordTrack ?: return
        if (wav == null) { info("msg_take_too_short"); return }
        val start = (recordStart - recorder.inputLatency).coerceAtLeast(0)
        runJob("job_record") { progress, _ ->
            val src = DawStore.addWav(ctx, p, wav, "Prise ${p.sources.values.count { it.kind == SourceInfo.KIND_RECORD } + 1}",
                SourceInfo.KIND_RECORD) { progress(it) }
            wav.delete()
            edit { cur ->
                val withSrc = Edit.addSource(cur, src)
                val tid = if (withSrc.track(trackId) != null) trackId else withSrc.tracks.firstOrNull()?.id ?: return@edit withSrc
                Edit.addClip(withSrc, tid, Clip(sourceId = src.id, start = start, length = src.frames, name = src.name))
            }
        }
    }

    // ------------------------------------------------------------ jobs

    fun cancelJob() { jobRun?.cancel() }

    private fun runJob(label: String, work: suspend (progress: (Float) -> Unit, cancelled: () -> Boolean) -> Unit) {
        if (_ui.value.job != null) { info("msg_busy"); return }
        _ui.update { it.copy(job = Job(label)) }
        jobRun = scope.launch {
            val me = coroutineContext[CJob]
            try {
                work({ f -> _ui.update { u -> u.copy(job = u.job?.copy(progress = f.coerceIn(0f, 1f))) } }, { me?.isActive != true })
            } catch (e: InterruptedException) {
            } catch (e: RenderCancelled) {
            } catch (e: SeparationCancelled) {
            } catch (e: kotlinx.coroutines.CancellationException) {
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, label, e); error("err_memory")
            } catch (e: Exception) {
                Log.e(TAG, label, e)
                error(when (e.message) {
                    "too_long" -> "err_too_long"; "not_audio" -> "err_not_audio"; "no_audio_in_video" -> "err_no_audio_video"
                    "empty" -> "err_empty"; "no_video" -> "err_no_video"; else -> "err_generic"
                })
            } finally {
                _ui.update { it.copy(job = null) }
            }
        }
    }

    /** Imports a file as a new track at the playhead (at 0 for the first track). */
    fun import(uri: Uri, title: String? = null) {
        val p = project ?: return
        runJob("job_import") { progress, cancelled ->
            val im = DawStore.import(ctx, p, uri, progress, cancelled, title)
            edit { cur ->
                val at = if (cur.tracks.all { it.clips.isEmpty() }) 0L else _pos.value
                var n = Edit.addSourceTrack(cur, im.source, im.source.name, at).first
                if (im.video != null) n = n.copy(videoFile = im.video.absolutePath, videoName = im.name)
                n
            }
            if (im.video != null) info("msg_video_imported")
        }
    }

    fun export(format: ExportFormat, kbps: Int, toLibrary: Boolean) {
        val p = project ?: return
        if (p.length <= 0) { error("err_empty"); return }
        stopTransport()
        runJob("job_export") { progress, cancelled ->
            val r = DawExport.export(ctx, p, { cache.get(it) }, format, kbps, toLibrary, progress, cancelled)
            _ui.update { it.copy(lastExport = r) }
        }
    }

    /** Tempo (×[tempo]) and/or key ([semitones]) of the selected clip, or of every clip when [all]. */
    fun process(all: Boolean, tempo: Double, semitones: Double) {
        val p = project ?: return
        val clips = if (all) p.tracks.flatMap { it.clips } else listOfNotNull(_ui.value.selectedClip?.let { p.clip(it)?.second })
        if (clips.isEmpty()) { info("msg_select_clip"); return }
        stopTransport()
        runJob(if (semitones != 0.0 && tempo == 1.0) "job_key" else "job_tempo") { progress, cancelled ->
            val made = ArrayList<Triple<String, SourceInfo, Long>>()
            for ((i, c) in clips.withIndex()) {
                if (cancelled()) throw InterruptedException()
                val src = cache.get(c.sourceId) ?: continue
                val tmp = File(ctx.cacheDir, "daw-process.wav")
                Render.processClip(src, c, tempo, semitones, tmp) { f -> progress((i + f) / clips.size) }
                val info = DawStore.addWav(ctx, p, tmp, c.name.ifBlank { p.sources[c.sourceId]?.name ?: "clip" }, SourceInfo.KIND_PROCESSED, c.sourceId)
                tmp.delete()
                made += Triple(c.id, info, info.frames)
            }
            edit { cur ->
                var n = cur
                for ((cid, s, len) in made) {
                    n = Edit.replaceSource(n, cid, s, 0, len)
                    // tempo of the whole song: clip positions follow the new tempo
                    if (all && tempo != 1.0) n = Edit.updateClip(n, cid) { it.copy(start = (it.start / tempo).toLong()) }
                }
                if (all && tempo != 1.0) n = n.copy(bpm = (n.bpm * tempo).toFloat().coerceIn(30f, 300f))
                n
            }
        }
    }

    /** True when the APK carries the voice / instrument separator. */
    fun canSeparate() = RemixStudio.demucsModel(ctx).exists()

    /** Splits the selected clip into vocals, drums, bass, guitar, piano and others: one new track each. */
    fun separate(names: Map<String, String>) {
        val p = project ?: return
        val (track, clip) = _ui.value.selectedClip?.let { p.clip(it) } ?: run { info("msg_select_clip"); return }
        if (!canSeparate()) { error("err_no_separator"); return }
        stopTransport()
        runJob("job_separate") { progress, cancelled ->
            val src = cache.get(clip.sourceId) ?: throw IOException("missing source")
            val work = File(ctx.cacheDir, "daw-separate").apply { deleteRecursively(); mkdirs() }
            try {
                val mix = File(work, "mix.wav")
                WavWriter(mix, SR, 2).use { w ->
                    val block = 8192; val l = FloatArray(block); val r = FloatArray(block); val inter = FloatArray(block * 2)
                    var pos = 0L
                    while (pos < clip.length) {
                        val n = minOf(block.toLong(), clip.length - pos).toInt()
                        src.read(clip.offset + pos, n, l, r)
                        for (i in 0 until n) { inter[2 * i] = l[i]; inter[2 * i + 1] = r[i] }
                        w.write(inter, n); pos += n
                    }
                }
                progress(0.03f)
                val stems = OrtDemucs(RemixStudio.demucsModel(ctx), RemixStudio.threads()).use { net ->
                    com.aimusicmaster.app.remix.core.WavReader(mix).use { r ->
                        DemucsSeparator(net).separate(r, File(work, "stems"), { progress(0.03f + it * 0.87f) }, cancelled)
                    }
                }
                val order = listOf("vocals", "drums", "bass", "guitar", "piano", "other")
                val made = ArrayList<SourceInfo>()
                for ((i, name) in order.withIndex()) {
                    val f = stems[name] ?: continue
                    val s = DawStore.addWav(ctx, p, f, names[name] ?: name, SourceInfo.KIND_STEM, clip.sourceId)
                    // nearly silent stems (no piano in the song...) are not added
                    if (Peaks.peak(Peaks.load(DawStore.peaksFile(ctx, p.id, s.id)), 0, s.frames) < 0.02f) {
                        DawStore.sourceFile(ctx, p.id, s.id).delete(); DawStore.peaksFile(ctx, p.id, s.id).delete()
                    } else made += s
                    progress(0.9f + 0.1f * (i + 1) / order.size)
                }
                edit { cur ->
                    var n = Edit.updateTrack(cur, track.id) { it.copy(mute = true) }
                    var index = n.tracks.indexOfFirst { it.id == track.id } + 1
                    for (s in made) {
                        val (np, _) = Edit.addSourceTrack(n, s, s.name, clip.start, index++)
                        n = np
                    }
                    n
                }
                info("msg_separated")
            } finally {
                work.deleteRecursively()
            }
        }
    }

    /** Merges [trackIds] (with their effects, volume and pan) into one new track; the originals are removed. */
    fun merge(trackIds: List<String>, name: String) {
        val p = project ?: return
        if (trackIds.size < 2) return
        stopTransport()
        runJob("job_merge") { progress, cancelled ->
            val tmp = File(ctx.cacheDir, "daw-merge.wav")
            Render.mixdownToWav(p, { cache.get(it) }, tmp, onlyTracks = trackIds.toSet(), applyMaster = false,
                progress = { progress(it * 0.85f) }, cancelled = cancelled)
            val s = DawStore.addWav(ctx, p, tmp, name, SourceInfo.KIND_BOUNCE)
            tmp.delete()
            edit { cur ->
                val index = cur.tracks.indexOfFirst { it.id in trackIds }.coerceAtLeast(0)
                var n = cur.copy(tracks = cur.tracks.filter { it.id !in trackIds })
                n = Edit.addSourceTrack(n, s, name, 0, index.coerceAtMost(n.tracks.size)).first
                n
            }
        }
    }

    /** For the device tests: waits for the current job. */
    suspend fun awaitJob() { jobRun?.join() }
}
