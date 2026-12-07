package com.aimusicmaster.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import com.aimusicmaster.app.player.PlayerConnection
import com.aimusicmaster.app.ui.theme.AIMusicTheme

class MainActivity : AppCompatActivity() {
    private lateinit var player: PlayerConnection
    private val openSong = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        player = PlayerConnection(this)
        openSong.value = intent?.getStringExtra(EXTRA_SONG_ID)
        setContent {
            AIMusicTheme {
                AppRoot(player = player, openSongRequest = openSong.value, onOpenSongHandled = { openSong.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_SONG_ID)?.let { openSong.value = it }
    }

    override fun onStart() {
        super.onStart()
        player.connect()
    }

    override fun onStop() {
        player.release()
        super.onStop()
    }

    companion object {
        const val EXTRA_SONG_ID = "song_id"
    }
}
