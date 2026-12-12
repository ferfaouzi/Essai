package com.aimusicmaster.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.player.PlayerConnection
import com.aimusicmaster.app.ui.assistant.AssistantScreen
import com.aimusicmaster.app.ui.auth.AuthScreen
import com.aimusicmaster.app.ui.components.CoverImage
import com.aimusicmaster.app.ui.components.safeFraction
import com.aimusicmaster.app.ui.library.LibraryScreen
import com.aimusicmaster.app.ui.library.SongScreen
import com.aimusicmaster.app.ui.remix.RemixScreen
import com.aimusicmaster.app.ui.rhythm.RhythmScreen
import com.aimusicmaster.app.ui.settings.SettingsScreen
import com.aimusicmaster.app.ui.studio.StudioScreen
import com.aimusicmaster.app.ui.theme.Black
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Purple
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object Routes {
    const val AUTH = "auth"
    const val STUDIO = "studio"
    const val RHYTHM = "rhythm"
    const val REMIX = "remix"
    const val ASSISTANT = "assistant"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val SONG = "song/{id}"
    fun song(id: String) = "song/$id"
    const val DAW = "daw/{id}"
    fun daw(id: String) = "daw/$id"
}

private data class Tab(val route: String, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.STUDIO, R.string.tab_studio, Icons.Filled.MusicNote),
    Tab(Routes.RHYTHM, R.string.tab_rhythm, Icons.Filled.GraphicEq),
    Tab(Routes.REMIX, R.string.tab_remix, Icons.Filled.Tune),
    Tab(Routes.ASSISTANT, R.string.tab_assistant, Icons.Filled.AutoAwesome),
    Tab(Routes.LIBRARY, R.string.tab_library, Icons.Filled.LibraryMusic),
    Tab(Routes.SETTINGS, R.string.tab_settings, Icons.Filled.Settings),
)

@Composable
fun AppRoot(player: PlayerConnection, openSongRequest: String?, onOpenSongHandled: () -> Unit) {
    val app = App.instance
    val token by app.session.token.collectAsState()
    val online by app.network.online.collectAsState()
    val nav = rememberNavController()
    val tracker: GenerationTracker = viewModel()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val playerState by player.state.collectAsState()
    val startRoute = androidx.compose.runtime.remember { if (token == null) Routes.AUTH else Routes.STUDIO }

    LaunchedEffect(Unit) {
        app.repo.unauthorized.collect { app.session.logout() }
    }
    LaunchedEffect(token) {
        if (token == null && route != null && route != Routes.AUTH) {
            withContext(Dispatchers.Main) { nav.navigate(Routes.AUTH) { popUpTo(0) } }
        }
        if (token != null) {
            app.repo.loadCatalog()
            tracker.refreshActive()
        }
    }
    LaunchedEffect(openSongRequest, token) {
        if (openSongRequest != null && token != null) {
            withContext(Dispatchers.Main) { nav.navigate(Routes.song(openSongRequest)) }
            onOpenSongHandled()
        }
    }

    Scaffold(
        containerColor = Black,
        bottomBar = {
            if (route != null && route != Routes.AUTH && route != Routes.DAW) {
                Column {
                    MiniPlayer(player)
                    if (route != Routes.SONG) BottomBar(nav, route)
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            AnimatedVisibility(!online && !com.aimusicmaster.app.BuildConfig.OFFLINE, enter = fadeIn(), exit = fadeOut()) {
                Text(
                    stringResource(R.string.offline_banner),
                    modifier = Modifier.fillMaxWidth().background(Color(0xFF7F1D1D)).statusBarsPadding().padding(8.dp),
                    color = Color.White, style = MaterialTheme.typography.bodySmall,
                )
            }
            NavHost(
                navController = nav,
                startDestination = startRoute,
                modifier = Modifier.weight(1f),
            ) {
                composable(Routes.AUTH) {
                    AuthScreen(onLoggedIn = { nav.navigate(Routes.STUDIO) { popUpTo(0) } })
                }
                composable(Routes.STUDIO) {
                    StudioScreen(tracker, onOpenSong = { nav.navigate(Routes.song(it)) })
                }
                composable(Routes.RHYTHM) {
                    RhythmScreen(tracker, onOpenSong = { nav.navigate(Routes.song(it)) })
                }
                composable(Routes.REMIX) {
                    com.aimusicmaster.app.ui.singer.StudioTabs(onOpenDaw = { id -> nav.navigate(Routes.daw(id)) })
                }
                composable(Routes.ASSISTANT) {
                    AssistantScreen(onGenerate = {
                        nav.navigate(Routes.STUDIO) {
                            popUpTo(nav.graph.findStartDestination().id) { saveState = false }
                            launchSingleTop = true
                        }
                    })
                }
                composable(Routes.LIBRARY) {
                    LibraryScreen(player, playerState, onOpen = { nav.navigate(Routes.song(it)) })
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(onLoggedOut = { player.stop() })
                }
                composable(Routes.DAW, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                    com.aimusicmaster.app.ui.daw.DawEditor(projectId = entry.arguments?.getString("id") ?: "", onBack = { nav.popBackStack() })
                }
                composable(Routes.SONG, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                    SongScreen(
                        songId = entry.arguments?.getString("id") ?: "",
                        player = player,
                        playerState = playerState,
                        tracker = tracker,
                        onBack = { nav.popBackStack() },
                        onOpenSong = { nav.navigate(Routes.song(it)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomBar(nav: NavHostController, route: String?) {
    NavigationBar(containerColor = Surface1) {
        tabs.forEach { tab ->
            NavigationBarItem(
                selected = route == tab.route,
                onClick = {
                    nav.navigate(tab.route) {
                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(stringResource(tab.label), maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Gold, selectedTextColor = Gold, indicatorColor = Purple.copy(alpha = 0.25f),
                    unselectedIconColor = TextDim, unselectedTextColor = TextDim,
                ),
            )
        }
    }
}

@Composable
private fun MiniPlayer(player: PlayerConnection) {
    val state by player.state.collectAsState()
    val song = state.song ?: return
    Column(Modifier.fillMaxWidth().background(Surface2)) {
        if (state.durationMs > 0) {
            LinearProgressIndicator(
                progress = { safeFraction(state.positionMs.toFloat() / state.durationMs) },
                modifier = Modifier.fillMaxWidth().height(2.dp), color = Gold, trackColor = Surface2,
            )
        }
        Row(Modifier.fillMaxWidth().clickable { player.toggle(song) }.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CoverImage(song.coverUrl, Modifier.size(40.dp), corner = 8.dp)
            Spacer(Modifier.width(10.dp))
            Text(song.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { player.toggle(song) }) {
                Icon(if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (state.isPlaying) R.string.pause else R.string.play), tint = Gold)
            }
        }
    }
}
