package com.aimusicmaster.app.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.aimusicmaster.app.data.SongDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerState(
    val song: SongDto? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val error: String? = null,
)

/** UI-side handle on the PlaybackService. One instance per Activity. */
class PlayerConnection(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null
    private var ticker: Job? = null
    private val songs = mutableMapOf<String, SongDto>()
    private var pending: SongDto? = null
    private var connecting = false

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish()
        override fun onPlayerError(error: PlaybackException) {
            _state.value = _state.value.copy(error = error.errorCodeName, isPlaying = false)
        }
    }

    fun connect() {
        if (controller != null || connecting) return
        connecting = true
        scope.launch {
            try {
                val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                val c = MediaController.Builder(context, token).buildAsync().await()
                c.addListener(listener)
                controller = c
                connecting = false
                publish()
                pending?.let { pending = null; play(it) }
                ticker = scope.launch {
                    while (isActive) {
                        if (controller?.isPlaying == true) publish()
                        delay(250)
                    }
                }
            } catch (e: Exception) {
                connecting = false
                _state.value = _state.value.copy(error = "player_unavailable")
            }
        }
    }

    fun release() {
        ticker?.cancel()
        controller?.removeListener(listener)
        controller?.release()
        controller = null
    }

    private fun publish() {
        val c = controller ?: return
        val id = c.currentMediaItem?.mediaId
        _state.value = PlayerState(
            song = id?.let { songs[it] } ?: _state.value.song?.takeIf { it.id == id },
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.takeIf { it > 0 } ?: (id?.let { songs[it]?.durationMs } ?: 0),
            error = _state.value.error.takeIf { c.playerError != null },
        )
    }

    fun play(song: SongDto) {
        val c = controller ?: run { pending = song; connect(); return }
        songs[song.id] = song
        if (c.currentMediaItem?.mediaId == song.id) {
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
            c.play()
            return
        }
        val item = MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(song.audioUrl)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist("AI Music Master")
                    .setArtworkUri(Uri.parse(song.coverUrl))
                    .build()
            )
            .build()
        _state.value = _state.value.copy(song = song, error = null)
        c.setMediaItem(item)
        c.prepare()
        c.play()
    }

    fun toggle(song: SongDto) {
        val c = controller ?: return
        if (c.currentMediaItem?.mediaId == song.id && c.isPlaying) c.pause() else play(song)
    }

    fun pause() { controller?.pause() }

    fun seekTo(fraction: Float) {
        val c = controller ?: return
        val d = c.duration.takeIf { it > 0 } ?: return
        c.seekTo((d * fraction.coerceIn(0f, 1f)).toLong())
        publish()
    }

    fun stop() {
        controller?.stop()
        controller?.clearMediaItems()
        _state.value = PlayerState()
    }

    fun forget(songId: String) {
        if (_state.value.song?.id == songId) stop()
        songs.remove(songId)
    }
}
