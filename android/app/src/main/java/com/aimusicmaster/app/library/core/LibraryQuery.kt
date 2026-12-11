package com.aimusicmaster.app.library.core

import com.aimusicmaster.app.data.SongDto

/** Search, filters and sort of the library (plain code, tested on the JVM). */
object LibraryQuery {
    enum class Sort { NEWEST, OLDEST, TITLE, LONGEST, SHORTEST }

    /** Sources a song can come from; "all" and "favorites" are the two extra filters. */
    val SOURCES = listOf("studio", "singer", "remix", "rhythm", "restored")

    data class Filter(
        val query: String = "",
        val favoritesOnly: Boolean = false,
        val source: String? = null,
        val style: String? = null,
        val sort: Sort = Sort.NEWEST,
    )

    fun sourceOf(s: SongDto): String = s.source.ifEmpty { "studio" }

    /** Main style word of a song ("Mezoued, darbouka, 120 BPM" -> "Mezoued"). */
    fun mainStyle(s: SongDto): String =
        s.style.split(',', '·', '+', '/', '\n').firstOrNull()?.trim()?.take(40)?.replaceFirstChar { it.uppercase() } ?: ""

    /** Styles present in the library, most used first (for the filter chips). */
    fun styles(songs: List<SongDto>, max: Int = 12): List<String> =
        songs.map(::mainStyle).filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
            .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(max).map { it.key }

    fun format(s: SongDto): String = s.audioUrl.substringAfterLast('.', "").substringBefore('?').uppercase().take(4)

    fun apply(songs: List<SongDto>, f: Filter): List<SongDto> {
        val q = f.query.trim()
        val out = songs.filter { s ->
            (!f.favoritesOnly || s.favorite) &&
                (f.source == null || sourceOf(s) == f.source) &&
                (f.style == null || mainStyle(s).equals(f.style, ignoreCase = true)) &&
                (q.isEmpty() || s.title.contains(q, true) || s.style.contains(q, true) || s.lyrics.contains(q, true))
        }
        return when (f.sort) {
            Sort.NEWEST -> out.sortedByDescending { it.createdAt }
            Sort.OLDEST -> out.sortedBy { it.createdAt }
            Sort.TITLE -> out.sortedBy { it.title.lowercase() }
            Sort.LONGEST -> out.sortedByDescending { it.durationMs }
            Sort.SHORTEST -> out.sortedBy { it.durationMs }
        }
    }

    /** File-system safe name ("Ya Lella / 2" -> "Ya Lella 2"). */
    fun safeName(title: String): String =
        title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").replace(Regex("\\s+"), " ").trim().ifEmpty { "Chanson" }.take(60)

    /** Title for a song made from lyrics: the first real line, without section tags. */
    fun titleFromLyrics(lyrics: String, fallback: String): String =
        lyrics.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("[") && !it.startsWith("(") }
            ?.take(48) ?: fallback

    /** Text export of the lyrics with a small header. */
    fun lyricsText(s: SongDto): String = buildString {
        appendLine(s.title)
        if (s.style.isNotBlank()) appendLine(s.style)
        appendLine()
        append(s.lyrics.trim())
        appendLine()
    }
}
