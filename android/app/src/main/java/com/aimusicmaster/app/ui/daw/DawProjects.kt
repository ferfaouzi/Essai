package com.aimusicmaster.app.ui.daw

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.App
import com.aimusicmaster.app.daw.DawSession
import com.aimusicmaster.app.daw.DawStore
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.local.LocalSong
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Purple
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** The multitrack studio's home: new project, import a file or a Library song, and the saved projects. */
@Composable
fun DawProjects(onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var projects by remember { mutableStateOf<List<DawProject>?>(null) }
    LaunchedEffect(refresh) { projects = withContext(Dispatchers.IO) { DawStore.list(ctx) } }
    var naming by remember { mutableStateOf(false) }
    var librarySongs by remember { mutableStateOf<List<LocalSong>?>(null) }
    val defaultName = tr("new_project_name")

    fun createAndOpen(name: String, then: () -> Unit = {}) {
        scope.launch {
            val p = withContext(Dispatchers.IO) { DawStore.create(ctx, name) }
            DawSession.init(ctx); DawSession.open(p.id)
            then()
            onOpen(p.id)
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = DawStore.displayName(ctx, uri).substringBeforeLast('.').take(60)
            createAndOpen(name) { DawSession.import(uri) }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(tr("home_title"), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Gold)
        Text(tr("home_subtitle"), color = TextDim, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        Button(onClick = { naming = true }, modifier = Modifier.fillMaxWidth().testTag("daw_new"),
            colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
            Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text(tr("new_project"))
        }
        OutlinedButton(onClick = { importer.launch(arrayOf("audio/*", "video/mp4", "video/*")) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("daw_import")) {
            Icon(Icons.Filled.FileUpload, null); Spacer(Modifier.width(8.dp)); Text(tr("import_new"))
        }
        OutlinedButton(onClick = {
            scope.launch { librarySongs = withContext(Dispatchers.IO) { App.instance.local.store.songs().filter { File(it.audioFile).exists() } } }
        }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("daw_from_library")) {
            Icon(Icons.Filled.LibraryMusic, null); Spacer(Modifier.width(8.dp)); Text(tr("from_library"))
        }
        Text(tr("formats_hint"), fontSize = 11.sp, color = TextDim, modifier = Modifier.padding(top = 6.dp))

        Text(tr("my_projects"), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
        val list = projects
        when {
            list == null -> Text(tr("loading"), color = TextDim)
            list.isEmpty() -> Text(tr("no_projects"), color = TextDim, modifier = Modifier.testTag("daw_no_projects"))
            else -> for (p in list) ProjectRow(p, onOpen = { onOpen(p.id) }, changed = { refresh++ })
        }
    }

    if (naming) {
        var name by remember { mutableStateOf(defaultName) }
        AlertDialog(onDismissRequest = { naming = false }, title = { Text(tr("new_project")) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, singleLine = true, label = { Text(tr("project_name")) },
                modifier = Modifier.testTag("new_project_name")) },
            confirmButton = { TextButton(onClick = { naming = false; createAndOpen(name.trim().ifEmpty { defaultName }) }, modifier = Modifier.testTag("new_project_ok")) { Text(tr("create")) } },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(tr("cancel")) } })
    }
    librarySongs?.let { songs ->
        AlertDialog(onDismissRequest = { librarySongs = null }, title = { Text(tr("from_library")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (songs.isEmpty()) Text(tr("library_empty"), color = TextDim)
                    for (s in songs) Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable {
                            librarySongs = null
                            createAndOpen(s.title.take(60)) { DawSession.import(Uri.fromFile(File(s.audioFile)), s.title) }
                        }.padding(vertical = 10.dp))
                }
            },
            confirmButton = { TextButton(onClick = { librarySongs = null }) { Text(tr("close")) } })
    }
}

@Composable
private fun ProjectRow(p: DawProject, onOpen: () -> Unit, changed: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val copyWord = tr("copy_suffix")
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(Surface1)
        .clickable { onOpen() }.padding(start = 12.dp, top = 10.dp, bottom = 10.dp).testTag("project_${p.name}"),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row { for (t in p.tracks.take(6)) Box(Modifier.padding(1.dp).width(4.dp).height(26.dp).background(Color(t.color), RoundedCornerShape(2.dp))) }
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr("project_info", p.tracks.size, timeText(p.length).substringBefore('.'),
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(p.updatedAt))),
                    fontSize = 12.sp, color = TextDim)
            }
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.testTag("project_menu_${p.name}")) { Icon(Icons.Filled.MoreVert, tr("more")) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(tr("open")) }, onClick = { menu = false; onOpen() })
                DropdownMenuItem(text = { Text(tr("menu_rename")) }, onClick = { menu = false; renaming = true })
                DropdownMenuItem(text = { Text(tr("duplicate")) }, onClick = {
                    menu = false
                    scope.launch { withContext(Dispatchers.IO) { DawStore.duplicate(ctx, p.id, p.name + copyWord) }; changed() }
                })
                DropdownMenuItem(text = { Text(tr("delete")) }, onClick = { menu = false; deleting = true }, modifier = Modifier.testTag("project_delete"))
            }
        }
    }
    if (renaming) {
        var name by remember { mutableStateOf(p.name) }
        AlertDialog(onDismissRequest = { renaming = false }, title = { Text(tr("menu_rename")) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, singleLine = true) },
            confirmButton = { TextButton(onClick = {
                renaming = false
                scope.launch { withContext(Dispatchers.IO) { DawStore.save(ctx, p.copy(name = name.trim().ifEmpty { p.name })) }; changed() }
            }) { Text(tr("save_name")) } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(tr("cancel")) } })
    }
    if (deleting) {
        AlertDialog(onDismissRequest = { deleting = false }, title = { Text(tr("delete_project_q")) }, text = { Text(tr("delete_project_text")) },
            confirmButton = { TextButton(onClick = {
                deleting = false
                scope.launch { withContext(Dispatchers.IO) { if (DawSession.project?.id == p.id) DawSession.close(); DawStore.delete(ctx, p.id) }; changed() }
            }, modifier = Modifier.testTag("project_delete_ok")) { Text(tr("delete")) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(tr("cancel")) } })
    }
}
