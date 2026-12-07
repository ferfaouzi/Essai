package com.aimusicmaster.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.local.LocalEndpoints
import com.aimusicmaster.app.local.SecureKeys
import com.aimusicmaster.app.ui.components.GoldButton
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException

/** Standalone mode: the user's own API keys, stored encrypted by SecureKeys. */
@Composable
fun StandaloneKeysCard() {
    val app = App.instance
    val keys = app.local.keys
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var anthropic by remember { mutableStateOf("") }
    var eleven by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val hintA = remember(version) { keys.hint(SecureKeys.ANTHROPIC) }
    val hintE = remember(version) { keys.hint(SecureKeys.ELEVENLABS) }

    PremiumCard {
        SectionTitle(stringResource(R.string.standalone_mode))
        Text(stringResource(R.string.mode_local), color = TextDim, style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.standalone_explainer), color = TextDim, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(anthropic, { anthropic = it.trim() }, label = { Text(stringResource(R.string.anthropic_key)) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = { hintA?.let { Text(stringResource(R.string.key_saved_hint, it)) } },
            modifier = Modifier.fillMaxWidth().testTag("anthropic_key"))
        OutlinedTextField(eleven, { eleven = it.trim() }, label = { Text(stringResource(R.string.elevenlabs_key)) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = { hintE?.let { Text(stringResource(R.string.key_saved_hint, it)) } },
            modifier = Modifier.fillMaxWidth().testTag("elevenlabs_key"))
        GoldButton(text = stringResource(R.string.save_keys), enabled = anthropic.isNotEmpty() || eleven.isNotEmpty(), loading = busy) {
            scope.launch {
                withContext(Dispatchers.IO) {
                    if (anthropic.isNotEmpty()) keys.put(SecureKeys.ANTHROPIC, anthropic)
                    if (eleven.isNotEmpty()) keys.put(SecureKeys.ELEVENLABS, eleven)
                }
                anthropic = ""; eleven = ""; version++
                status = app.getString(R.string.keys_saved)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val a = withContext(Dispatchers.IO) { testAnthropic(keys.get(SecureKeys.ANTHROPIC)) }
                    val e = withContext(Dispatchers.IO) { testElevenLabs(keys.get(SecureKeys.ELEVENLABS)) }
                    status = listOf("Claude" to a, "ElevenLabs" to e).joinToString("\n") { (n, r) ->
                        app.getString(when (r) {
                            KeyTest.OK -> R.string.key_ok
                            KeyTest.BAD -> R.string.key_bad
                            KeyTest.MISSING -> R.string.key_missing
                            KeyTest.UNREACHABLE -> R.string.key_unreachable
                        }, n)
                    }
                    busy = false
                }
            }) { Text(stringResource(R.string.test_keys)) }
            TextButton(onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { keys.put(SecureKeys.ANTHROPIC, ""); keys.put(SecureKeys.ELEVENLABS, "") }
                    version++; status = null
                }
            }) { Text(stringResource(R.string.remove_keys)) }
        }
        status?.let { Text(it, color = TextDim, style = MaterialTheme.typography.bodySmall) }
    }
}

enum class KeyTest { OK, BAD, MISSING, UNREACHABLE }

private fun check(req: Request, okOnRestricted: Boolean = false): KeyTest = try {
    App.instance.client.http.newCall(req).execute().use { r ->
        when {
            r.isSuccessful -> KeyTest.OK
            // a scoped ElevenLabs key without the "user" permission is still a valid key
            okOnRestricted && r.code == 401 && (r.body?.string() ?: "").contains("missing_permissions") -> KeyTest.OK
            r.code == 401 || r.code == 403 -> KeyTest.BAD
            else -> KeyTest.UNREACHABLE
        }
    }
} catch (e: IOException) {
    KeyTest.UNREACHABLE
}

fun testAnthropic(key: String?): KeyTest = if (key == null) KeyTest.MISSING else check(
    Request.Builder().url(LocalEndpoints.anthropic + "/v1/models?limit=1")
        .header("x-api-key", key).header("anthropic-version", "2023-06-01").build()
)

fun testElevenLabs(key: String?): KeyTest = if (key == null) KeyTest.MISSING else check(
    Request.Builder().url(LocalEndpoints.elevenlabs + "/v1/user").header("xi-api-key", key).build(), okOnRestricted = true,
)
