package ru.fcensor.android.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumTrackListTest {
    @Test
    fun preservesApiTrackPositionsWhenDeletedTracksLeaveGaps() {
        val result = parseAlbumTrackList(JSONObject("""
            {"id":456,"title":"Альбом","year":2019,
             "coverUri":"avatars.yandex.net/get-music-content/album/%%",
             "artists":[{"id":42,"name":"Артист"}],
             "volumes":[[
               {"id":1,"title":"Первая","trackPosition":{"index":1}},
               {"id":3,"title":"Третья","trackPosition":{"index":3}}
             ]]}
        """.trimIndent()))!!

        assertEquals(listOf(1, 3), result.second.map { it.albumPosition })
        assertEquals(listOf("456", "456"), result.second.map { it.albumId })
        assertEquals(listOf("Альбом", "Альбом"), result.second.map { it.albumTitle })
        assertEquals(listOf(2019, 2019), result.second.map { it.albumYear })
        assertEquals("https://avatars.yandex.net/get-music-content/album/400x400", result.second.first().cover)
    }

    @Test
    fun derivesFallbackPositionAcrossVolumesWithoutCollapsingUnparseableEntries() {
        val result = parseAlbumTrackList(JSONObject("""
            {"id":456,"title":"Два диска","artists":[{"id":42,"name":"Артист"}],
             "volumes":[
               [{"id":1,"title":"Первая"},{"title":"Недоступная запись"}],
               {"tracks":[{"id":3,"title":"Третья"}]}
             ]}
        """.trimIndent()))!!

        assertEquals(listOf("1", "3"), result.second.map { it.id })
        assertEquals(listOf(1, 3), result.second.map { it.albumPosition })
        assertEquals(listOf("Артист", "Артист"), result.second.map { it.artist })
    }
}
