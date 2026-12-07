package com.aimusicmaster.app.local

import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.AppJson
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class MusicJob(
    val styleLine: String,
    val prompt: String,
    val plan: List<Section>,
    val hasLyrics: Boolean,
    val instrumental: Boolean,
    val durationMs: Int,
    val seed: Int? = null,
    val quality: String = "high",
)

/** ElevenLabs Eleven Music API, called from the phone with the user's own key. Port of backend music/elevenlabs.py. */
class ElevenLabs(private val http: OkHttpClient, private val apiKey: () -> String?) {

    /** Downloads the rendered song into [dest]. Cancelling the coroutine cancels the HTTP request. */
    suspend fun generate(job: MusicJob, dest: File) {
        val key = apiKey() ?: throw ApiException("local_elevenlabs_key_missing", 503)
        val fmt = if (job.quality == "high") "mp3_48000_192" else "mp3_44100_128"
        val req = Request.Builder()
            .url(LocalEndpoints.elevenlabs + "/v1/music?output_format=$fmt")
            .header("xi-api-key", key)
            .post(AppJson.encodeToString(JsonObject.serializer(), buildBody(job)).toRequestBody(JSON))
            .build()
        val resp = try { http.newCall(req).await() } catch (e: IOException) {
            throw ApiException(if (e is java.net.SocketTimeoutException) "provider_timeout" else "provider_unreachable", 504)
        }
        resp.use { r ->
            when {
                r.code == 401 -> throw ApiException("provider_auth_failed", 502)
                r.code == 402 -> throw ApiException("provider_quota_exceeded", 502)
                r.code == 429 -> throw ApiException("provider_rate_limited", 429)
                r.code == 400 || r.code == 422 -> throw ApiException("provider_rejected_request", 502)
                !r.isSuccessful -> throw ApiException("provider_error_${r.code}", 502)
            }
            try {
                dest.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
            } catch (e: IOException) {
                dest.delete()
                throw ApiException("provider_unreachable", 504)
            }
        }
        if (dest.length() < 1024) {
            dest.delete()
            throw ApiException("provider_empty_audio", 502)
        }
    }

    companion object {
        const val MODEL = "music_v2"
        private const val MAX_TOTAL_MS = 600_000
        private val JSON = "application/json".toMediaType()

        private fun styles(line: String): List<String> =
            line.split(",").map { it.trim() }.filter { it.isNotEmpty() }.take(12).ifEmpty { listOf("professional production") }

        fun buildBody(job: MusicJob): JsonObject {
            if (job.plan.isEmpty() || (job.instrumental && !job.hasLyrics)) {
                return buildJsonObject {
                    put("prompt", job.prompt.ifBlank { job.styleLine }.take(4000))
                    put("music_length_ms", job.durationMs.coerceIn(3000, MAX_TOTAL_MS))
                    put("model_id", MODEL)
                    put("force_instrumental", job.instrumental)
                }
            }
            val st = styles(job.styleLine)
            var total = 0
            val chunks = buildJsonArray {
                for ((i, sec) in job.plan.withIndex()) {
                    val dur = (if (sec.durationMs > 0) sec.durationMs else 10_000).coerceIn(3000, 120_000)
                    if (total + dur > MAX_TOTAL_MS) break
                    total += dur
                    val sung = sec.lines.isNotEmpty() && !job.instrumental
                    val text = if (sung) "[${sec.name}]\n" + sec.lines.take(30).joinToString("\n") { it.take(200) }
                    else "[${sec.name}]\n{instrumental}"
                    val local = if (i == 0) st.toMutableList() else mutableListOf()
                    when (sec.kind) {
                        "intro" -> local += "intro, build anticipation"
                        "chorus" -> local += "full energy chorus, memorable hook"
                        "bridge" -> local += "contrasting bridge"
                        "break" -> local += "instrumental solo break, no vocals"
                        "outro" -> local += "outro, fade out"
                    }
                    add(buildJsonObject {
                        put("text", text)
                        put("duration_ms", dur)
                        put("positive_styles", buildJsonArray { (local.ifEmpty { st.take(4) }).forEach { add(JsonPrimitive(it)) } })
                        if (!sung) put("negative_styles", buildJsonArray { add(JsonPrimitive("vocals")); add(JsonPrimitive("singing")) })
                    })
                }
            }
            return buildJsonObject {
                put("composition_plan", buildJsonObject { put("chunks", chunks) })
                put("model_id", MODEL)
                job.seed?.let { put("seed", it) }
            }
        }
    }
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (!cont.isCancelled) cont.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { if (cont.isActive) cont.resume(response) else response.close() }
    })
    cont.invokeOnCancellation { cancel() }
}
