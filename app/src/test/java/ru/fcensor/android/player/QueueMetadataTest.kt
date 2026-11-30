package ru.fcensor.android.player

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.fcensor.android.model.TrackVersionChoice
import ru.fcensor.android.model.YandexTrack

class QueueMetadataTest {
    @Test
    fun restoredQueueRetainsAlbumDetailsAndSelectedVersion() {
        val queued = QueuedTrack(
            YandexTrack("600000001000091", "ЮМОРИСТ", "FACE", "https://example.com/cover.png",
                195_000, "5330511", "2000000010", true, "ЮМОРИСТ", 2019, 3),
            TrackVersionChoice.REPLACEMENT
        )

        val serialized = QueueStore.encodeEntry(queued)

        assertEquals(195_000L, serialized.getLong("duration"))
        assertEquals(queued, QueueStore.decodeEntry(JSONObject(serialized.toString())))
    }

    @Test
    fun existingQueueJsonRestoresWithoutNewAlbumFields() {
        val legacy = JSONObject("""
            {"id":"42","title":"Песня","artist":"Артист","duration":123000,
             "artistId":"7","albumId":"8","version":"ORIGINAL","isLocal":false}
        """.trimIndent())

        val restored = QueueStore.decodeEntry(legacy)!!

        assertEquals(YandexTrack("42", "Песня", "Артист", durationMs = 123_000, artistId = "7", albumId = "8"), restored.track)
        assertEquals(TrackVersionChoice.ORIGINAL, restored.version)
    }

    @Test
    fun missingMetadataUsesSharedCachePlaceholdersAndUnknownVersionDefaultsToAutomatic() {
        val incomplete = JSONObject("""
            {"id":"42","title":null,"artist":null,"cover":"null","duration":0,
             "albumTitle":null,"albumYear":0,"albumPosition":0,"version":"UNKNOWN"}
        """.trimIndent())

        val restored = QueueStore.decodeEntry(incomplete)!!

        assertEquals("Трек 42", restored.track.title)
        assertEquals("Исполнитель не указан", restored.track.displayArtist)
        assertNull(restored.track.cover)
        assertNull(restored.track.durationMs)
        assertNull(restored.track.albumTitle)
        assertNull(restored.track.albumYear)
        assertNull(restored.track.albumPosition)
        assertEquals(TrackVersionChoice.AUTOMATIC, restored.version)
    }
}
