package ru.fcensor.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.model.MusicAlbum

class AlbumMetadataMergeTest {
    private val restoredHumorist = MusicAlbum(
        id = "2000000010",
        title = "ЮМОРИСТ",
        artist = "FACE",
        artistId = "5330511",
        cover = "https://raw.githubusercontent.com/fcensor-data/FkCensorData/refs/heads/main/covers/2000000010.png",
        year = 2019,
        localTrackIds = listOf("600000001000091"),
        isLocal = true
    )

    @Test
    fun incompleteYandexAlbumDoesNotEraseRestoredFaceMetadata() {
        val incompleteRemote = MusicAlbum(restoredHumorist.id, "Альбом", "", null, null, null)

        val merged = mergeBrowserAlbums(listOf(incompleteRemote), listOf(restoredHumorist)).single()

        assertEquals(restoredHumorist, merged)
    }

    @Test
    fun validServerMetadataRemainsAndRestoredTrackIdsAreRetainedWithoutDuplicates() {
        val remote = MusicAlbum(restoredHumorist.id, "Юморист", "FACE", "5330511", "https://example.com/remote-cover.jpg", 2019,
            localTrackIds = listOf("600000001000091", "remote-extra"))

        val merged = mergeBrowserAlbum(remote, restoredHumorist)

        assertEquals("Юморист", merged.title)
        assertEquals("https://example.com/remote-cover.jpg", merged.cover)
        assertEquals(listOf("600000001000091", "remote-extra"), merged.localTrackIds)
        assertTrue(merged.isLocal)
    }

    @Test
    fun albumDetailResponseKeepsInitialMetadataWhenRemoteFieldsAreMissing() {
        val loaded = MusicAlbum(restoredHumorist.id, "", "", null, null, 0)

        val actualAlbum = mergeBrowserAlbum(loaded, restoredHumorist)

        assertEquals(restoredHumorist, actualAlbum)
    }

    @Test
    fun matchingNamesNeverMergeAlbumsWithDifferentKnownIds() {
        val differentAlbum = MusicAlbum("another-id", restoredHumorist.title, "FACE", "5330511", null, null)

        val visible = mergeBrowserAlbums(listOf(differentAlbum), listOf(restoredHumorist))

        assertEquals(listOf("another-id", restoredHumorist.id), visible.map(MusicAlbum::id))
        assertNull(visible.first().cover)
        assertEquals(differentAlbum, mergeBrowserAlbum(differentAlbum, restoredHumorist))
    }
}
