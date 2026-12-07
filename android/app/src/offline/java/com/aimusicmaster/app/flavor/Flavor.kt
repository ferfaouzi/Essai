package com.aimusicmaster.app.flavor

import android.content.Context
import com.aimusicmaster.app.local.offline.LocalLlm

/** Offline edition: the on-device AI model ships inside the APK. */
object Flavor {
    @Volatile private var llm: BundledLlm? = null

    fun localLlm(context: Context): LocalLlm? = llm ?: synchronized(this) {
        llm ?: BundledLlm(context.applicationContext).also { llm = it }
    }
}
