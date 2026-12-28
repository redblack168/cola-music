package com.colamusic.core.network

import com.colamusic.core.common.Outcome
import com.colamusic.core.model.LibraryScanStatus
import com.colamusic.core.network.dto.AlbumList2Body
import com.colamusic.core.network.dto.AlbumListResponse
import com.colamusic.core.network.dto.MusicFolderDto
import com.colamusic.core.network.dto.MusicFoldersBody
import com.colamusic.core.network.dto.MusicFoldersResponse
import com.colamusic.core.network.dto.ScanStatusBody
import com.colamusic.core.network.dto.ScanStatusResponse
import com.colamusic.core.network.dto.Search3Body
import com.colamusic.core.network.dto.Search3Response
import com.colamusic.core.network.dto.SongDto
import com.colamusic.core.network.dto.SubsonicEnvelope
import com.colamusic.core.network.dto.SubsonicError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicMultiFolderAndScanTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Test
    fun decodesTwoNavidromeMusicFoldersWithIntegerAndStringIdsAndChineseNames() {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "musicFolders": {
                  "musicFolder": [
                    {"id": 1, "name": "无损主曲库"},
                    {"id": "2", "name": "fnOS 新导入"}
                  ]
                }
              }
            }
        """.trimIndent()

        val env = json.decodeFromString<SubsonicEnvelope<MusicFoldersResponse>>(payload)
        val folders = env.response.musicFolders!!.musicFolder
        assertEquals(2, folders.size)
        assertEquals("1", folders[0].id.content)
        assertEquals("无损主曲库", folders[0].name)
        assertEquals("2", folders[1].id.content)
        assertEquals("fnOS 新导入", folders[1].name)
    }

    @Test
    fun repositoryQueriesAllFoldersByDefaultAndFiltersWhenFolderSelected() = runTest {
        val api = mockk<SubsonicApi>()
        val sessionStore = mockk<SessionStore>(relaxed = true)
        val folderStore = MusicFolderSelectionStore()
        val repo = SubsonicRepository(api, sessionStore, folderStore)

        coEvery { api.getMusicFolders() } returns SubsonicEnvelope(
            MusicFoldersResponse(
                status = "ok",
                version = "1.16.1",
                musicFolders = MusicFoldersBody(
                    listOf(
                        MusicFolderDto(JsonPrimitive(1), "主曲库"),
                        MusicFolderDto(JsonPrimitive(2), "新导入"),
                    )
                ),
            )
        )
        coEvery { api.search3(any(), any(), any(), any(), any()) } returns SubsonicEnvelope(
            Search3Response(
                status = "ok",
                version = "1.16.1",
                searchResult3 = Search3Body(
                    song = listOf(
                        SongDto(id = "f1-s1", title = "晴天", artist = "周杰伦", suffix = "mp3", bitRate = 320),
                        SongDto(id = "f2-s1", title = "晴天", artist = "周杰伦", suffix = "flac", bitDepth = 24, samplingRate = 96000),
                    )
                ),
            )
        )
        coEvery { api.getAlbumList2(any(), any(), any(), any(), any(), any(), any()) } returns SubsonicEnvelope(
            AlbumListResponse(status = "ok", version = "1.16.1", albumList2 = AlbumList2Body())
        )

        val folders = (repo.musicFolders() as Outcome.Success).value
        assertEquals(listOf("1" to "主曲库", "2" to "新导入"), folders.map { it.id to it.name })

        // Default: null -> searches across BOTH folders
        assertNull(repo.selectedMusicFolderId.value)
        val allRes = (repo.search("晴天") as Outcome.Success).value
        assertEquals(2, allRes.songs.size)
        coVerify { api.search3("晴天", any(), any(), any(), musicFolderId = null) }

        // Selecting folder 2 filters subsequent queries
        repo.selectMusicFolder("2")
        assertEquals("2", repo.selectedMusicFolderId.value)
        repo.search("晴天")
        repo.allAlbumsByName(50, 0)
        coVerify { api.search3("晴天", any(), any(), any(), musicFolderId = "2") }
        coVerify { api.getAlbumList2("alphabeticalByName", 50, 0, null, null, null, musicFolderId = "2") }

        // Clearing selection returns to all folders
        repo.selectMusicFolder(null)
        assertNull(repo.selectedMusicFolderId.value)
    }

    @Test
    fun scanAndWaitPollsUntilCompleteAndHandlesNonAdminGracefully() = runTest {
        val api = mockk<SubsonicApi>()
        val sessionStore = mockk<SessionStore>(relaxed = true)
        val repo = SubsonicRepository(api, sessionStore, MusicFolderSelectionStore())

        coEvery { api.startScan() } returns SubsonicEnvelope(
            ScanStatusResponse(
                status = "ok",
                version = "1.16.1",
                scanStatus = ScanStatusBody(scanning = true, count = 420),
            )
        )
        coEvery { api.getScanStatus() } returnsMany listOf(
            SubsonicEnvelope(
                ScanStatusResponse("ok", "1.16.1", ScanStatusBody(scanning = true, count = 880))
            ),
            SubsonicEnvelope(
                ScanStatusResponse("ok", "1.16.1", ScanStatusBody(scanning = false, count = 1280))
            ),
        )

        val seen = mutableListOf<LibraryScanStatus>()
        val finalStatus = repo.scanAndWait(maxWaitMs = 5_000L, pollIntervalMs = 1L) { seen += it }
        assertFalse(finalStatus.scanning)
        assertEquals(1280, finalStatus.count)
        assertTrue(finalStatus.supported)
        assertEquals(listOf(420, 880, 1280), seen.map { it.count })

        // Non-admin user receives Subsonic code 50: must return supported=false without throwing
        coEvery { api.startScan() } returns SubsonicEnvelope(
            ScanStatusResponse(
                status = "failed",
                version = "1.16.1",
                error = SubsonicError(50, "User is not authorized for the given operation"),
            )
        )
        val nonAdmin = repo.scanAndWait(maxWaitMs = 1_000L, pollIntervalMs = 1L)
        assertFalse(nonAdmin.scanning)
        assertFalse(nonAdmin.supported)
    }
}
