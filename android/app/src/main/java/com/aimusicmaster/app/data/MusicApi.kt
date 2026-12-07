package com.aimusicmaster.app.data

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface MusicApi {
    @GET("health") suspend fun health(): HealthDto
    @GET("v1/catalog") suspend fun catalog(): CatalogDto

    @POST("v1/auth/register") suspend fun register(@Body body: RegisterIn): TokenOut
    @POST("v1/auth/login") suspend fun login(@Body body: LoginIn): TokenOut
    @GET("v1/me") suspend fun me(): UserDto
    @PATCH("v1/me") suspend fun patchMe(@Body body: Map<String, String>): UserDto
    @DELETE("v1/me") suspend fun deleteMe(): retrofit2.Response<Unit>

    @POST("v1/lyrics") suspend fun lyrics(@Body body: LyricsIn): SongDraftDto
    @POST("v1/assistant") suspend fun assistant(@Body body: LyricsIn): SongDraftDto
    @GET("v1/lyrics") suspend fun drafts(): List<SongDraftDto>

    @POST("v1/generate") suspend fun generate(@Body body: GenerateIn): JobDto
    @POST("v1/rhythm") suspend fun rhythm(@Body body: RhythmIn): JobDto
    @GET("v1/jobs") suspend fun jobs(@Query("active") active: Boolean): List<JobDto>
    @GET("v1/jobs/{id}") suspend fun job(@Path("id") id: String): JobDto
    @POST("v1/jobs/{id}/cancel") suspend fun cancelJob(@Path("id") id: String): JobDto

    @GET("v1/songs") suspend fun songs(@Query("favorites") favorites: Boolean = false): List<SongDto>
    @GET("v1/songs/{id}") suspend fun song(@Path("id") id: String): SongDto
    @PATCH("v1/songs/{id}") suspend fun patchSong(@Path("id") id: String, @Body body: SongPatch): SongDto
    @DELETE("v1/songs/{id}") suspend fun deleteSong(@Path("id") id: String): retrofit2.Response<Unit>
    @POST("v1/songs/{id}/regenerate") suspend fun regenerate(@Path("id") id: String): JobDto
    @POST("v1/songs/{id}/extend") suspend fun extend(@Path("id") id: String, @Body body: ExtendIn): JobDto

    @POST("v1/crash") suspend fun crash(@Body body: CrashIn): retrofit2.Response<Unit>
}
