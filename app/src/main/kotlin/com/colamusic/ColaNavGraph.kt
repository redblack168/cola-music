package com.colamusic

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.colamusic.core.ui.LocalWidthSizeClass
import com.colamusic.core.ui.isMediumOrWider
import com.colamusic.feature.auth.LoginScreen
import com.colamusic.feature.auth.SessionGateViewModel
import com.colamusic.feature.downloads.DownloadsScreen
import com.colamusic.feature.home.HomeScreen
import com.colamusic.feature.library.AlbumDetailScreen
import com.colamusic.feature.library.ArtistDetailScreen
import com.colamusic.feature.library.LibraryScreen
import com.colamusic.feature.library.PlaylistDetailScreen
import com.colamusic.feature.player.NowPlayingScreen
import com.colamusic.feature.search.SearchScreen
import com.colamusic.feature.settings.BridgeSettingsScreen
import com.colamusic.feature.settings.DiagnosticsScreen
import com.colamusic.feature.settings.SettingsScreen
import com.colamusic.ui.LanguagePickerScreen
import com.colamusic.ui.MiniPlayerBar
import com.colamusic.ui.ThemePickerScreen
import com.colamusic.core.network.bridge.TorrentHandoffBatch
import com.colamusic.update.UpdateDialog
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop

object Routes {
    const val Login = "login"
    const val Home = "home"
    const val Library = "library"
    const val Search = "search"
    const val Settings = "settings"
    const val NowPlaying = "now_playing"
    const val Diagnostics = "diagnostics"
    const val Downloads = "downloads"
    const val Theme = "theme"
    const val Language = "language"
    const val Bridge = "bridge"
    const val Album = "album/{albumId}"
    const val Artist = "artist/{artistId}?name={name}"
    const val Playlist = "playlist/{playlistId}"
    fun album(id: String) = "album/$id"
    fun artist(id: String, name: String? = null): String =
        "artist/$id" + (name?.let { "?name=${java.net.URLEncoder.encode(it, "UTF-8")}" } ?: "")
    fun playlist(id: String) = "playlist/$id"
}

@Composable
fun ColaNavGraph(
    nav: NavHostController,
    openNowPlayingFlow: StateFlow<Int>? = null,
    pendingTorrentHandoff: StateFlow<TorrentHandoffBatch?>? = null,
) {
    val gate: SessionGateViewModel = hiltViewModel()
    val isLoggedIn by gate.isLoggedIn.collectAsStateWithLifecycle()
    val start = if (isLoggedIn) Routes.Home else Routes.Login

    if (openNowPlayingFlow != null) {
        LaunchedEffect(openNowPlayingFlow, isLoggedIn) {
            if (!isLoggedIn) return@LaunchedEffect
            openNowPlayingFlow.drop(1).collect {
                val current = nav.currentBackStackEntry?.destination?.route
                if (current != Routes.NowPlaying) nav.navigate(Routes.NowPlaying)
            }
        }
    }

    if (pendingTorrentHandoff != null) {
        LaunchedEffect(pendingTorrentHandoff, isLoggedIn) {
            if (!isLoggedIn) return@LaunchedEffect
            pendingTorrentHandoff.collect { batch ->
                if (batch != null) {
                    val current = nav.currentBackStackEntry?.destination?.route
                    if (current != Routes.Search) {
                        nav.navigate(Routes.Search) {
                            launchSingleTop = true
                        }
                    }
                }
            }
        }
    }

    val checkUpdate = remember { mutableStateOf(false) }
    UpdateDialog(
        triggerCheck = checkUpdate.value,
        onTriggerHandled = { checkUpdate.value = false },
    )

    val topLevelRoutes = setOf(Routes.Home, Routes.Library, Routes.Search, Routes.Settings)
    val hideMiniPlayerRoutes = setOf(Routes.Login, Routes.NowPlaying, Routes.Diagnostics)
    val fullBleedRoutes = setOf(Routes.NowPlaying, Routes.Login)

    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showTopLevelNav = route in topLevelRoutes
    val showMiniPlayer = route != null && route !in hideMiniPlayerRoutes
    val useRail = LocalWidthSizeClass.current.isMediumOrWider && showTopLevelNav
    val isFullBleed = route in fullBleedRoutes

    Row(Modifier.fillMaxSize()) {
        if (useRail) {
            ColaNavigationRail(nav, route ?: Routes.Home)
        }

        Scaffold(
            modifier = Modifier.weight(1f),
            contentWindowInsets = if (isFullBleed) WindowInsets(0, 0, 0, 0) else WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (showMiniPlayer || (showTopLevelNav && !useRail)) {
                    Column {
                        if (showMiniPlayer) {
                            MiniPlayerBar(
                                onTap = {
                                    if (route != Routes.NowPlaying) nav.navigate(Routes.NowPlaying)
                                },
                                modifier = if (!showTopLevelNav || useRail) {
                                    Modifier.navigationBarsPadding()
                                } else {
                                    Modifier
                                },
                            )
                        }
                        if (showTopLevelNav && !useRail) {
                            BottomBar(nav, route ?: Routes.Home)
                        }
                    }
                }
            },
        ) { inner ->
            NavHost(
                navController = nav,
                startDestination = start,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (isFullBleed) Modifier else Modifier.padding(inner)),
            ) {
                composable(Routes.Login) {
                    LoginScreen(onLoggedIn = {
                        nav.navigate(Routes.Home) { popUpTo(Routes.Login) { inclusive = true } }
                    })
                }
                composable(Routes.Home) {
                    HomeScreen(
                        onAlbumClick = { album -> nav.navigate(Routes.album(album.id)) },
                        onNowPlayingClick = { nav.navigate(Routes.NowPlaying) },
                    )
                }
                composable(Routes.Library) {
                    LibraryScreen(
                        onAlbumClick = { album -> nav.navigate(Routes.album(album.id)) },
                        onArtistClick = { artist -> nav.navigate(Routes.artist(artist.id, artist.name)) },
                        onPlaylistClick = { pl -> nav.navigate(Routes.playlist(pl.id)) },
                        onNowPlayingClick = { nav.navigate(Routes.NowPlaying) },
                    )
                }
                composable(Routes.Search) {
                    SearchScreen(
                        onOpenNowPlaying = { nav.navigate(Routes.NowPlaying) },
                        onAlbumClick = { nav.navigate(Routes.album(it.id)) },
                        onArtistClick = { nav.navigate(Routes.artist(it.id, it.name)) },
                        onOpenBridgeSettings = { nav.navigate(Routes.Bridge) },
                    )
                }
                composable(Routes.Settings) {
                    SettingsScreen(
                        onLoggedOut = { nav.navigate(Routes.Login) { popUpTo(0) } },
                        onOpenDiagnostics = { nav.navigate(Routes.Diagnostics) },
                        onOpenDownloads = { nav.navigate(Routes.Downloads) },
                        onOpenTheme = { nav.navigate(Routes.Theme) },
                        onOpenLanguage = { nav.navigate(Routes.Language) },
                        onOpenBridge = { nav.navigate(Routes.Bridge) },
                        onCheckForUpdate = { checkUpdate.value = true },
                        allowInAppUpdate = BuildConfig.IN_APP_UPDATER,
                    )
                }
                composable(Routes.Diagnostics) {
                    DiagnosticsScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Downloads) {
                    DownloadsScreen(
                        onBack = { nav.popBackStack() },
                        onOpenNowPlaying = { nav.navigate(Routes.NowPlaying) },
                    )
                }
                composable(Routes.Theme) {
                    ThemePickerScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Language) {
                    LanguagePickerScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.Bridge) {
                    BridgeSettingsScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.NowPlaying) {
                    NowPlayingScreen(
                        onBack = { nav.popBackStack() },
                        onOpenAlbum = { id -> nav.navigate(Routes.album(id)) },
                    )
                }
                composable(
                    route = Routes.Album,
                    arguments = listOf(navArgument("albumId") { type = NavType.StringType }),
                ) {
                    AlbumDetailScreen(
                        onBack = { nav.popBackStack() },
                        onOpenNowPlaying = { nav.navigate(Routes.NowPlaying) },
                    )
                }
                composable(
                    route = Routes.Artist,
                    arguments = listOf(
                        navArgument("artistId") { type = NavType.StringType },
                        navArgument("name") { type = NavType.StringType; nullable = true; defaultValue = null },
                    ),
                ) { entry ->
                    ArtistDetailScreen(
                        artistName = entry.arguments?.getString("name"),
                        onBack = { nav.popBackStack() },
                        onAlbumClick = { nav.navigate(Routes.album(it.id)) },
                    )
                }
                composable(
                    route = Routes.Playlist,
                    arguments = listOf(navArgument("playlistId") { type = NavType.StringType }),
                ) {
                    PlaylistDetailScreen(
                        onBack = { nav.popBackStack() },
                        onOpenNowPlaying = { nav.navigate(Routes.NowPlaying) },
                    )
                }
            }
        }
    }
}

private val navItems = listOf(
    Triple(Routes.Home, Icons.Default.Home, R.string.nav_home),
    Triple(Routes.Library, Icons.Default.LibraryMusic, R.string.nav_library),
    Triple(Routes.Search, Icons.Default.Search, R.string.nav_search),
    Triple(Routes.Settings, Icons.Default.Settings, R.string.nav_settings),
)

private fun NavHostController.navigateTopLevel(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun BottomBar(nav: NavHostController, currentRoute: String) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        navItems.forEach { (route, icon, label) ->
            val text = stringResource(label)
            NavigationBarItem(
                selected = currentRoute == route,
                onClick = { nav.navigateTopLevel(route) },
                icon = { Icon(icon, contentDescription = text) },
                label = { Text(text) },
            )
        }
    }
}

@Composable
private fun ColaNavigationRail(nav: NavHostController, currentRoute: String) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxHeight(),
    ) {
        Spacer(Modifier.weight(1f))
        navItems.forEach { (route, icon, label) ->
            val text = stringResource(label)
            NavigationRailItem(
                selected = currentRoute == route,
                onClick = { nav.navigateTopLevel(route) },
                icon = { Icon(icon, contentDescription = text) },
                label = { Text(text) },
            )
        }
        Spacer(Modifier.weight(1f))
    }
}
