package com.aimusicmaster.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException
import java.io.IOException

/** Error codes come from the backend (e.g. "daily_limit_reached") or are local ("network", "bad_response"). */
class ApiException(val code: String, val httpStatus: Int = 0) : Exception(code)

class Repository(private val client: ApiClient, private val session: SessionStore) {

    private val _catalog = MutableStateFlow<CatalogDto?>(null)
    val catalog: StateFlow<CatalogDto?> = _catalog

    private val _unauthorized = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val unauthorized: SharedFlow<Unit> = _unauthorized

    /** Bumped whenever the song library changes, so screens can refresh. */
    private val _libraryVersion = MutableStateFlow(0)
    val libraryVersion: StateFlow<Int> = _libraryVersion
    fun libraryChanged() { _libraryVersion.value += 1 }

    suspend fun <T> call(block: suspend MusicApi.() -> T): Result<T> = try {
        Result.success(client.api.block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Result.failure(e)
    } catch (e: HttpException) {
        val code = parseDetail(e) ?: "http_${e.code()}"
        if (e.code() == 401 && session.token.value != null) _unauthorized.tryEmit(Unit)
        Result.failure(ApiException(code, e.code()))
    } catch (e: IOException) {
        Result.failure(ApiException("network"))
    } catch (e: SerializationException) {
        Result.failure(ApiException("bad_response"))
    } catch (e: IllegalArgumentException) {
        Result.failure(ApiException("bad_server_url"))
    } catch (e: Exception) {
        Result.failure(ApiException("unknown"))
    }

    private fun parseDetail(e: HttpException): String? = try {
        val raw = e.response()?.errorBody()?.string() ?: return null
        val detail = AppJson.parseToJsonElement(raw).jsonObject["detail"]
        when (detail) {
            is JsonPrimitive -> detail.contentOrNull
            is JsonArray -> if (e.code() == 422) "validation_error" else null
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    suspend fun loadCatalog(force: Boolean = false): Result<CatalogDto> {
        val cached = _catalog.value
        if (cached != null && !force) return Result.success(cached)
        return call { catalog() }.onSuccess { _catalog.value = it }
    }

    suspend fun login(email: String, password: String) =
        call { login(LoginIn(email.trim(), password)) }.onSuccess { session.saveLogin(it.token, it.user.email) }

    suspend fun register(email: String, password: String, name: String, lang: String) =
        call { register(RegisterIn(email.trim(), password, name.trim(), lang)) }
            .onSuccess { session.saveLogin(it.token, it.user.email) }

    suspend fun logout() = session.logout()

    suspend fun deleteAccount(): Result<Unit> = call {
        val r = deleteMe()
        if (!r.isSuccessful) throw HttpException(r)
    }.onSuccess { session.logout() }

    suspend fun health() = call { health() }
    suspend fun writeLyrics(req: LyricsIn) = call { lyrics(req) }
    suspend fun assistant(req: LyricsIn) = call { assistant(req) }
    suspend fun drafts() = call { drafts() }
    suspend fun generate(req: GenerateIn) = call { generate(req) }
    suspend fun rhythm(req: RhythmIn) = call { rhythm(req) }
    suspend fun job(id: String) = call { job(id) }
    suspend fun activeJobs() = call { jobs(true) }
    suspend fun cancelJob(id: String) = call { cancelJob(id) }
    suspend fun songs(favorites: Boolean = false) = call { songs(favorites) }
    suspend fun song(id: String) = call { song(id) }
    suspend fun regenerate(id: String) = call { regenerate(id) }
    suspend fun extend(id: String, seconds: Int, lyrics: String) = call { extend(id, ExtendIn(seconds, lyrics)) }

    suspend fun patchSong(id: String, patch: SongPatch) =
        call { patchSong(id, patch) }.onSuccess { libraryChanged() }

    suspend fun deleteSong(id: String): Result<Unit> = call {
        val r = deleteSong(id)
        if (!r.isSuccessful) throw HttpException(r)
    }.onSuccess { libraryChanged() }

    val isLocal: Boolean get() = session.isLocal

    fun audioUrl(song: SongDto, format: String = "mp3"): String =
        if (format == "wav") "${song.audioUrl}?format=wav" else song.audioUrl

    suspend fun sendCrash(report: CrashIn) = call {
        val r = crash(report)
        if (!r.isSuccessful) throw HttpException(r)
    }
}

/** Localized display name from the catalog, falling back to English and then to the id. */
fun Map<String, String>.localized(lang: String, fallback: String): String = this[lang] ?: this["en"] ?: fallback

fun jsonString(e: kotlinx.serialization.json.JsonElement?): String? = try {
    e?.jsonPrimitive?.contentOrNull
} catch (_: Exception) {
    null
}
