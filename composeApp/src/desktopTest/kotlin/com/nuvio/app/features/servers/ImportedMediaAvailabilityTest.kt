package com.nuvio.app.features.servers

import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ImportedMediaAvailabilityTest {
    @Test
    fun librarySearchEpisodesAndPlaybackFollowFilesOnDisk() = runTest {
        val folderId = UUID.randomUUID().toString()
        val directory = File(System.getProperty("user.home"), "Library/Application Support/RoosterTV/Imported Media/$folderId")
        val connection = ServerConnection("fixture", DeviceMediaProvider.id, "Fixture", "device-files", folderId, "", "", "key")
        val session = ServerSession(connection, folderId)
        val provider = DeviceMediaProvider
        val libraries = provider.libraries(session)
        val movies = libraries.single { it.kind == ServerMediaKind.MOVIE }
        val series = libraries.single { it.kind == ServerMediaKind.SERIES }
        val movie = File(directory, "Example.mp4")
        val episode = File(directory, "Series.S02E03.mp4")
        val missing = File(directory, "Series.S02E04.mp4")
        val text = File(directory, "Notes.txt")
        assertTrue(directory.mkdirs())
        try {
            assertTrue(provider.libraryPage(session, movies, 0, 20).items.isEmpty())
            movie.writeBytes(byteArrayOf(1))
            episode.writeBytes(byteArrayOf(1))
            assertTrue(missing.createNewFile())
            text.writeText("A non-video file")
            assertEquals(listOf("Example"), provider.libraryPage(session, movies, 0, 20).items.map { it.preview.name })
            val show = provider.libraryPage(session, series, 0, 20).items.single()
            assertEquals("Series", show.preview.name)
            val showRef = requireNotNull(ServerItemRef.parse(show.preview.id))
            val video = provider.details(session, showRef.itemId).meta.videos.single()
            assertEquals(2, video.season)
            assertEquals(3, video.episode)
            val episodeId = requireNotNull(ServerItemRef.parse(video.id)).itemId
            assertTrue(provider.search(session, ServerMediaKind.MOVIE, libraries, "Absent", 5).isEmpty())
            val candidate = provider.candidates(session, episodeId).single()
            val request = ServerPlaybackRequest(candidate.target, ServerPlayerCapabilities(directPlayAll = true))
            assertEquals(episode.toURI().toASCIIString(), provider.preparePlayback(session, request).url)
            assertTrue(episode.delete())
            assertTrue(provider.libraryPage(session, series, 0, 20).items.isEmpty())
            assertTrue(provider.candidates(session, episodeId).isEmpty())
            assertFailsWith<ServerException> { provider.preparePlayback(session, request) }
            assertFailsWith<ServerException> { provider.details(session, showRef.itemId) }
        } finally {
            listOf(movie,episode,missing,text).forEach { it.delete() }
            directory.delete()
        }
    }
}
