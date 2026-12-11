package com.aimusicmaster.app.library

import com.aimusicmaster.app.data.SongDto
import com.aimusicmaster.app.library.core.LibraryQuery
import com.aimusicmaster.app.library.core.LibraryQuery.Filter
import com.aimusicmaster.app.library.core.LibraryQuery.Sort
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryQueryTest {
    private fun song(id: String, title: String, style: String, source: String, created: String, ms: Long, fav: Boolean = false, lyrics: String = "") =
        SongDto(id = id, title = title, style = style, source = source, createdAt = created, durationMs = ms, favorite = fav,
            lyrics = lyrics, audioUrl = "file:///x/$id.mp3", coverUrl = "file:///x/$id.jpg")

    private val songs = listOf(
        song("a", "Ya Lella", "Mezoued, darbouka", "singer", "2026-12-10T10:00:00Z", 60_000, fav = true, lyrics = "ya lella ya lella"),
        song("b", "Bahr", "Rai + Saxophone", "studio", "2026-12-11T09:00:00Z", 120_000),
        song("c", "Remix nuit", "Remix", "remix", "2026-12-09T08:00:00Z", 90_000),
        song("d", "Groove", "Mezoued", "", "2026-12-08T08:00:00Z", 30_000),
    )

    @Test fun newestFirstByDefault() = assertEquals(listOf("b", "a", "c", "d"), LibraryQuery.apply(songs, Filter()).map { it.id })

    @Test fun sorts() {
        assertEquals(listOf("d", "c", "a", "b"), LibraryQuery.apply(songs, Filter(sort = Sort.OLDEST)).map { it.id })
        assertEquals(listOf("b", "d", "c", "a"), LibraryQuery.apply(songs, Filter(sort = Sort.TITLE)).map { it.id })
        assertEquals(listOf("b", "c", "a", "d"), LibraryQuery.apply(songs, Filter(sort = Sort.LONGEST)).map { it.id })
        assertEquals(listOf("d", "a", "c", "b"), LibraryQuery.apply(songs, Filter(sort = Sort.SHORTEST)).map { it.id })
    }

    @Test fun filters() {
        assertEquals(listOf("a"), LibraryQuery.apply(songs, Filter(favoritesOnly = true)).map { it.id })
        assertEquals(listOf("a"), LibraryQuery.apply(songs, Filter(source = "singer")).map { it.id })
        // older songs without a source count as Studio songs
        assertEquals(listOf("b", "d"), LibraryQuery.apply(songs, Filter(source = "studio")).map { it.id })
        assertEquals(listOf("a", "d"), LibraryQuery.apply(songs, Filter(style = "mezoued")).map { it.id })
        assertEquals(listOf("a"), LibraryQuery.apply(songs, Filter(query = "LELLA")).map { it.id })
        assertEquals(listOf("b"), LibraryQuery.apply(songs, Filter(query = "saxo")).map { it.id })
    }

    @Test fun stylesMostUsedFirst() = assertEquals(listOf("Mezoued", "Rai", "Remix"), LibraryQuery.styles(songs))

    @Test fun formatAndNames() {
        assertEquals("MP3", LibraryQuery.format(songs[0]))
        assertEquals("Ya Lella 2", LibraryQuery.safeName("Ya Lella / 2"))
        assertEquals("Chanson", LibraryQuery.safeName("  "))
        assertEquals("Nebghik ya omri", LibraryQuery.titleFromLyrics("[Verse 1]\n\nNebghik ya omri\nla la", "x"))
        assertEquals("x", LibraryQuery.titleFromLyrics("[Chorus]", "x"))
        assert(LibraryQuery.lyricsText(songs[0]).startsWith("Ya Lella\nMezoued, darbouka\n\nya lella"))
    }
}
