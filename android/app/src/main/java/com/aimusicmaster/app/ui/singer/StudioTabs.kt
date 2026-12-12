package com.aimusicmaster.app.ui.singer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.ui.remix.RemixScreen
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface1

/** The "AI Studio" tab: the multitrack studio, the AI Singer, the Remix studio and the scale & melody editor. */
@Composable
fun StudioTabs(onOpenDaw: (String) -> Unit = {}) {
    var tab by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = tab, containerColor = Surface1, contentColor = Gold, edgePadding = 0.dp, modifier = Modifier.statusBarsPadding()) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(com.aimusicmaster.app.ui.daw.tr("tab_multitrack")) },
                modifier = Modifier.testTag("tab_multitrack"))
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(tr("tab")) }, modifier = Modifier.testTag("tab_singer"))
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(tr("tab_remix")) }, modifier = Modifier.testTag("tab_remix_studio"))
            Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text(com.aimusicmaster.app.ui.music.mt("tab_music")) },
                modifier = Modifier.testTag("tab_music"))
        }
        Column(Modifier.consumeWindowInsets(WindowInsets.statusBars)) {
            when (tab) {
                0 -> com.aimusicmaster.app.ui.daw.DawProjects(onOpen = onOpenDaw)
                1 -> SingerScreen(onOpenRemix = { tab = 2 })
                2 -> RemixScreen()
                else -> com.aimusicmaster.app.ui.music.MusicScreen(onOpenDaw = onOpenDaw)
            }
        }
    }
}
