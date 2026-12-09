package com.aimusicmaster.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.aimusicmaster.app.crash.CrashReporter
import com.aimusicmaster.app.data.ApiClient
import com.aimusicmaster.app.data.NetworkMonitor
import com.aimusicmaster.app.data.Repository
import com.aimusicmaster.app.data.SessionStore
import com.aimusicmaster.app.local.LocalEngine
import com.aimusicmaster.app.local.LocalMusicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class App : Application(), ImageLoaderFactory {
    lateinit var session: SessionStore
        private set
    lateinit var client: ApiClient
        private set
    lateinit var repo: Repository
        private set
    lateinit var network: NetworkMonitor
        private set
    /** Standalone mode engine ("the server inside the app"), created on first use. */
    val local: LocalEngine by lazy { LocalEngine(this, client.http) }
    private val localApi: LocalMusicApi by lazy { LocalMusicApi(this, local) }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        instance = this
        CrashReporter.install(this)
        session = SessionStore(this)
        // Session must be ready before the first screen decides between login and studio (tiny file, fast).
        runBlocking { session.load() }
        client = ApiClient(session) { localApi }
        repo = Repository(client, session)
        network = NetworkMonitor(this)
        createChannels()
        appScope.launch { if (!session.isLocal) CrashReporter.uploadPending(this@App, repo) }
        // songs interrupted by a reboot or a closed app pick up where they stopped
        appScope.launch { if (session.isLocal) runCatching { local.resumeInterrupted() } }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_JOBS, getString(R.string.channel_generation), NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOADS, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { client.http }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("covers")).maxSizeBytes(64L * 1024 * 1024).build() }
        .crossfade(true)
        .build()

    companion object {
        const val CHANNEL_JOBS = "generation"
        const val CHANNEL_DOWNLOADS = "downloads"
        lateinit var instance: App
            private set
    }
}
