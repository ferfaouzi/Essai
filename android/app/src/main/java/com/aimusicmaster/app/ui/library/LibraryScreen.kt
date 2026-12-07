package com.aimusicmaster.app.ui.library

import androidx.compose.foundation.background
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.SongDto
import com.aimusicmaster.app.player.PlayerConnection
import com.aimusicmaster.app.player.PlayerState
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.SongCard
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.launch

class LibraryViewModel : ViewModel() {
    private val repo = App.instance.repo
    var songs by mutableStateOf<List<SongDto>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var favoritesOnly by mutableStateOf(false)
    var query by mutableStateOf("")

    fun load() {
        loading = true
        viewModelScope.launch {
            repo.songs(favoritesOnly).onSuccess { songs = it; error = null }
                .onFailure { error = (it as? ApiException)?.code ?: "unknown" }
            loading = false
        }
    }

    fun visible(): List<SongDto> = if (query.isBlank()) songs else songs.filter {
        it.title.contains(query, ignoreCase = true) || it.style.contains(query, ignoreCase = true) || it.lyrics.contains(query, ignoreCase = true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(player: PlayerConnection, playerState: PlayerState, onOpen: (String) -> Unit) {
    val vm: LibraryViewModel = viewModel()
    val version by App.instance.repo.libraryVersion.collectAsState()
    LaunchedEffect(version, vm.favoritesOnly) { vm.load() }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding().padding(20.dp)) {
            Text(stringResource(R.string.tab_library), style = MaterialTheme.typography.headlineMedium, color = Gold)
            Text(stringResource(R.string.songs_count, vm.songs.size), color = TextDim)
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ErrorBanner(vm.error) { vm.error = null }
            OutlinedTextField(vm.query, { vm.query = it }, placeholder = { Text(stringResource(R.string.search)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !vm.favoritesOnly, onClick = { vm.favoritesOnly = false }, label = { Text(stringResource(R.string.all)) })
                FilterChip(selected = vm.favoritesOnly, onClick = { vm.favoritesOnly = true }, label = { Text(stringResource(R.string.favorites)) })
            }
        }
        PullToRefreshBox(isRefreshing = vm.loading, onRefresh = { vm.load() }, modifier = Modifier.weight(1f)) {
            val list = vm.visible()
            if (list.isEmpty() && !vm.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.library_empty), color = TextDim, modifier = Modifier.padding(32.dp))
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    items(list, key = { it.id }) { song ->
                        SongCard(
                            song = song,
                            isPlaying = playerState.song?.id == song.id && playerState.isPlaying,
                            onOpen = { onOpen(song.id) },
                            onPlay = { player.toggle(song) },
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
