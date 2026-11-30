package ru.fcensor.android.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.model.Artist
import ru.fcensor.android.model.normalizeMusicName

class ReplacementCatalogTest {
    private val faceTrackId = "600000001000091"

    @Test
    fun faceTrackSearchWorksWithoutYandexCatalogResult() {
        val snapshot = ReplacementCatalog.parseSnapshot(faceFixture())
        val result = ReplacementCatalog.searchSnapshot(faceFixture(), "ЮМОРИСТ")
        val track = result.tracks.single()
        val artist = result.artists.single()
        val album = snapshot.albums.single()
        val replacement = snapshot.tracks.getValue(faceTrackId)

        assertEquals(faceTrackId, track.id)
        assertTrue(track.isLocal)
        assertEquals("5330511", artist.id)
        assertEquals("FACE", artist.name)
        assertEquals(listOf(faceTrackId), artist.localTrackIds)
        assertEquals("ЮМОРИСТ", album.title)
        assertEquals("2019", album.year?.toString())
        assertEquals("2000000010", album.id)
        assertEquals("5330511", album.artistId)
        assertEquals(listOf(faceTrackId), album.localTrackIds)
        assertEquals(1, replacement.albumPosition)
        assertTrue(replacement.audioUrl.endsWith("/tracks/$faceTrackId"))
        assertTrue(replacement.cover.orEmpty().endsWith("/covers/2000000010.png"))
    }

    @Test
    fun differentKnownArtistIdsAreNotMergedByName() {
        val merged = mergeArtistResults(
            listOf(Artist("5330511", "FACE")),
            listOf(Artist("7000001", "face", localTrackIds = listOf(faceTrackId), isLocal = true))
        )
        assertEquals(listOf("5330511", "7000001"), merged.map(Artist::id))

        val syntheticMerged = mergeArtistResults(
            listOf(Artist("5330511", "FACE")),
            listOf(Artist("local:name:face", "face", localTrackIds = listOf(faceTrackId), isLocal = true))
        )
        assertEquals(1, syntheticMerged.size)
        assertEquals("5330511", syntheticMerged.single().id)
        assertEquals(listOf(faceTrackId), syntheticMerged.single().localTrackIds)
    }

    @Test
    fun russianNameNormalizationTreatsYoAndPunctuationConsistently() {
        assertEquals("еж юморист", normalizeMusicName("ЁЖ — ЮМОРИСТ!"))
    }

    private fun faceFixture(): ByteArray {
        val artist = JSONObject().put("id", 5330511).put("name", "FACE")
        val track = JSONObject().put("title", "ЮМОРИСТ").put("durationMs", 180_000)
            .put("artists", JSONArray().put(artist))
        val album = JSONObject().put("title", "ЮМОРИСТ")
            .put("artists", JSONArray().put(artist))
            .put("coverUri", "raw.githubusercontent.com/fcensor-data/FkCensorData/refs/heads/main/covers/2000000010.png")
            .put("releaseDate", "2019-02-12")
            .put("volumes", JSONArray().put(JSONArray().put(faceTrackId)))
        val storage = JSONObject()
            .put("urlTemplate", "raw.githubusercontent.com/fcensor-data/FkCensorData_11/refs/heads/main/tracks/%%")
            .put("trackIds", JSONArray().put(faceTrackId))
        val source = JSONObject().put("supportedVersions", JSONArray().put(">=2.0.0"))
            .put("tracks", JSONObject().put(faceTrackId, track))
            .put("albums", JSONObject().put("2000000010", album))
            .put("tracksStorages", JSONArray().put(storage))
        return JSONObject().put("sources", JSONArray().put(source)).toString().toByteArray(Charsets.UTF_8)
    }
}
