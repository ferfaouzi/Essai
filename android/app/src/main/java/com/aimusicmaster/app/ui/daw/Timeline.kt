package com.aimusicmaster.app.ui.daw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.daw.DawSession
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.daw.core.Peaks
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.ui.theme.Black
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Zoom and scroll of the timeline (kept while the editor is open). */
class TimelineView {
    /** Pixels per second. */
    var pxPerSec by mutableFloatStateOf(60f)
    /** Left edge of the view, in frames. */
    var scroll by mutableFloatStateOf(0f)
    var scrollY by mutableFloatStateOf(0f)
    var trackHeight by mutableStateOf(84.dp)

    fun zoomBy(f: Float, anchorPx: Float = 0f) {
        val anchorFrame = scroll + anchorPx / pxPerSec * SR
        pxPerSec = (pxPerSec * f).coerceIn(2f, 1500f)
        scroll = (anchorFrame - anchorPx / pxPerSec * SR).coerceAtLeast(0f)
    }

    fun heightBy(d: Dp) { trackHeight = (trackHeight + d).coerceIn(48.dp, 220.dp) }
}

private val HEADER_W = 118.dp
private val RULER_H = 26.dp

private enum class Hit { NONE, CLIP, EDGE_L, EDGE_R }

@Composable
fun Timeline(p: DawProject, view: TimelineView, selectedClip: String?, selectedTrack: String?, recording: Boolean,
             onTrackMenu: (String) -> Unit, onFx: (String) -> Unit, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val rowPx = with(density) { view.trackHeight.toPx() }
    Column(modifier.fillMaxSize().background(Black)) {
        Row(Modifier.fillMaxWidth().height(RULER_H)) {
            Box(Modifier.width(HEADER_W).fillMaxHeight().background(Surface1), contentAlignment = Alignment.Center) {
                Text(tr("tracks_count", p.tracks.size), color = TextDim, fontSize = 11.sp)
            }
            Ruler(p, view, Modifier.weight(1f).fillMaxHeight())
        }
        Row(Modifier.fillMaxSize()) {
            // track headers, scrolled with the lanes
            Box(Modifier.width(HEADER_W).fillMaxHeight().background(Surface1).clipToBounds()
                .pointerInput(Unit) {
                    detectVerticalDragGestures { ch, dy ->
                        ch.consume()
                        view.scrollY = (view.scrollY - dy).coerceIn(0f, max(0f, p.tracks.size * rowPx - size.height + rowPx))
                    }
                }) {
                Column(Modifier.offset { IntOffset(0, -view.scrollY.roundToInt()) }) {
                    for (t in p.tracks) TrackHeader(t, selected = t.id == selectedTrack, height = view.trackHeight,
                        onTap = { DawSession.select(null, t.id) }, onMenu = { onTrackMenu(t.id) }, onFx = { onFx(t.id) })
                }
            }
            Lanes(p, view, selectedClip, selectedTrack, recording, rowPx, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun TrackHeader(t: com.aimusicmaster.app.daw.core.Track, selected: Boolean, height: Dp, onTap: () -> Unit, onMenu: () -> Unit, onFx: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(height).background(if (selected) Surface2 else Surface1).clickable { onTap() }
        .testTag("track_header_${t.name}")) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(Color(t.color)))
        Column(Modifier.padding(start = 6.dp, end = 4.dp, top = 4.dp).fillMaxWidth()) {
            Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().clickable { onMenu() }.testTag("track_name_${t.name}"))
            Spacer(Modifier.height(4.dp))
            Row {
                SmallToggle("M", t.mute, Color(0xFFF59E0B), "mute_${t.name}") { DawSession.setTrack(t.id) { it.copy(mute = !it.mute) } }
                SmallToggle("S", t.solo, Color(0xFF22C55E), "solo_${t.name}") { DawSession.setTrack(t.id) { it.copy(solo = !it.solo) } }
                SmallToggle("●", t.armed, ErrorRed, "arm_${t.name}") { DawSession.arm(t.id) }
            }
            if (height >= 70.dp) {
                Spacer(Modifier.height(4.dp))
                Text("FX" + if (t.fx.isNotEmpty()) " ${t.fx.size}" else " +", fontSize = 11.sp,
                    color = if (t.fx.any { it.enabled }) Gold else TextDim,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).border(1.dp, TextDim.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                        .clickable { onFx() }.padding(horizontal = 6.dp, vertical = 1.dp).testTag("fx_${t.name}"))
            }
        }
    }
}

@Composable
fun SmallToggle(label: String, on: Boolean, color: Color, tag: String, onClick: () -> Unit) {
    Box(Modifier.padding(end = 4.dp).size(26.dp, 22.dp).clip(RoundedCornerShape(4.dp))
        .background(if (on) color else Surface2).clickable { onClick() }.testTag(tag), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (on) Black else TextDim)
    }
}

/** Bar numbers (or seconds when zoomed far out); a tap or a drag moves the playhead. */
@Composable
private fun Ruler(p: DawProject, view: TimelineView, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val pos by DawSession.position.collectAsState()
    val proj by rememberUpdatedState(p)
    Canvas(modifier.background(Surface1).testTag("ruler")
        .pointerInput(Unit) {
            awaitEachGesture {
                val d = awaitFirstDown()
                fun seekTo(x: Float) = DawSession.seek(DawSession.snapFrame((view.scroll + x / view.pxPerSec * SR).toLong()))
                seekTo(d.position.x)
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull() ?: break
                    if (!c.pressed) break
                    c.consume(); seekTo(c.position.x)
                }
            }
        }) {
        val fpb = proj.framesPerBar
        val pxPerBar = (fpb / SR * view.pxPerSec).toFloat()
        val every = when { pxPerBar >= 40 -> 1; pxPerBar >= 16 -> 4; pxPerBar >= 6 -> 8; else -> 32 }
        val first = (view.scroll / fpb).toInt()
        var bar = first - first % every
        while (true) {
            val x = ((bar * fpb - view.scroll) / SR * view.pxPerSec).toFloat()
            if (x > size.width) break
            if (x >= -50) {
                drawLine(TextDim, Offset(x, size.height * 0.45f), Offset(x, size.height), 1f)
                drawText(measurer, "${bar + 1}", Offset(x + 3, 2f), TextStyle(color = TextDim, fontSize = 10.sp))
            }
            bar += every
        }
        val px = (pos - view.scroll) / SR * view.pxPerSec
        drawLine(Gold, Offset(px, 0f), Offset(px, size.height), 3f)
    }
}

@Composable
private fun Lanes(p: DawProject, view: TimelineView, selectedClip: String?, selectedTrack: String?, recording: Boolean,
                  rowPx: Float, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val pos by DawSession.position.collectAsState()
    val proj by rememberUpdatedState(p)
    val sel by rememberUpdatedState(selectedClip)
    val slop = LocalViewConfiguration.current.touchSlop
    val edgePx = with(LocalDensity.current) { 22.dp.toPx() }
    val labelStyle = TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)

    fun frameAt(x: Float) = view.scroll + x / view.pxPerSec * SR
    fun xOf(frame: Long) = (frame - view.scroll) / SR * view.pxPerSec

    Canvas(modifier.clipToBounds().testTag("lanes").pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pr = proj
            val row = ((down.position.y + view.scrollY) / rowPx).toInt()
            val track = pr.tracks.getOrNull(row)
            val f = frameAt(down.position.x).toLong()
            var hitClip = track?.clips?.lastOrNull { f >= it.start && f < it.end }
            var hit = if (hitClip != null) Hit.CLIP else Hit.NONE
            // edges of the selected clip (a bit outside it too)
            val selClip = sel?.let { id -> pr.clip(id) }
            if (selClip != null && selClip.first.id == track?.id) {
                val c = selClip.second
                if (abs(down.position.x - xOf(c.start)) < edgePx) { hit = Hit.EDGE_L; hitClip = c }
                else if (abs(down.position.x - xOf(c.end)) < edgePx) { hit = Hit.EDGE_R; hitClip = c }
            }
            val clipSelected = hitClip != null && hitClip.id == sel
            val origStart = hitClip?.start ?: 0L
            val origEnd = hitClip?.end ?: 0L
            var moved = false; var zoom = false
            var total = Offset.Zero
            var lastDist = 0f
            while (true) {
                val e = awaitPointerEvent()
                val pressed = e.changes.filter { it.pressed }
                if (pressed.isEmpty()) break
                if (pressed.size >= 2) {
                    val a = pressed[0].position; val b = pressed[1].position
                    val dist = hypot(a.x - b.x, a.y - b.y)
                    if (zoom && lastDist > 0) view.zoomBy(dist / lastDist, (a.x + b.x) / 2)
                    lastDist = dist; zoom = true; moved = true
                    e.changes.forEach { it.consume() }
                    continue
                }
                if (zoom) continue
                val c = pressed[0]
                val d = c.positionChange()
                total += d
                if (!moved && hypot(total.x, total.y) > slop) moved = true
                if (!moved) continue
                c.consume()
                val dFrames = (total.x / view.pxPerSec * SR).toLong()
                when {
                    hitClip != null && hit == Hit.EDGE_L -> DawSession.trimStart(hitClip.id, DawSession.snapFrame(origStart + dFrames))
                    hitClip != null && hit == Hit.EDGE_R -> DawSession.trimEnd(hitClip.id, DawSession.snapFrame(origEnd + dFrames))
                    hitClip != null && clipSelected -> {
                        val toRow = ((c.position.y + view.scrollY) / rowPx).toInt().coerceIn(0, pr.tracks.size - 1)
                        DawSession.moveClip(hitClip.id, DawSession.snapFrame(origStart + dFrames), pr.tracks[toRow].id)
                    }
                    else -> {
                        view.scroll = (view.scroll - d.x / view.pxPerSec * SR).coerceAtLeast(0f)
                        val maxY = max(0f, pr.tracks.size * rowPx - size.height + rowPx)
                        view.scrollY = (view.scrollY - d.y).coerceIn(0f, maxY)
                    }
                }
            }
            if (!moved) {
                if (hitClip != null) DawSession.select(hitClip.id, track?.id)
                else {
                    DawSession.select(null, track?.id)
                    DawSession.seek(DawSession.snapFrame(f))
                }
            }
        }
    }) {
        drawRect(Black)
        val fpb = proj.framesPerBeat
        val pxPerBeat = (fpb / SR * view.pxPerSec).toFloat()
        // grid
        val beatsPerLine = when { pxPerBeat >= 14 -> 1; pxPerBeat >= 4 -> proj.beatsPerBar; else -> proj.beatsPerBar * 8 }
        var beat = (view.scroll / fpb).toInt().let { it - it % beatsPerLine }
        while (true) {
            val x = ((beat * fpb - view.scroll) / SR * view.pxPerSec).toFloat()
            if (x > size.width) break
            val bar = beat % proj.beatsPerBar == 0
            drawLine(if (bar) Color(0xFF2A2A38) else Color(0xFF16161F), Offset(x, 0f), Offset(x, size.height), 1f)
            beat += beatsPerLine
        }
        val cr = CornerRadius(6f, 6f)
        proj.tracks.forEachIndexed { row, t ->
            val top = row * rowPx - view.scrollY
            if (top > size.height || top + rowPx < 0) return@forEachIndexed
            if (t.id == selectedTrack) drawRect(Color.White.copy(alpha = 0.03f), Offset(0f, top), Size(size.width, rowPx))
            drawLine(Color(0xFF22222E), Offset(0f, top + rowPx), Offset(size.width, top + rowPx), 1f)
            val col = Color(t.color)
            val dim = t.mute
            for (c in t.clips) {
                val x0 = xOf(c.start); val x1 = xOf(c.end)
                if (x1 < 0 || x0 > size.width) continue
                val y0 = top + 3; val h = rowPx - 6
                drawRoundRect(col.copy(alpha = if (dim) 0.12f else 0.28f), Offset(x0, y0), Size(x1 - x0, h), cr)
                // waveform from the peak overview
                val pk = DawSession.cache.peaks(c.sourceId)
                if (pk.isNotEmpty()) {
                    val mid = y0 + h / 2 + 6
                    val half = (h - 16) / 2
                    val from = max(0f, x0).toInt(); val to = minOf(size.width, x1).toInt()
                    val framesPerPx = SR / view.pxPerSec
                    val gain = com.aimusicmaster.app.daw.core.db(c.gainDb)
                    val waveCol = col.copy(alpha = if (dim) 0.35f else 0.95f)
                    var x = from
                    while (x < to) {
                        val fr = c.offset + ((x - x0) * framesPerPx).toLong()
                        val v = (Peaks.peak(pk, fr, fr + framesPerPx.toLong() + 1) * gain).coerceAtMost(1f) * half
                        if (v > 0.5f) drawLine(waveCol, Offset(x.toFloat(), mid - v), Offset(x.toFloat(), mid + v), 1f)
                        x++
                    }
                }
                // fades
                if (c.fadeIn > 0) drawLine(Color.White.copy(alpha = 0.7f), Offset(x0, y0 + h), Offset(xOf(c.start + c.fadeIn), y0), 1.5f)
                if (c.fadeOut > 0) drawLine(Color.White.copy(alpha = 0.7f), Offset(xOf(c.end - c.fadeOut), y0), Offset(x1, y0 + h), 1.5f)
                val selected = c.id == selectedClip
                drawRoundRect(if (selected) Color.White else col, Offset(x0, y0), Size(x1 - x0, h), cr,
                    style = Stroke(if (selected) 4f else 1.5f))
                if (selected) {
                    // trim handles
                    drawRoundRect(Color.White, Offset(x0 - 4, y0 + h / 2 - 18), Size(8f, 36f), CornerRadius(3f, 3f))
                    drawRoundRect(Color.White, Offset(x1 - 4, y0 + h / 2 - 18), Size(8f, 36f), CornerRadius(3f, 3f))
                }
                val name = c.name.ifBlank { proj.sources[c.sourceId]?.name ?: "" }
                if (x1 - x0 > 30 && name.isNotEmpty()) {
                    val layout = measurer.measure(name, labelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        constraints = androidx.compose.ui.unit.Constraints(maxWidth = max(1, (x1 - max(0f, x0) - 8).toInt())))
                    drawText(layout, topLeft = Offset(max(0f, x0) + 5, y0 + 2))
                }
            }
            if (recording && t.armed) {
                val start = DawSession.recordingStart
                val x0 = xOf(start); val x1 = xOf(pos)
                if (x1 > x0) drawRoundRect(ErrorRed.copy(alpha = 0.35f), Offset(x0, top + 3), Size(x1 - x0, rowPx - 6), cr)
            }
        }
        val px = xOf(pos)
        drawLine(Gold, Offset(px, 0f), Offset(px, size.height), 3f)
    }
}

/** Keeps the playhead visible while playing. */
fun followPlayhead(view: TimelineView, pos: Long, widthPx: Float) {
    val x = (pos - view.scroll) / SR * view.pxPerSec
    if (x > widthPx * 0.85f || x < 0) view.scroll = (pos - widthPx * 0.15f / view.pxPerSec * SR).coerceAtLeast(0f)
}
