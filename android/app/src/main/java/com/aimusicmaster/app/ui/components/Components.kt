package com.aimusicmaster.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.SongDto
import com.aimusicmaster.app.ui.theme.ElectricBlue
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.GoldGradient
import com.aimusicmaster.app.ui.theme.Purple
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import com.aimusicmaster.app.util.Share
import com.aimusicmaster.app.util.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Animated equalizer-style sound waves (gold → purple → electric blue). */
@Composable
fun AnimatedWaves(modifier: Modifier = Modifier, active: Boolean = true, bars: Int = 32, height: Dp = 56.dp) {
    val transition = rememberInfiniteTransition(label = "waves")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(if (active) 1400 else 6000, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    val brush = Brush.horizontalGradient(listOf(Gold, Purple, ElectricBlue))
    Canvas(modifier.fillMaxWidth().height(height)) {
        val w = size.width / bars
        for (i in 0 until bars) {
            val t = i.toFloat() / bars
            val amp = if (active) 0.25f + 0.75f * abs(sin(phase + t * 6f) * sin(phase * 0.5f + t * 3f))
            else 0.15f + 0.1f * abs(sin(phase + t * 4f))
            val h = size.height * amp
            drawRoundRect(
                brush = brush,
                topLeft = Offset(i * w + w * 0.2f, (size.height - h) / 2),
                size = Size(w * 0.6f, h),
                cornerRadius = CornerRadius(w * 0.3f),
            )
        }
    }
}

/** Real waveform of the song (peaks computed by the backend) with playback progress and tap-to-seek. */
@Composable
fun Waveform(peaks: List<Float>, progress: Float, modifier: Modifier = Modifier, onSeek: ((Float) -> Unit)? = null) {
    val data = if (peaks.isEmpty()) List(80) { 0.2f } else peaks
    val played = Brush.horizontalGradient(listOf(Gold, Purple))
    Canvas(
        modifier
            .fillMaxWidth()
            .height(72.dp)
            .pointerInput(onSeek) {
                if (onSeek != null) detectTapGestures { onSeek(it.x / size.width) }
            }
    ) {
        val w = size.width / data.size
        data.forEachIndexed { i, p ->
            val h = (size.height * (0.08f + 0.92f * p.coerceIn(0f, 1f)))
            val x = i * w
            val isPlayed = (i.toFloat() / data.size) <= progress
            if (isPlayed) {
                drawRoundRect(played, Offset(x + w * 0.15f, (size.height - h) / 2), Size(w * 0.7f, h), CornerRadius(w))
            } else {
                drawRoundRect(Color(0xFF3A3A4D), Offset(x + w * 0.15f, (size.height - h) / 2), Size(w * 0.7f, h), CornerRadius(w))
            }
        }
    }
}

@Composable
fun PremiumCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Surface1)
            .border(1.dp, Brush.linearGradient(listOf(Gold.copy(alpha = 0.5f), Purple.copy(alpha = 0.4f), ElectricBlue.copy(alpha = 0.3f))), RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = MaterialTheme.typography.titleMedium, color = Gold)
}

@Composable
fun GoldButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) GoldGradient else Brush.linearGradient(listOf(Surface2, Surface2)))
            .clickable(enabled = enabled && !loading, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(24.dp), color = Color.Black, strokeWidth = 2.dp)
        else Text(text, color = if (enabled) Color.Black else TextDim, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipGroup(
    options: List<Pair<String, String>>, // id to label
    selected: Set<String>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (id, label) ->
            FilterChip(
                selected = id in selected,
                onClick = { onToggle(id) },
                label = { Text(label) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Purple.copy(alpha = 0.35f),
                    selectedLabelColor = Color.White,
                ),
            )
        }
    }
}

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit,
    steps: Int = 0,
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.bodyMedium, color = Gold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
fun Selector(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextDim)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(options.firstOrNull { it.first == selected }?.second ?: selected, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (id, text) ->
                    DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(id); open = false })
                }
            }
        }
    }
}

@Composable
fun CopyButton(label: String, text: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = {
            Share.copy(context, label, text)
            copied = true
            scope.launch { delay(1500); copied = false }
        },
        modifier = modifier,
        enabled = text.isNotBlank(),
    ) {
        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (copied) stringResource(R.string.copied) else label, maxLines = 1)
    }
}

@Composable
fun CoverImage(url: String, modifier: Modifier = Modifier, corner: Dp = 14.dp) {
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(corner)).background(Brush.linearGradient(listOf(Purple, ElectricBlue))),
    )
}

@Composable
fun SongCard(song: SongDto, isPlaying: Boolean, onOpen: () -> Unit, onPlay: () -> Unit, modifier: Modifier = Modifier, meta: String? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Surface1)
            .clickable(onClick = onOpen)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(song.coverUrl, Modifier.size(64.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (song.favorite) Icon(Icons.Filled.Star, null, tint = Gold, modifier = Modifier.padding(start = 4.dp).size(16.dp))
            }
            Text(song.style, style = MaterialTheme.typography.bodySmall, color = TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (meta.isNullOrEmpty()) formatDuration(song.durationMs) else formatDuration(song.durationMs) + " · " + meta,
                style = MaterialTheme.typography.labelSmall, color = Gold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onPlay) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (isPlaying) R.string.pause else R.string.play),
                tint = Gold, modifier = Modifier.size(34.dp),
            )
        }
    }
}

@Composable
fun ErrorBanner(code: String?, onDismiss: () -> Unit) {
    if (code == null) return
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0x33F87171)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(errorMessage(code), modifier = Modifier.weight(1f), color = Color(0xFFFECACA))
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
    }
}

@Composable
fun errorMessage(code: String): String = stringResource(
    when {
        code == "network" -> R.string.err_network
        code == "local_anthropic_key_missing" -> R.string.err_local_anthropic_key
        code == "local_elevenlabs_key_missing" -> R.string.err_local_elevenlabs_key
        code == "provider_quota_exceeded" -> R.string.err_quota
        code == "audio_processing_failed" -> R.string.err_audio_processing
        code == "ace_failed" -> R.string.err_ace_failed
        code == "too_many_active_jobs" -> R.string.err_too_many_jobs
        code == "not_available_offline_mode" -> R.string.err_not_available_local
        code == "daily_limit_reached" -> R.string.err_daily_limit
        code.startsWith("lyrics_engine_not_configured") -> R.string.err_lyrics_not_configured
        code == "provider_not_configured" -> R.string.err_music_not_configured
        code == "lyrics_request_declined" -> R.string.err_declined
        code.contains("rate_limited") -> R.string.err_rate_limited
        code.contains("auth_failed") -> R.string.err_engine_auth
        code == "provider_rejected_request" -> R.string.err_provider_rejected
        code == "timeout" || code == "provider_timeout" -> R.string.err_timeout
        code == "server_restarted" -> R.string.err_server_restarted
        code == "bad_credentials" -> R.string.err_bad_credentials
        code == "email_taken" -> R.string.err_email_taken
        code == "validation_error" -> R.string.err_validation
        code == "lyrics_or_description_required" -> R.string.err_need_lyrics
        code == "max_length_reached" -> R.string.err_max_length
        code == "bad_server_url" -> R.string.err_bad_url
        code == "invalid_token" || code == "missing_token" || code == "unknown_user" -> R.string.err_session
        code.startsWith("provider_") -> R.string.err_provider
        else -> R.string.err_generic
    }
)
