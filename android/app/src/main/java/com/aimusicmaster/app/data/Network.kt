package com.aimusicmaster.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalSerializationApi::class)
val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
    namingStrategy = JsonNamingStrategy.SnakeCase
}

class ApiClient(private val session: SessionStore, private val localApi: () -> MusicApi) {

    /** Shared client: API calls, audio streaming (ExoPlayer), covers (Coil) and downloads. */
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        // lyrics writing can take a while on the server (deep model reasoning)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val req = chain.request()
            val token = session.token.value
            val server = session.serverUrl.value.toHttpUrlOrNull()
            // Only attach the token to our own backend, never to third-party hosts (S3 redirects, etc.).
            val sameHost = server != null && req.url.host == server.host && req.url.port == server.port
            if (token != null && token != SessionStore.LOCAL_TOKEN && sameHost && req.header("Authorization") == null) {
                chain.proceed(req.newBuilder().header("Authorization", "Bearer $token").build())
            } else chain.proceed(req)
        }
        .build()

    @Volatile private var cachedBase: String? = null
    @Volatile private var cachedApi: MusicApi? = null

    val api: MusicApi
        get() {
            if (session.isLocal) return localApi()
            val base = session.serverUrl.value.trimEnd('/') + "/"
            val current = cachedApi
            if (current != null && cachedBase == base) return current
            synchronized(this) {
                val again = cachedApi
                if (again != null && cachedBase == base) return again
                val created = Retrofit.Builder()
                    .baseUrl(base)
                    .client(http)
                    .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
                    .build()
                    .create(MusicApi::class.java)
                cachedApi = created
                cachedBase = base
                return created
            }
        }
}

class NetworkMonitor(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(isOnlineNow())
    val online: StateFlow<Boolean> = _online

    init {
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        try {
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { _online.value = true }
                override fun onLost(network: Network) { _online.value = isOnlineNow() }
                override fun onUnavailable() { _online.value = false }
            })
        } catch (_: Exception) {
            // some OEM builds throw when too many callbacks are registered; keep the initial value
        }
    }

    private fun isOnlineNow(): Boolean {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
