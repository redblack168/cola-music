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

    @Test
    fun navidrome0612HandlesMissingTagsDisplayArtistMultiplePhysicalPathsAndCode70() = runTest {
        val searchJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "type": "navidrome",
                "serverVersion": "0.61.2",
                "openSubsonic": true,
                "searchResult3": {
                  "song": [
                    {
                      "id": "t-1",
                      "displayArtist": "周杰伦",
                      "path": "folderA/周杰伦/01 晴天.flac",
                      "suffix": "flac",
                      "bitDepth": 24,
                      "samplingRate": 96000
                    },
                    {
                      "id": "t-2",
                      "title": "晴天",
                      "artist": "周杰伦",
                      "path": "folderB/downloads/qingtian.mp3",
                      "suffix": "mp3",
                      "bitRate": 320
                    },
                    {
                      "id": "",
                      "title": "broken-entry"
                    }
                  ],
                  "album": [
                    {"id": "a-1", "title": "叶惠美", "displayArtist": "周杰伦"},
                    {"id": "", "name": "missing-id"}
                  ]
                }
              }
            }
        """.trimIndent()
        val scanJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "scanStatus": {
                  "scanning": false,
                  "count": 24860,
                  "folderCount": 1950,
                  "lastScan": "2026-12-28T08:00:00Z"
                }
              }
            }
        """.trimIndent()

        val parsedSearch = json.decodeFromString<SubsonicEnvelope<Search3Response>>(searchJson)
        val parsedScan = json.decodeFromString<SubsonicEnvelope<ScanStatusResponse>>(scanJson)
        assertEquals(24860, parsedScan.response.scanStatus?.count)
        assertEquals(1950, parsedScan.response.scanStatus?.folderCount)

        val api = mockk<SubsonicApi>()
        val sessionStore = mockk<SessionStore>(relaxed = true)
        val repo = SubsonicRepository(api, sessionStore, MusicFolderSelectionStore())
        coEvery { api.search3("晴天", any(), any(), any(), null) } returns parsedSearch
        coEvery { api.getAlbum("deleted-id") } returns SubsonicEnvelope(
            com.colamusic.core.network.dto.AlbumDetailResponse(
                status = "failed",
                version = "1.16.1",
                error = SubsonicError(70, "Requested data was not found"),
            )
        )

        val res = (repo.search("晴天") as Outcome.Success).value
        // Broken blank-ID items skipped; missing title fell back to filename from physical path
        assertEquals(2, res.songs.size)
        assertEquals("01 晴天", res.songs[0].title)
        assertEquals("周杰伦", res.songs[0].artist)
        assertEquals("folderA/周杰伦/01 晴天.flac", res.songs[0].path)
        assertEquals("folderB/downloads/qingtian.mp3", res.songs[1].path)
        assertEquals(1, res.albums.size)
        assertEquals("叶惠美", res.albums[0].name)
        assertEquals("周杰伦", res.albums[0].artist)

        val missingAlbum = repo.albumSongs("deleted-id") as Outcome.Failure
        assertTrue(missingAlbum.error is NoSuchElementException)
    }

    @Test
    fun songByIdCallsGetSongViewAndMapsFullNavidromeSongMetadata() = runTest {
        val songJson = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "song": {
                  "id": "nd-song-777",
                  "title": "晴天",
                  "album": "叶惠美",
                  "albumId": "alb-77",
                  "artist": "周杰伦",
                  "artistId": "art-7",
                  "duration": 269,
                  "bitRate": 2840,
                  "samplingRate": 96000,
                  "bitDepth": 24,
                  "channelCount": 2,
                  "suffix": "flac",
                  "contentType": "audio/flac",
                  "size": 95432100
                }
              }
            }
        """.trimIndent()
        val parsed = json.decodeFromString<SubsonicEnvelope<com.colamusic.core.network.dto.SongDetailResponse>>(songJson)

        val api = mockk<SubsonicApi>()
        val sessionStore = mockk<SessionStore>(relaxed = true)
        val repo = SubsonicRepository(api, sessionStore, MusicFolderSelectionStore())
        coEvery { api.getSong("nd-song-777") } returns parsed
        coEvery { api.getSong("missing-song") } returns SubsonicEnvelope(
            com.colamusic.core.network.dto.SongDetailResponse(
                status = "failed",
                version = "1.16.1",
                error = SubsonicError(70, "Song not found"),
            ),
        )

        val song = (repo.songById("nd-song-777") as Outcome.Success).value
        assertEquals("nd-song-777", song.id)
        assertEquals("晴天", song.title)
        assertEquals("周杰伦", song.artist)
        assertEquals("flac", song.suffix)
        assertEquals(24, song.bitDepth)
        assertEquals(96_000, song.sampleRate)
        assertEquals(2, song.channelCount)
        assertEquals(95_432_100L, song.size)
        coVerify(exactly = 1) { api.getSong("nd-song-777") }

        val missing = repo.songById("missing-song") as Outcome.Failure
        assertTrue(missing.error is NoSuchElementException)
    }
}
