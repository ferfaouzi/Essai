package com.aimusicmaster.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.App
import com.aimusicmaster.app.BuildConfig
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.SessionStore
import com.aimusicmaster.app.ui.auth.LanguageChips
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onLoggedOut: () -> Unit) {
    val app = App.instance
    // Main dispatcher: navigation and the media controller must be called on the main thread.
    val scope = rememberCoroutineScope { Dispatchers.Main }
    val email by app.session.email.collectAsState()
    val serverUrl by app.session.serverUrl.collectAsState()
    val mode by app.session.mode.collectAsState()
    val local = mode == SessionStore.MODE_LOCAL
    var server by remember(serverUrl) { mutableStateOf(serverUrl) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()) {
        Column(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding().padding(20.dp)) {
            Text(stringResource(R.string.tab_settings), style = MaterialTheme.typography.headlineMedium, color = Gold)
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ErrorBanner(error) { error = null }
            PremiumCard {
                SectionTitle(stringResource(R.string.app_language))
                LanguageChips()
            }
            if (BuildConfig.OFFLINE) {
                AceEngineCard()
                OfflineEngineCard()
                StorageCard()
                PremiumCard {
                    SectionTitle(stringResource(R.string.my_data))
                    TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.delete_offline_data), color = ErrorRed) }
                }
            } else if (local) {
                StandaloneKeysCard()
                StorageCard()
                PremiumCard {
                    SectionTitle(stringResource(R.string.account))
                    OutlinedButton(onClick = { scope.launch { app.repo.logout(); onLoggedOut() } }) {
                        Text(stringResource(R.string.switch_to_server))
                    }
                    TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.delete_local_data), color = ErrorRed) }
                }
            } else {
                PremiumCard {
                    SectionTitle(stringResource(R.string.server_settings))
                    OutlinedTextField(server, { server = it }, label = { Text(stringResource(R.string.server_url)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                    if (server.startsWith("http://") && !isLocal(server)) {
                        Text(stringResource(R.string.https_warning), color = ErrorRed, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = {
                        scope.launch {
                            app.session.setServerUrl(server)
                            status = null
                            app.repo.health().onSuccess {
                                status = app.getString(R.string.server_ok, it.musicProvider,
                                    app.getString(if (it.lyricsEngineConfigured) R.string.yes else R.string.no),
                                    app.getString(if (it.musicEngineConfigured) R.string.yes else R.string.no))
                                app.repo.loadCatalog(force = true)
                            }.onFailure { error = (it as? ApiException)?.code ?: "network" }
                        }
                    }) { Text(stringResource(R.string.save_and_test)) }
                    status?.let { Text(it, color = TextDim, style = MaterialTheme.typography.bodySmall) }
                }
                PremiumCard {
                    SectionTitle(stringResource(R.string.standalone_mode))
                    Text(stringResource(R.string.standalone_explainer), color = TextDim, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = {
                        scope.launch {
                            app.repo.logout()
                            app.session.enterLocalMode()
                            app.repo.loadCatalog(force = true)
                            app.repo.libraryChanged()
                        }
                    }) { Text(stringResource(R.string.switch_to_local)) }
                }
                PremiumCard {
                    SectionTitle(stringResource(R.string.account))
                    Text(email, color = TextDim)
                    OutlinedButton(onClick = { scope.launch { app.repo.logout(); onLoggedOut() } }) { Text(stringResource(R.string.logout)) }
                    TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.delete_account), color = ErrorRed) }
                }
            }
            PremiumCard {
                SectionTitle(stringResource(R.string.about))
                Text(stringResource(R.string.version_value, BuildConfig.VERSION_NAME), color = TextDim)
                Text(stringResource(when {
                    BuildConfig.OFFLINE -> R.string.privacy_note_offline
                    local -> R.string.privacy_note_local
                    else -> R.string.privacy_note
                }), color = TextDim, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(if (local) R.string.delete_local_q else R.string.delete_account_q)) },
            text = { Text(stringResource(when {
                BuildConfig.OFFLINE -> R.string.delete_offline_text
                local -> R.string.delete_local_text
                else -> R.string.delete_account_text
            })) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        app.repo.deleteAccount().onSuccess { if (BuildConfig.OFFLINE) app.repo.libraryChanged() else onLoggedOut() }
                            .onFailure { error = (it as? ApiException)?.code ?: "unknown" }
                    }
                }) { Text(stringResource(R.string.delete), color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun isLocal(url: String): Boolean {
    val host = url.removePrefix("http://").substringBefore('/').substringBefore(':')
    return host == "localhost" || host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("127.") ||
        Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
}
