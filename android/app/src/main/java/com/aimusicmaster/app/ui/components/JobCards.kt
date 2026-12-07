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
