package ru.fcensor.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.model.ReplacementTrack
import ru.fcensor.android.model.YandexTrack

class TrackMetadataTest {
    private val trackId = "147131680"

    @Test
    fun replacesGeneratedNamesWithApiMetadataWhileKeepingReplacementAudioLyricsAndCover() {
        val local = placeholderReplacement()
        val merged = mergeReplacementMetadata(local, apiTrack())

        assertEquals("Название из Яндекса", merged.title)
        assertEquals("Исполнитель из Яндекса", merged.artist)
        assertEquals(local.audioUrl, merged.audioUrl)
        assertEquals(local.lyricsUrl, merged.lyricsUrl)
        assertEquals(local.cover, merged.cover)
        assertEquals("42", merged.artistId)
        assertEquals("43", merged.albumId)
        assertEquals("Альбом из Яндекса", merged.albumTitle)
    }

    @Test
    fun realLocalNamesAndAlbumDetailsRemainAuthoritative() {
        val local = placeholderReplacement().copy(title = "Оригинальное название", artist = "Локальный исполнитель",
            durationMs = 180_000, artistId = "900", albumId = "901", albumTitle = "Восстановленный альбом", albumYear = 2019, albumPosition = 3)
        assertEquals(local, mergeReplacementMetadata(local, apiTrack()))
    }

    @Test
    fun displayKeepsKnownQueueNamesInsteadOfReplacementPlaceholdersAndPreservesSourceFlag() {
        for (isLocal in listOf(false, true)) {
            val input = apiTrack().copy(isLocal = isLocal)
            val display = displayTrackWithReplacement(input, placeholderReplacement())
            assertEquals(input.title, display.title)
            assertEquals(input.artist, display.artist)
            assertEquals(placeholderReplacement().cover, display.cover)
            assertEquals(isLocal, display.isLocal)
            assertEquals(input.albumTitle, display.albumTitle)
        }
    }

    @Test
    fun trackMergeFillsMissingFieldsWithoutReplacingNamesOrLocalSource() {
        val primary = YandexTrack(trackId, "Локальное имя", "Локальный артист", isLocal = true)
        val merged = mergeTrackMetadata(primary, apiTrack())

        assertEquals(primary.title, merged.title)
        assertEquals(primary.artist, merged.artist)
        assertTrue(merged.isLocal)
        assertEquals(apiTrack().cover, merged.cover)
        assertEquals(apiTrack().durationMs, merged.durationMs)
        assertEquals(apiTrack().albumTitle, merged.albumTitle)
        assertEquals(primary, mergeTrackMetadata(primary, apiTrack().copy(id = "999")))
        assertEquals(apiTrack(), displayTrackWithReplacement(apiTrack(), placeholderReplacement().copy(id = "999")))
    }

    @Test
    fun optionalMissingFieldsDoNotCauseHydrationOfLegitimatelyRemovedSongs() {
        assertFalse(hasMissingTrackMetadata(YandexTrack("600000001000091", "ЮМОРИСТ", "FACE", isLocal = true)))
        assertTrue(hasMissingTrackMetadata(YandexTrack(trackId, "Трек $trackId", "Исполнитель из Яндекса")))
        assertTrue(hasMissingTrackMetadata(YandexTrack(trackId, "Название из Яндекса", "Метаданные недоступны")))
        assertTrue(hasMissingTrackMetadata(YandexTrack(trackId, "Название из Яндекса", "Неизвестный исполнитель")))
    }

    @Test
    fun durableMetadataCodecRetainsOnlyReplacementIdsAndRoundTripsPublicFields() {
        val valid = apiTrack()
        val unrelated = apiTrack().copy(id = "999")
        val encoded = encodeReplacementMetadataCache(mapOf(valid.id to valid, unrelated.id to unrelated), setOf(trackId))
        val restored = decodeReplacementMetadataCache(encoded, setOf(trackId))

        assertEquals(mapOf(trackId to valid), restored)
        assertFalse(String(encoded, Charsets.UTF_8).contains("999"))
        assertTrue(decodeReplacementMetadataCache(encoded, emptySet()).isEmpty())
        assertTrue(decodeReplacementMetadataCache("broken".toByteArray(), setOf(trackId)).isEmpty())
    }

    @Test
    fun hydrationSurvivesCatalogRefreshAndNeverRevertsNewAuthoritativeLocalMetadata() {
        val metadata = decodeReplacementMetadataCache(encodeReplacementMetadataCache(mapOf(trackId to apiTrack()), setOf(trackId)), setOf(trackId))
        val refreshed = placeholderReplacement().copy(audioUrl = "https://example.com/new-audio.mp3")
        val enriched = enrichReplacementTracks(mapOf(trackId to refreshed), metadata).getValue(trackId)
        assertEquals("Название из Яндекса", enriched.title)
        assertEquals(refreshed.audioUrl, enriched.audioUrl)
        val corrected = refreshed.copy(title = "Название из обновлённой базы", artist = "Исполнитель из базы")
        val correctedResult = enrichReplacementTracks(mapOf(trackId to corrected), metadata).getValue(trackId)
        assertEquals(corrected.title, correctedResult.title)
        assertEquals(corrected.artist, correctedResult.artist)
    }

    @Test
    fun numericIdSearchStillFindsTrackAfterPlaceholderTitleIsHydrated() {
        val hydrated = mergeReplacementMetadata(placeholderReplacement(), apiTrack())
        val display = displayTrackWithReplacement(apiTrack().copy(isLocal = true), hydrated)
        val index = CatalogSearchIndex(listOf(display), emptyList())
        val found = index.search(trackId).tracks.single()

        assertEquals(trackId, found.id)
        assertEquals("Название из Яндекса", found.title)
        assertTrue(found.isLocal)
    }

    private fun placeholderReplacement() = ReplacementTrack(trackId, "Трек $trackId", "Исполнитель не указан",
        "https://example.com/replacement-cover.jpg", "https://example.com/audio.mp3", null, null, null,
        "https://example.com/lyrics.lrc")

    private fun apiTrack() = YandexTrack(trackId, "Название из Яндекса", "Исполнитель из Яндекса",
        "https://example.com/api-cover.jpg", 150_000, "42", "43", albumTitle = "Альбом из Яндекса", albumYear = 2020, albumPosition = 1)
}
