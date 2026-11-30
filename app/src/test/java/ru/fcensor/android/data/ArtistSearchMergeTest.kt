package ru.fcensor.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.model.Artist
import ru.fcensor.android.model.YandexTrack

class ArtistSearchMergeTest {
    @Test
    fun duplicateRemoteIdRetainsPhotoAndMetadataWithoutBecomingLocal() {
        val merged = mergeArtistResults(listOf(
            Artist("5330511", "FACE", genres = listOf("rap"), trackCount = 95),
            Artist("5330511", "FACE", cover = "https://example.com/face.jpg", albumCount = 14)
        ), emptyList()).single()

        assertEquals("https://example.com/face.jpg", merged.cover)
        assertEquals(listOf("rap"), merged.genres)
        assertEquals(95, merged.trackCount)
        assertEquals(14, merged.albumCount)
        assertFalse(merged.isLocal)
    }

    @Test
    fun exactRestoredArtistRanksFirstWithoutCombiningOtherKnownIds() {
        val remote = listOf(
            Artist("7", "FACE LIVE"),
            Artist("8", "Face", cover = "https://example.com/other-face.jpg"),
            Artist("5330511", "FACE", cover = "https://example.com/face.jpg", trackCount = 95)
        )
        val local = listOf(Artist("5330511", "FACE", localTrackIds = listOf("600000001000091"), isLocal = true))
        val merged = mergeArtistResults(remote, local, "face")

        assertEquals(listOf("5330511", "8", "7"), merged.map(Artist::id))
        assertEquals(listOf("600000001000091"), merged.first().localTrackIds)
        assertEquals("https://example.com/face.jpg", merged.first().cover)
        assertEquals(95, merged.first().trackCount)
        assertTrue(merged.first().isLocal)
        assertFalse(merged[1].isLocal)
    }

    @Test
    fun searchCacheKeepsArtistContextAndTrackAlbumMetadata() {
        val artist = Artist("5330511", "FACE", "https://example.com/face.jpg", listOf("track-1"), true,
            genres = listOf("rap"), trackCount = 95, albumCount = 14)
        val track = YandexTrack("track-1", "ЮМОРИСТ", "FACE", "https://example.com/album.jpg", 180_000,
            "5330511", "album-1", true, "ЮМОРИСТ", 2019, 1)

        assertEquals(artist, decodeArtistCacheEntry(encodeArtistCacheEntry(artist)))
        assertEquals(track, decodeTrackCacheEntry(encodeTrackCacheEntry(track)))
    }
}
