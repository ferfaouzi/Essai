package com.aimusicmaster.app.local

/** Base URLs of the AI services used in standalone mode. Instrumented tests point them at a local mock server. */
object LocalEndpoints {
    @Volatile var anthropic = "https://api.anthropic.com"
    @Volatile var elevenlabs = "https://api.elevenlabs.io"
}
