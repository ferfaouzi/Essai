package com.aimusicmaster.app.ui.daw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.daw.DawSession
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.ui.theme.Black
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlin.math.log10
import kotlin.math.pow

/** The mixing desk: one strip per track (meter, fader, pan, mute / solo / record, effects) and the master. */
@Composable
fun MixerView(p: DawProject, onFx: (String?) -> Unit, onTrackMenu: (String) -> Unit, modifier: Modifier = Modifier) {
    val meters by DawSession.meters.collectAsState()
    Row(modifier.fillMaxSize().background(Black).horizontalScroll(rememberScrollState()).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (t in p.tracks) {
            Strip(
                name = t.name, color = Color(t.color), volumeDb = t.volumeDb, pan = t.pan, meter = meters[t.id],
                fxCount = t.fx.size, fxOn = t.fx.any { it.enabled }, tag = t.name,
                onVolume = { v -> DawSession.setTrack(t.id, "vol") { it.copy(volumeDb = v) } },
                onPan = { v -> DawSession.setTrack(t.id, "pan") { it.copy(pan = v) } },
                onFx = { onFx(t.id) }, onName = { onTrackMenu(t.id) },
            ) {
                SmallToggle("M", t.mute, Color(0xFFF59E0B), "mix_mute_${t.name}") { DawSession.setTrack(t.id) { it.copy(mute = !it.mute) } }
                SmallToggle("S", t.solo, Color(0xFF22C55E), "mix_solo_${t.name}") { DawSession.setTrack(t.id) { it.copy(solo = !it.solo) } }
                SmallToggle("●", t.armed, ErrorRed, "mix_arm_${t.name}") { DawSession.arm(t.id) }
            }
        }
        Strip(
            name = tr("master"), color = Gold, volumeDb = p.masterDb, pan = null, meter = meters["master"],
            fxCount = p.masterFx.size, fxOn = p.masterFx.any { it.enabled }, tag = "master",
            onVolume = { DawSession.setMaster(it) }, onPan = {}, onFx = { onFx(null) }, onName = {},
        ) {}
    }
}

private fun dbToPos(db: Float) = if (db <= -60f) 0f else ((db + 60f) / 72f).coerceIn(0f, 1f).pow(1.6f)
private fun posToDb(p: Float) = if (p <= 0.001f) -60f else (p.coerceIn(0f, 1f).pow(1 / 1.6f) * 72f - 60f).coerceIn(-60f, 12f)

@Composable
private fun Strip(
    name: String, color: Color, volumeDb: Float, pan: Float?, meter: Pair<Float, Float>?, fxCount: Int, fxOn: Boolean, tag: String,
    onVolume: (Float) -> Unit, onPan: (Float) -> Unit, onFx: () -> Unit, onName: () -> Unit, buttons: @Composable () -> Unit,
) {
    Column(Modifier.width(88.dp).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(Surface1).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(color, RoundedCornerShape(2.dp)))
        Text(name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp).clickable { onName() })
        Text("FX" + if (fxCount > 0) " $fxCount" else " +", fontSize = 11.sp, color = if (fxOn) Gold else TextDim,
            modifier = Modifier.padding(vertical = 4.dp).clip(RoundedCornerShape(4.dp)).border(1.dp, TextDim.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                .clickable { onFx() }.padding(horizontal = 8.dp, vertical = 2.dp).testTag("mix_fx_$tag"))
        if (pan != null) {
            Text(tr("pan") + " " + when { pan < -0.02f -> "L${(-pan * 100).toInt()}"; pan > 0.02f -> "R${(pan * 100).toInt()}"; else -> "C" },
                fontSize = 10.sp, color = TextDim)
            PanBar(pan, onPan, Modifier.fillMaxWidth().height(22.dp).testTag("pan_$tag"))
        } else Spacer(Modifier.height(36.dp))
        Row(Modifier.weight(1f).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Meter(meter, Modifier.width(10.dp).fillMaxHeight())
            Fader(volumeDb, onVolume, Modifier.width(36.dp).fillMaxHeight().testTag("fader_$tag"))
        }
        Text((if (volumeDb <= -60f) "-∞" else "%+.1f".format(volumeDb)) + " dB", fontSize = 11.sp, color = TextDim)
        Row(Modifier.padding(top = 4.dp)) { buttons() }
    }
}

/** Vertical fader (-60..+12 dB); double tap = 0 dB. */
@Composable
fun Fader(db: Float, onChange: (Float) -> Unit, modifier: Modifier) {
    val cur by rememberUpdatedState(db)
    Canvas(modifier
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onChange(0f) }) }
        .pointerInput(Unit) {
            awaitEachGesture {
                val d = awaitFirstDown()
                var startPos = dbToPos(cur); var y0 = d.position.y
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull() ?: break
                    if (!c.pressed) break
                    val dy = c.position.y - y0
                    if (kotlin.math.abs(dy) > 2) {
                        c.consume()
                        val np = (startPos - dy / size.height).coerceIn(0f, 1f)
                        onChange((posToDb(np) * 10).toInt() / 10f)
                        startPos = np; y0 = c.position.y
                    }
                }
            }
        }) {
        val trackX = size.width / 2
        drawRoundRect(Surface2, Offset(trackX - 3, 0f), Size(6f, size.height), CornerRadius(3f, 3f))
        val zero = size.height * (1 - dbToPos(0f))
        drawLine(TextDim, Offset(trackX - 14, zero), Offset(trackX + 14, zero), 1f)
        val y = size.height * (1 - dbToPos(db))
        drawRoundRect(Color(0xFFDADAE4), Offset(trackX - size.width / 2 + 2, y - 10), Size(size.width - 4, 20f), CornerRadius(4f, 4f))
        drawLine(Black, Offset(trackX - size.width / 2 + 6, y), Offset(trackX + size.width / 2 - 6, y), 2f)
    }
}

@Composable
private fun PanBar(pan: Float, onChange: (Float) -> Unit, modifier: Modifier) {
    Canvas(modifier
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onChange(0f) }) }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown()
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull() ?: break
                    if (!c.pressed) break
                    c.consume()
                    val v = (c.position.x / size.width * 2 - 1).coerceIn(-1f, 1f)
                    onChange(if (kotlin.math.abs(v) < 0.05f) 0f else (v * 100).toInt() / 100f)
                }
            }
        }) {
        drawRoundRect(Surface2, Offset(0f, size.height / 2 - 3), Size(size.width, 6f), CornerRadius(3f, 3f))
        val cx = size.width / 2; val x = cx + pan * size.width / 2
        drawLine(Gold, Offset(cx, size.height / 2), Offset(x, size.height / 2), 6f)
        drawCircle(Color.White, 8f, Offset(x, size.height / 2))
    }
}

/** Stereo peak meter, green → yellow → red, -48..+3 dB. */
@Composable
fun Meter(m: Pair<Float, Float>?, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width / 2 - 1
        val brush = Brush.verticalGradient(listOf(Color(0xFFEF4444), Color(0xFFEAB308), Color(0xFF22C55E), Color(0xFF166534)))
        fun level(v: Float): Float {
            if (v <= 0f) return 0f
            val d = 20 * log10(v)
            return ((d + 48f) / 51f).coerceIn(0f, 1f)
        }
        drawRect(Surface2, Offset.Zero, size)
        val l = level(m?.first ?: 0f); val r = level(m?.second ?: 0f)
        drawRect(brush, Offset(0f, size.height * (1 - l)), Size(w, size.height * l))
        drawRect(brush, Offset(w + 2, size.height * (1 - r)), Size(w, size.height * r))
        if ((m?.first ?: 0f) >= 1f || (m?.second ?: 0f) >= 1f) drawRect(Color.Red, Offset.Zero, Size(size.width, 4f))
    }
}
