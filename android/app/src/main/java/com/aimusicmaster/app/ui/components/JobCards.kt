package com.aimusicmaster.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.R
import com.aimusicmaster.app.ui.TrackedJob
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim

@Composable
fun JobCards(
    jobs: List<TrackedJob>,
    onCancel: (String) -> Unit,
    onDismiss: (String) -> Unit,
    onOpenSong: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (jobs.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        jobs.forEach { t -> JobCard(t, onCancel, onDismiss, onOpenSong) }
    }
}

@Composable
private fun JobCard(t: TrackedJob, onCancel: (String) -> Unit, onDismiss: (String) -> Unit, onOpenSong: (String) -> Unit) {
    val job = t.job
    val progress by animateFloatAsState(safeFraction(job.progress.toFloat()), label = "progress")
    PremiumCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    t.title.ifBlank { stringResource(R.string.generation) },
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stageLabel(job.stage) + if (job.isActive) "  •  ${(progress * 100).toInt()}%" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (job.status == "failed") ErrorRed else TextDim,
                )
            }
            if (job.isActive) {
                IconButton(onClick = { onCancel(job.id) }) {
                    Icon(Icons.Filled.Stop, contentDescription = stringResource(R.string.stop), tint = ErrorRed)
                }
            } else {
                IconButton(onClick = { onDismiss(job.id) }) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close))
                }
            }
        }
        if (job.isActive && job.startedAt != null) {
            // ticks every second while the card is shown: elapsed time and, when known, time left
            val now by produceState(System.currentTimeMillis(), job.id) {
                while (true) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) }
            }
            val elapsed = stringResource(R.string.job_elapsed, clock(((now - job.startedAt) / 1000).coerceAtLeast(0)))
            val left = job.etaSeconds?.takeIf { it > 0 }?.let { stringResource(R.string.job_remaining, roughDuration(it)) }
            Text(listOfNotNull(elapsed, left).joinToString("  •  "), style = MaterialTheme.typography.bodySmall, color = TextDim)
        }
        if (job.isActive) {
            AnimatedWaves(active = true, bars = 40, height = 28.dp)
            LinearProgressIndicator(
                progress = { safeFraction(progress) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = Gold, trackColor = Surface2,
            )
        }
        if (job.status == "failed" && job.error != null) {
            Text(errorMessage(job.error), color = ErrorRed, style = MaterialTheme.typography.bodySmall)
        }
        if (job.status == "succeeded" && job.songId != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onOpenSong(job.songId) },
                    colors = ButtonDefaults.buttonColors(containerColor = Gold),
                ) { Text(stringResource(R.string.open_song)) }
                OutlinedButton(onClick = { onDismiss(job.id) }) { Text(stringResource(R.string.close)) }
            }
        }
    }
}

/** Progress indicators crash on NaN (their accessibility semantics reject it): clamp and map NaN to 0. */
fun safeFraction(v: Float): Float = if (v.isNaN()) 0f else v.coerceIn(0f, 1f)

/** 75 -> "1:15", 3725 -> "1:02:05". */
fun clock(seconds: Long): String {
    val h = seconds / 3600; val m = (seconds % 3600) / 60; val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Time left, rounded so it does not flicker: "40 s", "3 min", "1 h 05". */
fun roughDuration(seconds: Int): String = when {
    seconds < 60 -> "${((seconds + 9) / 10) * 10} s"
    seconds < 3600 -> "${(seconds + 30) / 60} min"
    else -> "%d h %02d".format(seconds / 3600, (seconds % 3600) / 60)
}
