package com.colamusic

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.colamusic.core.common.Outcome
import com.colamusic.core.network.bridge.StagedTorrentFile
import com.colamusic.core.network.bridge.TorrentFileReader
import com.colamusic.core.network.bridge.TorrentHandoffBatch
import com.colamusic.core.network.bridge.TorrentHandoffInbox
import com.colamusic.core.network.bridge.TorrentIntentValidator
import com.colamusic.core.player.MusicService
import com.colamusic.core.player.PlayerController
import com.colamusic.core.ui.ProvideAdaptiveLayout
import com.colamusic.ui.AppearanceMode
import com.colamusic.ui.ColaPalette
import com.colamusic.ui.ColaTheme
import com.colamusic.ui.ThemePreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var themePrefs: ThemePreferences
    @Inject lateinit var playerController: PlayerController
    @Inject lateinit var torrentHandoffInbox: TorrentHandoffInbox

    private val requestNotificationPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* granted or not — foreground playback still works, just no visible notification */ }

    private val openNowPlayingTick = MutableStateFlow(0)
    private val openNowPlayingFlow: StateFlow<Int> = openNowPlayingTick.asStateFlow()

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        maybeRequestNotificationPermission()
        consumeOpenNowPlayingExtra(intent)
        if (savedInstanceState == null) {
            consumeTorrentHandoffIntent(intent)
        }
        playerController.connect()
        setContent {
            val sizeClass = calculateWindowSizeClass(this)
            val palette by themePrefs.palette.collectAsState(initial = ColaPalette.ColaRed)
            val appearance by themePrefs.appearanceMode.collectAsState(initial = AppearanceMode.System)
            val isDark = when (appearance) {
                AppearanceMode.System -> isSystemInDarkTheme()
                AppearanceMode.Dark -> true
                AppearanceMode.Light -> false
            }

            DisposableEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                )
                onDispose {}
            }

            ColaTheme(palette = palette, appearanceMode = appearance) {
                ProvideAdaptiveLayout(widthSizeClass = sizeClass.widthSizeClass) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                        content = { ColaAppContent(openNowPlayingFlow, torrentHandoffInbox.pending) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenNowPlayingExtra(intent)
        consumeTorrentHandoffIntent(intent)
    }

    private fun consumeOpenNowPlayingExtra(intent: Intent?) {
        if (intent?.getBooleanExtra(MusicService.EXTRA_OPEN_NOW_PLAYING, false) == true) {
            intent.removeExtra(MusicService.EXTRA_OPEN_NOW_PLAYING)
            openNowPlayingTick.value = openNowPlayingTick.value + 1
        }
    }

    private fun consumeTorrentHandoffIntent(intent: Intent?) {
        val extracted = TorrentIntentValidator.extractValidatedUris(intent, this) ?: return
        TorrentIntentValidator.clearConsumedIntent(intent)

        lifecycleScope.launch(Dispatchers.IO) {
            val staged = mutableListOf<StagedTorrentFile>()
            val errors = extracted.errors.toMutableList()
            extracted.uris.forEachIndexed { idx, uri ->
                val name = resolveSanitizedDisplayName(uri, fallback = "shared-${idx + 1}.torrent")
                val stream = runCatching { contentResolver.openInputStream(uri) }.getOrNull()
                if (stream == null) {
                    errors.add("$name：无法读取文件")
                    return@forEachIndexed
                }
                when (val readResult = stream.use { TorrentFileReader.readBounded(it) }) {
                    is Outcome.Success -> staged.add(
                        StagedTorrentFile(
                            fileName = name,
                            sizeBytes = readResult.value.size.toLong(),
                            bytes = readResult.value,
                        ),
                    )
                    is Outcome.Failure -> errors.add("$name：${readResult.message ?: "文件无效"}")
                }
            }
            torrentHandoffInbox.publish(files = staged, errors = errors)
        }
    }

    private fun resolveSanitizedDisplayName(uri: Uri, fallback: String): String {
        val raw = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        }.getOrNull()
        val base = raw
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.contains("..") }
        return base ?: fallback
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) requestNotificationPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
private fun ColaAppContent(
    openNowPlayingFlow: StateFlow<Int>,
    pendingTorrentHandoff: StateFlow<TorrentHandoffBatch?>,
) {
    val nav = rememberNavController()
    ColaNavGraph(nav, openNowPlayingFlow, pendingTorrentHandoff)
}
