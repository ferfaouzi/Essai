package com.aimusicmaster.app.daw.core

import kotlin.math.max
import kotlin.math.min

/** Every editing operation of the studio, as pure functions: project in, new project out. */
object Edit {
    /** Shortest clip an edit may leave (10 ms). */
    const val MIN_LEN = SR / 100L

    private fun DawProject.mapTracks(f: (Track) -> Track) = copy(tracks = tracks.map(f), updatedAt = System.currentTimeMillis())
    private fun DawProject.mapTrack(id: String, f: (Track) -> Track) = mapTracks { if (it.id == id) f(it) else it }
    private fun DawProject.mapClip(id: String, f: (Clip) -> Clip) =
        mapTracks { t -> if (t.clips.any { it.id == id }) t.copy(clips = t.clips.map { if (it.id == id) f(it) else it }) else t }

    fun nextColor(p: DawProject): Long = DawProject.COLORS[p.tracks.size % DawProject.COLORS.size]

    // ---------------- tracks ----------------

    fun addTrack(p: DawProject, name: String, at: Int = p.tracks.size): Pair<DawProject, Track> {
        val t = Track(name = name, color = nextColor(p))
        val list = p.tracks.toMutableList().apply { add(at.coerceIn(0, size), t) }
        return p.copy(tracks = list, updatedAt = System.currentTimeMillis()) to t
    }

    fun removeTrack(p: DawProject, id: String) = p.copy(tracks = p.tracks.filter { it.id != id }, updatedAt = System.currentTimeMillis())

    fun duplicateTrack(p: DawProject, id: String, suffix: String): DawProject {
        val i = p.tracks.indexOfFirst { it.id == id }
        if (i < 0) return p
        val t = p.tracks[i]
        val copy = t.copy(id = newId(), name = t.name + suffix, solo = false, armed = false,
            clips = t.clips.map { it.copy(id = newId()) }, fx = t.fx.map { it.copy(id = newId()) })
        return p.copy(tracks = p.tracks.toMutableList().apply { add(i + 1, copy) }, updatedAt = System.currentTimeMillis())
    }

    fun moveTrack(p: DawProject, id: String, delta: Int): DawProject {
        val i = p.tracks.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in p.tracks.indices) return p
        val l = p.tracks.toMutableList()
        val t = l.removeAt(i); l.add(j, t)
        return p.copy(tracks = l, updatedAt = System.currentTimeMillis())
    }

    fun updateTrack(p: DawProject, id: String, f: (Track) -> Track) = p.mapTrack(id, f)

    /** Only one armed track at a time. */
    fun arm(p: DawProject, id: String) = p.mapTracks { it.copy(armed = it.id == id && !it.armed) }

    // ---------------- clips ----------------

    fun addClip(p: DawProject, trackId: String, clip: Clip) = p.mapTrack(trackId) { it.copy(clips = it.clips + clip) }

    fun deleteClip(p: DawProject, clipId: String) = p.mapTracks { t -> t.copy(clips = t.clips.filter { it.id != clipId }) }

    /** Moves a clip to [start] (never before 0), optionally onto another track. */
    fun moveClip(p: DawProject, clipId: String, start: Long, toTrack: String? = null): DawProject {
        val (from, clip) = p.clip(clipId) ?: return p
        val moved = clip.copy(start = max(0L, start))
        if (toTrack == null || toTrack == from.id || p.track(toTrack) == null) return p.mapClip(clipId) { moved }
        return deleteClip(p, clipId).mapTrack(toTrack) { it.copy(clips = it.clips + moved) }
    }

    /** Cuts the clip in two at timeline frame [at]. Returns the project and the id of the right part. */
    fun split(p: DawProject, clipId: String, at: Long): Pair<DawProject, String?> {
        val (track, c) = p.clip(clipId) ?: return p to null
        if (at <= c.start + MIN_LEN || at >= c.end - MIN_LEN) return p to null
        val leftLen = at - c.start
        val left = c.copy(length = leftLen, fadeOut = 0, fadeIn = min(c.fadeIn, leftLen))
        val right = c.copy(id = newId(), start = at, offset = c.offset + leftLen, length = c.length - leftLen,
            fadeIn = 0, fadeOut = min(c.fadeOut, c.length - leftLen))
        val out = p.mapTrack(track.id) { t -> t.copy(clips = t.clips.flatMap { if (it.id == clipId) listOf(left, right) else listOf(it) }) }
        return out to right.id
    }

    /** Moves the clip's left edge to [newStart] (the audio stays in place, only the visible part changes). */
    fun trimStart(p: DawProject, clipId: String, newStart: Long): DawProject {
        val (_, c) = p.clip(clipId) ?: return p
        val minStart = max(0L, c.start - c.offset)            // cannot reveal audio before the source's start
        val s = newStart.coerceIn(minStart, c.end - MIN_LEN)
        val d = s - c.start
        return p.mapClip(clipId) { it.copy(start = s, offset = it.offset + d, length = it.length - d, fadeIn = min(it.fadeIn, it.length - d)) }
    }

    /** Moves the clip's right edge to [newEnd] (limited by the source's length). */
    fun trimEnd(p: DawProject, clipId: String, newEnd: Long): DawProject {
        val (_, c) = p.clip(clipId) ?: return p
        val srcFrames = p.sources[c.sourceId]?.frames ?: (c.offset + c.length)
        val maxEnd = c.start + (srcFrames - c.offset)
        val e = newEnd.coerceIn(c.start + MIN_LEN, maxEnd)
        val len = e - c.start
        return p.mapClip(clipId) { it.copy(length = len, fadeOut = min(it.fadeOut, len)) }
    }

    fun updateClip(p: DawProject, clipId: String, f: (Clip) -> Clip) = p.mapClip(clipId) { c ->
        val n = f(c)
        n.copy(fadeIn = n.fadeIn.coerceIn(0, n.length), fadeOut = n.fadeOut.coerceIn(0, n.length - n.fadeIn))
    }

    /** Puts a copy of [clip] on [trackId] at [at]. Returns the project and the new clip's id. */
    fun paste(p: DawProject, clip: Clip, trackId: String, at: Long): Pair<DawProject, String> {
        val c = clip.copy(id = newId(), start = max(0L, at))
        return p.mapTrack(trackId) { it.copy(clips = it.clips + c) } to c.id
    }

    /** A copy of the clip right after it on the same track. */
    fun duplicateClip(p: DawProject, clipId: String): Pair<DawProject, String?> {
        val (t, c) = p.clip(clipId) ?: return p to null
        val (np, id) = paste(p, c, t.id, c.end)
        return np to id
    }

    /** Swaps the clip's audio for a processed copy (tempo / pitch change): same start, new length. */
    fun replaceSource(p: DawProject, clipId: String, source: SourceInfo, offset: Long, length: Long): DawProject =
        p.copy(sources = p.sources + (source.id to source)).mapClip(clipId) {
            it.copy(sourceId = source.id, offset = offset, length = length, fadeIn = min(it.fadeIn, length), fadeOut = min(it.fadeOut, length))
        }

    fun addSource(p: DawProject, s: SourceInfo) = p.copy(sources = p.sources + (s.id to s))

    /** New track holding one clip with the whole [source]. */
    fun addSourceTrack(p: DawProject, source: SourceInfo, name: String, at: Long = 0, index: Int = p.tracks.size): Pair<DawProject, Track> {
        val (p1, t) = addTrack(addSource(p, source), name, index)
        val c = Clip(sourceId = source.id, start = at, length = source.frames, name = name)
        return addClip(p1, t.id, c) to t
    }

    // ---------------- effects (trackId null = master) ----------------

    private fun DawProject.mapFx(trackId: String?, f: (List<FxSlot>) -> List<FxSlot>): DawProject =
        if (trackId == null) copy(masterFx = f(masterFx), updatedAt = System.currentTimeMillis()) else mapTrack(trackId) { it.copy(fx = f(it.fx)) }

    fun addFx(p: DawProject, trackId: String?, type: FxType): Pair<DawProject, FxSlot> {
        val s = FxSlot(type = type)
        return p.mapFx(trackId) { it + s } to s
    }

    fun removeFx(p: DawProject, trackId: String?, slotId: String) = p.mapFx(trackId) { l -> l.filter { it.id != slotId } }

    fun moveFx(p: DawProject, trackId: String?, slotId: String, delta: Int) = p.mapFx(trackId) { l ->
        val i = l.indexOfFirst { it.id == slotId }; val j = i + delta
        if (i < 0 || j !in l.indices) l else l.toMutableList().apply { add(j, removeAt(i)) }
    }

    fun setFx(p: DawProject, trackId: String?, slotId: String, f: (FxSlot) -> FxSlot) =
        p.mapFx(trackId) { l -> l.map { if (it.id == slotId) f(it) else it } }

    fun setParam(p: DawProject, trackId: String?, slotId: String, key: String, v: Float) = setFx(p, trackId, slotId) { s ->
        val spec = s.type.param(key)
        s.copy(params = s.params + (key to v.coerceIn(spec.min, spec.max)))
    }

    // ---------------- helpers ----------------

    /** Grid snap: nearest beat (or [div] of a beat). */
    fun snap(p: DawProject, frame: Long, div: Int = 1): Long {
        val step = p.framesPerBeat / div
        return (Math.round(frame / step) * step).toLong().coerceAtLeast(0)
    }

    /** Sources no clip uses any more (deleted when the project is closed, never during an undo-able session). */
    fun unusedSources(p: DawProject): Set<String> {
        val used = p.tracks.flatMap { t -> t.clips.map { it.sourceId } }.toSet()
        return p.sources.keys - used
    }
}
