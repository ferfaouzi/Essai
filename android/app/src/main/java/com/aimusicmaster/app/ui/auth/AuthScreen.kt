package com.aimusicmaster.app.ui.auth

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.ui.components.AnimatedWaves
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.GoldButton
import com.aimusicmaster.app.ui.components.uiLang
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

fun setAppLanguage(tag: String) {
    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
}

@Composable
fun LanguageChips() {
    val current = uiLang()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("ar" to "العربية", "fr" to "Français", "en" to "English").forEach { (tag, label) ->
            FilterChip(selected = current == tag, onClick = { setAppLanguage(tag) }, label = { Text(label) })
        }
    }
}

@Composable
fun AuthScreen(onLoggedIn: () -> Unit) {
    val app = App.instance
    // Main dispatcher: navigation and the media controller must be called on the main thread.
    val scope = rememberCoroutineScope { Dispatchers.Main }
    val lang = uiLang()
    val serverUrl by app.session.serverUrl.collectAsState()
    var register by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf(app.session.email.value) }
    var password by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var server by rememberSaveable { mutableStateOf(serverUrl) }
    var showServer by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var serverStatus by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxSize().background(HeroGradient).verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        AnimatedWaves(active = true, height = 72.dp)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge, color = Gold)
        Text(stringResource(R.string.tagline), color = TextDim, textAlign = TextAlign.Center)
        LanguageChips()
        ErrorBanner(error) { error = null }

        if (register) {
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.display_name)) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        OutlinedTextField(email, { email = it }, label = { Text(stringResource(R.string.email)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.password)) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = { if (register) Text(stringResource(R.string.password_hint)) },
            modifier = Modifier.fillMaxWidth())

        GoldButton(
            text = stringResource(if (register) R.string.create_account else R.string.login),
            enabled = email.contains("@") && password.length >= (if (register) 8 else 1),
            loading = loading,
        ) {
            loading = true
            scope.launch {
                app.session.setServerUrl(server)
                val r = if (register) app.repo.register(email, password, name, lang) else app.repo.login(email, password)
                loading = false
                r.onSuccess { onLoggedIn() }.onFailure { error = (it as? ApiException)?.code ?: "unknown" }
            }
        }
        TextButton(onClick = { register = !register; error = null }) {
            Text(stringResource(if (register) R.string.have_account else R.string.no_account))
        }

        OutlinedButton(onClick = { scope.launch { app.session.enterLocalMode(); onLoggedIn() } }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.use_standalone), textAlign = TextAlign.Center)
        }
        Text(stringResource(R.string.standalone_explainer), color = TextDim, style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center)

        TextButton(onClick = { showServer = !showServer }) { Text(stringResource(R.string.server_settings)) }
        if (showServer) {
            OutlinedTextField(server, { server = it }, label = { Text(stringResource(R.string.server_url)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            TextButton(onClick = {
                scope.launch {
                    app.session.setServerUrl(server)
                    serverStatus = null
                    app.repo.health().onSuccess {
                        serverStatus = app.getString(R.string.server_ok, it.musicProvider,
                            app.getString(if (it.lyricsEngineConfigured) R.string.yes else R.string.no),
                            app.getString(if (it.musicEngineConfigured) R.string.yes else R.string.no))
                    }.onFailure { error = (it as? ApiException)?.code ?: "network" }
                }
            }) { Text(stringResource(R.string.test_connection)) }
            serverStatus?.let { Text(it, color = TextDim, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
