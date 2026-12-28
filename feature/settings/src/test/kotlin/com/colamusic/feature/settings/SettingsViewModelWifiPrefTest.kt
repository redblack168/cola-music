package com.colamusic.feature.settings

import com.colamusic.core.download.DownloadPreferences
import com.colamusic.core.lyrics.LyricsPreferences
import com.colamusic.core.model.QualityPolicy
import com.colamusic.core.network.ActiveServerPreferences
import com.colamusic.core.network.MusicServerRepository
import com.colamusic.core.network.ServerType
import com.colamusic.core.network.SessionStore
import com.colamusic.core.network.bridge.BridgeConfig
import com.colamusic.core.network.bridge.BridgeConfigStore
import com.colamusic.core.network.emby.EmbySessionStore
import com.colamusic.core.network.plex.PlexSessionStore
import com.colamusic.core.player.LyricNotificationPreferences
import com.colamusic.core.player.PlayerPreferences
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelWifiPrefTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun wifiOnlyToggleReadsAndWritesDownloadPreferencesSingleSourceOfTruth() = runTest(testDispatcher) {
        val wifiFlow = MutableStateFlow(true)
        val downloadPrefs = mockk<DownloadPreferences>(relaxed = true)
        every { downloadPrefs.wifiOnly } returns wifiFlow

        val playerPrefs = mockk<PlayerPreferences>(relaxed = true)
        every { playerPrefs.policy } returns MutableStateFlow(QualityPolicy.Original)
        every { playerPrefs.allowMobileOriginal } returns MutableStateFlow(false)

        val lyricsPrefs = mockk<LyricsPreferences>(relaxed = true)
        every { lyricsPrefs.navidromeEnabled } returns MutableStateFlow(true)
        every { lyricsPrefs.lrclibEnabled } returns MutableStateFlow(true)
        every { lyricsPrefs.neteaseEnabled } returns MutableStateFlow(false)
        every { lyricsPrefs.qqEnabled } returns MutableStateFlow(false)

        val lyricNotifPrefs = mockk<LyricNotificationPreferences>(relaxed = true)
        every { lyricNotifPrefs.enabled } returns MutableStateFlow(false)

        val activeServer = mockk<ActiveServerPreferences>(relaxed = true)
        every { activeServer.active } returns MutableStateFlow(ServerType.Subsonic)

        val sessionStore = mockk<SessionStore>(relaxed = true)
        every { sessionStore.current } returns MutableStateFlow(null)

        val embyStore = mockk<EmbySessionStore>(relaxed = true)
        every { embyStore.current } returns MutableStateFlow(null)

        val plexStore = mockk<PlexSessionStore>(relaxed = true)
        every { plexStore.current } returns MutableStateFlow(null)

        val bridgeStore = mockk<BridgeConfigStore>(relaxed = true)
        every { bridgeStore.config } returns MutableStateFlow(BridgeConfig())

        val vm = SettingsViewModel(
            sessionStore = sessionStore,
            embySessionStore = embyStore,
            plexSessionStore = plexStore,
            activeServer = activeServer,
            bridgeConfigStore = bridgeStore,
            repo = mockk<MusicServerRepository>(relaxed = true),
            prefs = playerPrefs,
            downloadPrefs = downloadPrefs,
            lyricsPrefs = lyricsPrefs,
            lyricNotifPrefs = lyricNotifPrefs,
        )

        advanceUntilIdle()
        assertTrue(vm.state.value.wifiOnlyCache)

        vm.setWifiOnlyCache(false)
        advanceUntilIdle()
        coVerify(exactly = 1) { downloadPrefs.setWifiOnly(false) }

        wifiFlow.value = false
        advanceUntilIdle()
        assertFalse(vm.state.value.wifiOnlyCache)
    }
}
