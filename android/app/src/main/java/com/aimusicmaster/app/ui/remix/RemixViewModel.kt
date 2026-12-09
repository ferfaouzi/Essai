package com.aimusicmaster.app.ui.remix

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.aimusicmaster.app.remix.RemixStudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the studio's own player is playing. */
enum class Listen { BEFORE, AFTER, TRACK }

/**
 * Screen state of the remix studio and its own player (Before / After / one track), separate from the app's
 * song player. Switching Before <-> After keeps the position, so the same bar is heard both ways.
 */
class RemixViewModel(app: Application) : AndroidViewModel(app) {
    val player: ExoPlayer = ExoPlayer.Builder(app).build()
    var listen by mutableStateOf(Listen.BEFORE)
    var soloTrack by mutableStateOf<String?>(null)
    var playing by mutableStateOf(false)
    var preparing by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var seekFraction by mutableFloatStateOf(-1f)
    private var loaded: String? = null

    init {
        RemixStudio.init(app)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        })
        viewModelScope.launch {
            while (isActive) {
                positionMs = player.currentPosition
                durationMs = player.duration.coerceAtLeast(0)
                delay(250)
            }
        }
        // a change of the mix invalidates what "After" plays
        viewModelScope.launch {
            var lastVersion = RemixStudio.state.value.version
            RemixStudio.state.collect { s ->
                if (s.version != lastVersion) {
                    lastVersion = s.version
                    if (listen != Listen.BEFORE && loaded != null) { val wasPlaying = player.isPlaying; loaded = null; if (wasPlaying) play(listen, soloTrack) else player.stop() }
                }
            }
        }
    }

    private suspend fun fileFor(which: Listen, track: String?): File? = withContext(Dispatchers.IO) {
        val p = RemixStudio.state.value.project ?: return@withContext null
        when (which) {
            Listen.BEFORE -> p.original
            Listen.AFTER -> RemixStudio.preview(getApplication())
            Listen.TRACK -> {
                val t = p.tracks[track] ?: return@withContext null
                val r = t.replacement
                if (r != null && p.altFile(t.name, r).exists()) p.altFile(t.name, r) else p.stem(t.name)
            }
        }
    }

    /** Plays [which]; switching between Before and After continues at the same moment. */
    fun play(which: Listen, track: String? = null) {
        viewModelScope.launch {
            val keepPos = if (loaded != null && which != Listen.TRACK && listen != Listen.TRACK) player.currentPosition else 0L
            preparing = true
            val f = try { fileFor(which, track) } catch (e: Exception) { null }
            preparing = false
            if (f == null || !f.exists()) return@launch
            listen = which; soloTrack = track
            val key = f.absolutePath + f.lastModified()
            if (key != loaded) {
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(f)), keepPos)
                player.prepare()
                loaded = key
            }
            player.play()
        }
    }

    fun toggle() {
        if (player.isPlaying) player.pause() else if (loaded != null) player.play() else play(listen, soloTrack)
    }

    fun seek(fraction: Float) {
        if (durationMs > 0) player.seekTo((fraction * durationMs).toLong())
    }

    fun stop() {
        player.stop(); loaded = null
    }

    override fun onCleared() {
        player.release()
    }
}
