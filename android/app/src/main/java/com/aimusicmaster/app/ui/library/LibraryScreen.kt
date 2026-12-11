package com.aimusicmaster.app.ui.library

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.SongDto
import com.aimusicmaster.app.library.SongLibrary
import com.aimusicmaster.app.library.core.LibraryQuery
import com.aimusicmaster.app.player.PlayerConnection
import com.aimusicmaster.app.player.PlayerState
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.SongCard
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LibraryViewModel : ViewModel() {
    private val repo = App.instance.repo
    var songs by mutableStateOf<List<SongDto>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var filter by mutableStateOf(LibraryQuery.Filter())
    var bytes by mutableStateOf(0L)
        private set
    /** Restore: progress (done, total) while it runs, then the result line. */
    var restoreProgress by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var restoreResult by mutableStateOf<SongLibrary.RestoreResult?>(null)
    var restoreFailed by mutableStateOf(false)

    fun load() {
        loading = true
        viewModelScope.launch {
            // all songs: favourites, sources and styles are filtered on the phone
            repo.songs(false).onSuccess { songs = it; error = null }
                .onFailure { error = (it as? ApiException)?.code ?: "unknown" }
            if (repo.isLocal) bytes = withContext(Dispatchers.IO) { runCatching { SongLibrary.bytesUsed() }.getOrDefault(0L) }
            loading = false
        }
    }

    fun restore(uri: Uri) {
        restoreResult = null; restoreFailed = false
        restoreProgress = 0 to 0
        viewModelScope.launch {
            val ctx = App.instance
            try {
                restoreResult = withContext(Dispatchers.IO) {
                    SongLibrary.restore(ctx, uri) { d, t -> viewModelScope.launch(Dispatchers.Main) { restoreProgress = d to t } }
                }
            } catch (e: Exception) {
                restoreFailed = true
            }
            restoreProgress = null
            load()
        }
    }

    fun visible(): List<SongDto> = LibraryQuery.apply(songs, filter)
}

/** Opens the folder picker on Documents/AI Music Master/Bibliothèque when the phone allows it. */
private fun backupFolderHint(): Uri? = try {
    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/" + SongLibrary.BACKUP_DIR)
} catch (e: Exception) { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(player: PlayerConnection, playerState: PlayerState, onOpen: (String) -> Unit) {
    val vm: LibraryViewModel = viewModel()
    val repo = App.instance.repo
    val version by repo.libraryVersion.collectAsState()
    LaunchedEffect(version) { vm.load() }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::restore) }
    val f = vm.filter
    val lang = LocalConfiguration.current.locales[0].language

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.tab_library), style = MaterialTheme.typography.headlineMedium, color = Gold)
                    Text(if (repo.isLocal) ltr("count", vm.songs.size, formatBytes(vm.bytes)) else stringResource(R.string.songs_count, vm.songs.size),
                        color = TextDim, modifier = Modifier.testTag("library_count"))
                }
                if (repo.isLocal) {
                    IconButton(onClick = { pickFolder.launch(backupFolderHint()) }, enabled = vm.restoreProgress == null) {
                        Icon(Icons.Filled.Restore, ltr("restore"), tint = Gold)
                    }
                }
                var sortOpen by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { sortOpen = true }) { Icon(Icons.AutoMirrored.Filled.Sort, ltr("sort"), tint = Gold) }
                    DropdownMenu(sortOpen, { sortOpen = false }) {
                        LibraryQuery.Sort.entries.forEach { s ->
                            DropdownMenuItem(text = { Text(ltr("sort_${s.name}"), color = if (s == f.sort) Gold else MaterialTheme.colorScheme.onSurface) },
                                onClick = { vm.filter = f.copy(sort = s); sortOpen = false })
                        }
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ErrorBanner(vm.error) { vm.error = null }
            vm.restoreProgress?.let { (d, t) -> Text(ltr("restoring", d, t), color = Gold, modifier = Modifier.padding(top = 6.dp)) }
            vm.restoreResult?.let { r -> Text(ltr("restored", r.added, r.skipped, r.failed), color = Gold, modifier = Modifier.padding(top = 6.dp)) }
            if (vm.restoreFailed) Text(ltr("restore_failed"), color = MaterialTheme.colorScheme.error)
            OutlinedTextField(f.query, { vm.filter = f.copy(query = it) }, placeholder = { Text(stringResource(R.string.search)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            val present = vm.songs.map(LibraryQuery::sourceOf).toSet()
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !f.favoritesOnly && f.source == null, onClick = { vm.filter = f.copy(favoritesOnly = false, source = null) },
                    label = { Text(ltr("all")) })
                FilterChip(selected = f.favoritesOnly, onClick = { vm.filter = f.copy(favoritesOnly = !f.favoritesOnly) }, label = { Text(ltr("favorites")) })
                LibraryQuery.SOURCES.filter { it in present }.forEach { src ->
                    FilterChip(selected = f.source == src, onClick = { vm.filter = f.copy(source = if (f.source == src) null else src) },
                        label = { Text(ltr("src_$src")) })
                }
            }
            val styles = LibraryQuery.styles(vm.songs)
            if (styles.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    styles.forEach { st ->
                        FilterChip(selected = f.style == st, onClick = { vm.filter = f.copy(style = if (f.style == st) null else st) }, label = { Text(st) })
                    }
                }
            }
        }
        PullToRefreshBox(isRefreshing = vm.loading, onRefresh = { vm.load() }, modifier = Modifier.weight(1f)) {
            val list = vm.visible()
            if (list.isEmpty() && !vm.loading) {
                Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (vm.songs.isEmpty()) ltr("empty") else ltr("empty_filter"), color = TextDim, modifier = Modifier.testTag("library_empty"))
                    if (vm.songs.isEmpty() && repo.isLocal) {
                        Text(ltr("restore_help"), color = TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 16.dp))
                        OutlinedButton(onClick = { pickFolder.launch(backupFolderHint()) }, enabled = vm.restoreProgress == null,
                            modifier = Modifier.padding(top = 12.dp)) {
                            Icon(Icons.Filled.Restore, null, tint = Gold); Text("  " + ltr("restore"))
                        }
                    }
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    items(list, key = { it.id }) { song ->
                        val meta = listOf(shortDate(song.createdAt), LibraryQuery.format(song), LibraryText.get(lang, "src_" + LibraryQuery.sourceOf(song)))
                            .filter { it.isNotEmpty() }.joinToString(" · ")
                        SongCard(
                            song = song,
                            isPlaying = playerState.song?.id == song.id && playerState.isPlaying,
                            onOpen = { onOpen(song.id) },
                            onPlay = { player.toggle(song) },
                            meta = meta,
                            modifier = Modifier.testTag("library_song"),
                        )
                    }
                }
            }
            if (vm.loading && vm.songs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Gold) }
            }
        }
    }
}
