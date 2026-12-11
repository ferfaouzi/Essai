package com.aimusicmaster.app.ui.settings

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.library.DataManager
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.library.LibraryText
import com.aimusicmaster.app.ui.library.ltr
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Settings: real space used on the phone, cache cleaning (with confirmation), full backup and restore. */
@Composable
fun StorageCard() {
    val context = LocalContext.current
    val lang = LocalConfiguration.current.locales[0].language
    val scope = rememberCoroutineScope()
    val version by App.instance.repo.libraryVersion.collectAsState()
    var usage by remember { mutableStateOf<DataManager.Usage?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var askClear by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(version, refresh) { usage = withContext(Dispatchers.IO) { DataManager.usage(context) } }
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)

    val makeBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            working = 0f
            message = try {
                val n = withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        DataManager.backup(context, out) { f -> scope.launch { working = f } }
                    } ?: throw java.io.IOException("no_output")
                }
                LibraryText.get(lang, "backup_done", n)
            } catch (e: Exception) { LibraryText.get(lang, "backup_failed", e.message ?: e.javaClass.simpleName) }
            working = null
        }
    }
    val restoreBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            working = -1f
            message = try {
                val r = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { DataManager.restore(context, it) } ?: throw java.io.IOException("no_input")
                }
                LibraryText.get(lang, "restore_done", r.added, r.skipped, r.voices)
            } catch (e: Exception) { LibraryText.get(lang, "backup_failed", e.message ?: e.javaClass.simpleName) }
            working = null
            refresh++
        }
    }

    PremiumCard {
        SectionTitle(ltr("storage"))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val u = usage
            if (u != null) {
                listOf("st_songs" to u.songs, "st_engine" to u.singingEngine, "st_singer" to u.singerProject, "st_remix" to u.remixProject,
                    "st_voices" to u.voices, "st_cache" to u.cache).forEach { (k, b) ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(ltr(k), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(size(b), color = Gold, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text(ltr("st_total", size(u.total), size(u.freeOnPhone)), color = TextDim, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("storage_total"))
            }
            OutlinedButton(onClick = { askClear = true }, enabled = working == null, modifier = Modifier.testTag("clear_cache")) { Text(ltr("clear_cache")) }

            SectionTitle(ltr("backup_title"))
            Text(ltr("backup_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { makeBackup.launch("AI Music Master - sauvegarde ${LocalDate.now()}.zip") }, enabled = working == null,
                modifier = Modifier.fillMaxWidth()) { Text(ltr("backup_make")) }
            OutlinedButton(onClick = { restoreBackup.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed")) },
                enabled = working == null, modifier = Modifier.fillMaxWidth()) { Text(ltr("backup_restore")) }
            working?.let { w ->
                if (w >= 0f) {
                    LinearProgressIndicator(progress = { w }, modifier = Modifier.fillMaxWidth(), color = Gold)
                    Text(ltr("backup_running", (w * 100).toInt()), color = TextDim, style = MaterialTheme.typography.bodySmall)
                } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Gold)
            }
            message?.let { Text(it, color = Gold, style = MaterialTheme.typography.bodySmall) }
            Text(ltr("exports_where"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (askClear) {
        AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text(ltr("clear_cache_q")) },
            text = { Text(ltr("clear_cache_text")) },
            confirmButton = {
                TextButton(onClick = {
                    askClear = false
                    scope.launch {
                        val freed = withContext(Dispatchers.IO) { DataManager.clearCache(context) }
                        message = if (freed < 0) LibraryText.get(lang, "cache_busy") else LibraryText.get(lang, "cache_cleared", size(freed))
                        refresh++
                    }
                }) { Text(ltr("clear_cache")) }
            },
            dismissButton = { TextButton(onClick = { askClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
