package ru.fcensor.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.model.MusicAlbum
import ru.fcensor.android.model.YandexTrack

class CatalogSearchIndexTest {
    private val tracks = listOf(
        YandexTrack("1", "ЮМОРИСТ", "FACE", artistId = "5330511", albumId = "album-1", isLocal = true),
        YandexTrack("2", "Другая песня", "FACE", artistId = "5330511", albumId = "album-1", isLocal = true),
        YandexTrack("3", "Ёж", "Другой артист", artistId = "42", isLocal = true),
        YandexTrack("4", "Незнакомая песня", "FACE", artistId = "7000001", isLocal = true)
    )
    private val albums = listOf(
        MusicAlbum("album-1", "Восстановленный релиз", "FACE", "5330511", null, 2019,
            localTrackIds = listOf("1", "2"), isLocal = true),
        MusicAlbum("album-2", "Альбом из базы", "Другой артист", "42", null, 2020,
            localTrackIds = listOf("3"), isLocal = true)
    )

    @Test
    fun matchesWordsAcrossArtistAndTrackWithoutRebuildingTheIndex() {
        val index = CatalogSearchIndex(tracks, albums)
        assertEquals(listOf("1"), index.search("FACE — ЮМОРИСТ").tracks.map(YandexTrack::id))
        assertEquals(listOf("3"), index.search("еж").tracks.map(YandexTrack::id))
        assertEquals(listOf("1", "2"), index.search("восстановленный релиз").tracks.map(YandexTrack::id).sorted())
        assertTrue(index.search("ничего похожего").tracks.isEmpty())
        assertEquals(listOf("1"), index.search("юморист").tracks.map(YandexTrack::id))
    }

    @Test
    fun retainsAlbumOnlyLinksAndAllSongsInLocalArtistCard() {
        val index = CatalogSearchIndex(tracks, albums)
        assertEquals(listOf("3"), index.search("альбом из базы").tracks.map(YandexTrack::id))
        val artist = index.search("ЮМОРИСТ").artists.single()
        assertEquals("5330511", artist.id)
        assertEquals(listOf("1", "2"), artist.localTrackIds)
        assertEquals(artist, index.artistForTrack("2"))
    }

    @Test
    fun doesNotCombineKnownArtistIdsWithIdenticalNames() {
        val index = CatalogSearchIndex(tracks, albums)
        val artists = index.search("face").artists
        assertEquals(setOf("5330511", "7000001"), artists.map { it.id }.toSet())
        assertEquals(listOf("4"), artists.single { it.id == "7000001" }.localTrackIds)
    }
}
