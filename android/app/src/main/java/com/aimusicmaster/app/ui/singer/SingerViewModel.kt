package com.aimusicmaster.app.ui.singer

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
import com.aimusicmaster.app.App
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.singer.MicRecorder
import com.aimusicmaster.app.singer.SingerStudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class SingerListen { BEFORE, AFTER }

/** Screen state of the AI Singer: its own player (A/B, karaoke position), region for Magic Replace, recorders. */
class SingerViewModel(app: Application) : AndroidViewModel(app) {
    val player: ExoPlayer = ExoPlayer.Builder(app).build()
    var listen by mutableStateOf(SingerListen.AFTER)
    var mastered by mutableStateOf(true)
    var playing by mutableStateOf(false)
    var preparing by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var regionStart by mutableFloatStateOf(0f)
    var regionEnd by mutableFloatStateOf(0f)
    var writing by mutableStateOf(false)
    var aiError by mutableStateOf<String?>(null)
    private var loaded: String? = null

    // live recording (own voice for "My voices", or a sung take)
    var recorder: MicRecorder? = null
        private set
    var recSeconds by mutableFloatStateOf(0f)
    var recLevel by mutableFloatStateOf(0f)
    var recordedFile by mutableStateOf<File?>(null)
    private var recJob: Job? = null
    private var takeStartSec = 0.0
    private var recFile: File? = null

    init {
        SingerStudio.init(app)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        })
        viewModelScope.launch {
            while (isActive) {
                positionMs = player.currentPosition
                durationMs = player.duration.coerceAtLeast(0)
                delay(100)
            }
        }
        viewModelScope.launch {
            var last = SingerStudio.state.value.version
            SingerStudio.state.collect { s ->
                if (s.version != last) {
                    last = s.version
                    if (loaded != null) { val was = player.isPlaying; loaded = null; if (was) play(listen) else player.stop() }
                }
            }
        }
    }

    private suspend fun fileFor(which: SingerListen): File? = withContext(Dispatchers.Default) {
        when (which) {
            SingerListen.BEFORE -> SingerStudio.previousMix(getApplication())
            SingerListen.AFTER -> SingerStudio.preview(getApplication(), mastered)
        }
    }

    /** Plays [which]; Before <-> After keeps the position, so the same bar is heard both ways. */
    fun play(which: SingerListen) {
        viewModelScope.launch {
            val keep = if (loaded != null) player.currentPosition else 0L
            preparing = true
            val f = try { fileFor(which) } catch (e: Exception) { null }
            preparing = false
            if (f == null || !f.exists()) return@launch
            listen = which
            val key = f.absolutePath + f.lastModified()
            if (key != loaded) {
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(f)), keep)
                player.prepare()
                loaded = key
            }
            player.play()
        }
    }

    fun toggle() { if (player.isPlaying) player.pause() else if (loaded != null) player.play() else play(listen) }
    fun seekSec(sec: Double) { if (loaded == null) play(listen); player.seekTo((sec * 1000).toLong().coerceAtLeast(0)) }
    fun seek(fraction: Float) { if (durationMs > 0) player.seekTo((fraction * durationMs).toLong()) }
    fun stop() { player.stop(); loaded = null }
    /** Settings changed: the next play rebuilds the preview. */
    fun invalidate() { if (loaded != null) { val was = player.isPlaying; val pos = player.currentPosition; loaded = null; if (was) { play(listen); player.seekTo(pos) } } }

    /** AI lyrics: "write" from an idea, "rewrite" = correct / improve the current text (offline model of the app). */
    fun aiLyrics(action: String, idea: String) {
        if (writing) return
        val doc = SingerStudio.state.value.project?.doc ?: return
        writing = true; aiError = null
        viewModelScope.launch {
            val req = LyricsIn(action = action, idea = idea.ifBlank { doc.title.ifBlank { "song" } }, language = doc.language,
                existingLyrics = if (action == "write") "" else doc.lyrics)
            App.instance.repo.writeLyrics(req)
                .onSuccess { d -> SingerStudio.edit { it.copy(lyrics = d.lyrics, title = it.title.ifBlank { d.title }) } }
                .onFailure { aiError = it.message ?: "ai" }
            writing = false
        }
    }

    /** Microphone to a WAV; [withMusic] plays the current music from the start (sung take). */
    fun startRecording(withMusic: Boolean) {
        val f = File(getApplication<Application>().cacheDir, if (withMusic) "take.wav" else "my-voice.wav")
        f.delete()
        recordedFile = null
        recFile = f
        val r = MicRecorder(f)
        if (withMusic) {
            val music = SingerStudio.state.value.project?.let { p -> p.version?.music?.let { p.file(it) } }
            if (music != null) {
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(music)))
                loaded = null
                player.prepare(); player.play()
            }
            takeStartSec = 0.0
        }
        r.start()
        recorder = r
        recJob = viewModelScope.launch {
            while (isActive && recorder != null) { recSeconds = r.seconds.toFloat(); recLevel = r.level; delay(100) }
        }
    }

    fun stopRecording(): File? {
        val r = recorder ?: return null
        r.stop()
        recorder = null
        recJob?.cancel()
        player.stop(); loaded = null
        if (r.error != null) { aiError = "mic"; return null }
        recordedFile = recFile?.takeIf { it.exists() && it.length() > 1000 }
        return recordedFile
    }

    fun takeStart() = takeStartSec

    override fun onCleared() {
        recorder?.stop()
        player.release()
    }
}
