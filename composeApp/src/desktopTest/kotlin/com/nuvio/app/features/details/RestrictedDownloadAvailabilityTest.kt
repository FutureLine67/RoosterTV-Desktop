package com.nuvio.app.features.details

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsStorage
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.servers.ServerCatalog
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.nio.file.Files

class RestrictedDownloadAvailabilityTest {
    @Test
    fun savedDownloadsDisappearOnlyAfterTheirFilesAreRemoved() = runBlocking {
        if (!AppFeaturePolicy.sourceLibraryOnly) return@runBlocking
        // This fixture verifies file inventory; it does not assert codec support.
        val movieFile = Files.createTempFile("rooster-movie-", ".mp4").toFile().apply { writeBytes(byteArrayOf(1)) }
        val episodeFile = Files.createTempFile("rooster-episode-", ".mp4").toFile().apply { writeBytes(byteArrayOf(1)) }
        val movieUri = movieFile.toURI().toString()
        val episodeUri = episodeFile.toURI().toString()
        val movieName = movieFile.name
        val episodeName = episodeFile.name
        fun removeMovie() { movieFile.delete() }
        fun removeEpisode() { episodeFile.delete() }
        val previous = DownloadsStorage.loadPayload()
        val id = "download-only-fixture"
        val seriesId = "download-only-series-fixture"
        val movie = DownloadItem("fixture-movie", "movie", id, "movie", id, "Downloaded movie",
            streamTitle = "Fixture", providerName = "Fixture", sourceUrl = "https://invalid.example/movie.mp4",
            localFileUri = movieUri, fileName = movieName, status = DownloadStatus.Completed,
            createdAtEpochMs = 0, updatedAtEpochMs = 0)
        val episode = movie.copy(id = "fixture-episode", contentType = "series", parentMetaId = seriesId,
            parentMetaType = "series", videoId = "$seriesId:2:3", title = "Downloaded series",
            seasonNumber = 2, episodeNumber = 3, localFileUri = episodeUri, fileName = episodeName)
        val previews = listOf(MetaPreview(id, "movie", movie.title), MetaPreview(seriesId, "series", episode.title))
        try {
            DownloadsRepository.clearLocalState()
            val payload = buildJsonObject { put("items", Json.encodeToJsonElement(listOf(movie, episode))) }
            DownloadsStorage.savePayload(payload.toString())
            DownloadsRepository.onProfileChanged()
            assertEquals(listOf(id, seriesId), ServerCatalog.playablePreviews(previews).map { it.id })
            val details = assertNotNull(MetaDetailsRepository.fetch("series", seriesId))
            assertEquals(listOf(2 to 3), details.videos.map { it.season to it.episode })
            removeEpisode()
            assertNull(MetaDetailsRepository.fetch("series", seriesId))
            assertEquals(listOf(id), ServerCatalog.playablePreviews(previews).map { it.id })
            removeMovie()
            assertTrue(ServerCatalog.playablePreviews(previews).isEmpty())
        } finally {
            DownloadsRepository.clearLocalState()
            DownloadsStorage.savePayload(previous ?: "{\"items\":[]}")
            DownloadsRepository.onProfileChanged()
            MetaDetailsRepository.clear()
            removeEpisode()
            removeMovie()
        }
    }
}
