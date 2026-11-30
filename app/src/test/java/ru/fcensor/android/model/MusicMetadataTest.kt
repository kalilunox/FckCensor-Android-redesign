package ru.fcensor.android.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicMetadataTest {
    @Test
    fun artistSearchResponseUsesNestedCoverAndProvidesCountsAndGenres() {
        val artist = Artist.fromJson(JSONObject("""
            {
              "id":5330511,"name":"FACE",
              "cover":{"type":"from-artist-photos","uri":"avatars.yandex.net/get-music-content/fixture/%%"},
              "genres":["russianrap","rap"],
              "counts":{"tracks":95,"directAlbums":14}
            }
        """.trimIndent()))!!

        assertEquals("https://avatars.yandex.net/get-music-content/fixture/400x400", artist.cover)
        assertEquals(listOf("russianrap", "rap"), artist.genres)
        assertEquals(95, artist.trackCount)
        assertEquals(14, artist.albumCount)
    }

    @Test
    fun artistLegacyCoverRemainsUsableWhenNestedCoverIsNull() {
        val artist = Artist.fromJson(JSONObject("""
            {"id":"42","name":"Исполнитель","cover":{"uri":null},
             "coverUri":"//avatars.yandex.net/get-music-content/legacy/%%","counts":{"tracks":0}}
        """.trimIndent()))!!

        assertEquals("https://avatars.yandex.net/get-music-content/legacy/400x400", artist.cover)
        assertEquals(0, artist.trackCount)
        assertNull(artist.albumCount)
        assertNull(coverUrl("null"))
    }

    @Test
    fun trackWithoutOwnCoverFallsBackToAlbumAndRetainsAlbumDetails() {
        val track = YandexTrack.fromJson(JSONObject("""
            {"id":123,"title":"Песня","coverUri":null,"artists":[{"id":42,"name":"Артист"}],
             "albums":[{"id":456,"title":"Альбом","releaseDate":"2020-02-12",
                 "coverUri":"avatars.yandex.net/get-music-content/album/%%"}],
             "trackPosition":{"index":3}}
        """.trimIndent()))!!

        assertEquals("https://avatars.yandex.net/get-music-content/album/400x400", track.cover)
        assertEquals("456", track.albumId)
        assertEquals("Альбом", track.albumTitle)
        assertEquals(2020, track.albumYear)
        assertEquals(3, track.albumPosition)
    }
}
