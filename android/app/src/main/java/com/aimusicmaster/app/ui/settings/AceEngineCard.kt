package com.aimusicmaster.app.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import com.aimusicmaster.app.ui.library.ltr
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.R
import com.aimusicmaster.app.local.offline.AceDownloadWorker
import com.aimusicmaster.app.local.offline.AceStep
import com.aimusicmaster.app.ui.components.GoldButton
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Offline edition: install, follow and remove the ACE-Step singing engine (one-time public download, no account). */
@Composable
fun AceEngineCard() {
    val context = LocalContext.current
    val ace = remember { AceStep.get(context) }
    val st by ace.state.collectAsState()
    var reason by remember { mutableStateOf<String?>("checking") }
    LaunchedEffect(st.installed, st.downloading) {
        reason = withContext(Dispatchers.IO) { ace.refreshState(); ace.unavailableReason() }
    }
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)
    var askDelete by remember { mutableStateOf(false) }
    if (askDelete) {
        // 3.3 GB to download again: never deleted without a confirmation
        val bytes = remember { ace.dir.walk().filter { it.isFile }.sumOf { it.length() } }
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text(ltr("ace_delete_q")) },
            text = { Text(ltr("ace_delete_text", size(bytes))) },
            confirmButton = {
                TextButton(onClick = { askDelete = false; ace.deleteModels(); reason = "models_missing" }) {
                    Text(stringResource(R.string.ace_delete), color = ErrorRed)
                }
            },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    PremiumCard {
        SectionTitle(stringResource(R.string.ace_title))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ace_desc), style = MaterialTheme.typography.bodyMedium)
            when {
                reason == "engine_missing" -> Text(stringResource(R.string.ace_engine_missing), color = TextDim)
                reason == "not_enough_ram" -> Text(stringResource(R.string.ace_low_ram), color = ErrorRed)
                reason == null || st.installed -> {
                    Text(stringResource(R.string.ace_ready), color = Gold, modifier = Modifier.testTag("ace_ready"))
                    OutlinedButton(onClick = { askDelete = true }) {
                        Text(stringResource(R.string.ace_delete))
                    }
                }
                st.downloading -> {
                    Text(stringResource(R.string.ace_downloading), color = Gold)
                    LinearProgressIndicator(progress = { (st.bytes.toFloat() / st.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().testTag("ace_progress"), color = Gold)
                    Text(stringResource(R.string.ace_progress, size(st.bytes), size(st.total)), color = TextDim,
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { AceDownloadWorker.cancel(context) }) { Text(stringResource(R.string.ace_pause)) }
                }
                else -> {
                    st.error?.let { Text(stringResource(R.string.ace_error, it), color = ErrorRed, style = MaterialTheme.typography.bodySmall) }
                    if (st.bytes > 0) {
                        LinearProgressIndicator(progress = { (st.bytes.toFloat() / st.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(), color = Gold)
                        Text(stringResource(R.string.ace_progress, size(st.bytes), size(st.total)), color = TextDim,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.ace_wifi), color = TextDim, style = MaterialTheme.typography.bodySmall)
                    GoldButton(stringResource(R.string.ace_download), Modifier.fillMaxWidth().testTag("ace_download")) {
                        AceDownloadWorker.start(context)
                    }
                }
            }
        }
    }
}
