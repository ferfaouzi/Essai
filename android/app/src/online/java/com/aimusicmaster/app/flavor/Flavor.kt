package com.aimusicmaster.app.flavor

import android.content.Context
import com.aimusicmaster.app.local.offline.LocalLlm

/** Online edition: lyrics come from Claude (server or the user's key); no on-device model is shipped. */
object Flavor {
    fun localLlm(context: Context): LocalLlm? = null
}
