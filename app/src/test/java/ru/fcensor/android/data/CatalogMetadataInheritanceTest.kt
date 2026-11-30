package ru.fcensor.android.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogMetadataInheritanceTest {
    @Test
    fun albumVolumeObjectsSupplyTrackMetadataAndAlbumArtistsFillIdOnlyTracks() {
        val parsed = ReplacementCatalog.parseSnapshot(fixture())
        val detailed = parsed.tracks.getValue("147131680")
        val idOnly = parsed.tracks.getValue("147131681")

        assertEquals("Название из записи альбома", detailed.title)
        assertEquals("Исполнитель записи", detailed.artist)
        assertEquals("77", detailed.artistId)
        assertEquals("Исполнитель альбома", idOnly.artist)
        assertEquals("99", idOnly.artistId)
        assertEquals("Альбом", detailed.albumTitle)
        assertEquals(2020, detailed.albumYear)
        assertEquals(1, detailed.albumPosition)
        assertEquals(2, idOnly.albumPosition)
    }

    @Test
    fun explicitTrackMetadataTakesPriorityOverAlbumVolumeMetadata() {
        val root = JSONObject(String(fixture(), Charsets.UTF_8))
        root.getJSONArray("sources").getJSONObject(0).put("tracks", JSONObject().put("147131680",
            JSONObject("""{"title":"Имя из tracks","artists":[{"id":88,"name":"Исполнитель tracks"}]}""")))
        val track = ReplacementCatalog.parseSnapshot(root.toString().toByteArray()).tracks.getValue("147131680")

        assertEquals("Имя из tracks", track.title)
        assertEquals("Исполнитель tracks", track.artist)
        assertEquals("88", track.artistId)
    }

    private fun fixture(): ByteArray = """
        {"sources":[{
          "albums":{"43":{"title":"Альбом","year":2020,
            "artists":[{"id":99,"name":"Исполнитель альбома"}],
            "coverUri":"https://example.com/album.jpg",
            "volumes":[[
              {"id":147131680,"title":"Название из записи альбома","artists":[{"id":77,"name":"Исполнитель записи"}]},
              "147131681"
            ]] }},
          "tracksStorages":[{"urlTemplate":"https://example.com/tracks/%%","trackIds":[147131680,147131681]}]
        }]}
    """.trimIndent().toByteArray(Charsets.UTF_8)
}
