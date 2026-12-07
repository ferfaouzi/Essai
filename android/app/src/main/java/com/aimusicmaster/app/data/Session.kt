package com.aimusicmaster.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aimusicmaster.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

private val Context.dataStore by preferencesDataStore(name = "session")

/** Holds the user's session token and server address. Only the user's own JWT is stored on the device. */
class SessionStore(private val context: Context) {
    private val keyToken = stringPreferencesKey("token")
    private val keyServer = stringPreferencesKey("server_url")
    private val keyEmail = stringPreferencesKey("email")

    private val _token = MutableStateFlow<String?>(null)
    val token: StateFlow<String?> = _token
    private val _serverUrl = MutableStateFlow(BuildConfig.DEFAULT_SERVER_URL)
    val serverUrl: StateFlow<String> = _serverUrl
    private val _email = MutableStateFlow("")
    val email: StateFlow<String> = _email
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded

    suspend fun load() {
        val prefs = context.dataStore.data.first()
        _token.value = prefs[keyToken]
        _serverUrl.value = prefs[keyServer] ?: BuildConfig.DEFAULT_SERVER_URL
        _email.value = prefs[keyEmail] ?: ""
        _loaded.value = true
    }

    suspend fun saveLogin(token: String, email: String) {
        context.dataStore.edit { it[keyToken] = token; it[keyEmail] = email }
        _token.value = token
        _email.value = email
    }

    suspend fun logout() {
        context.dataStore.edit { it.remove(keyToken) }
        _token.value = null
    }

    suspend fun setServerUrl(url: String) {
        val clean = normalizeUrl(url)
        context.dataStore.edit { it[keyServer] = clean }
        _serverUrl.value = clean
    }

    companion object {
        fun normalizeUrl(url: String): String {
            var u = url.trim().trimEnd('/')
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            return u
        }
    }
}
