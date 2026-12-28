package com.colamusic

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.colamusic.core.diagnostics.CrashHandler
import com.colamusic.core.diagnostics.EventLog
import com.colamusic.core.network.SessionStore
import com.colamusic.core.network.emby.EmbySessionStore
import com.colamusic.core.network.plex.PlexSessionStore
import com.colamusic.sync.LibrarySyncScheduler
import com.colamusic.ui.LanguagePreferences
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltAndroidApp
class ColaApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var sessionStore: SessionStore
    @Inject lateinit var embySessionStore: EmbySessionStore
    @Inject lateinit var plexSessionStore: PlexSessionStore
    @Inject lateinit var librarySync: LibrarySyncScheduler
    @Inject lateinit var languagePrefs: LanguagePreferences
    @Inject lateinit var eventLog: EventLog

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .build()

    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        createNotificationChannels()
        observeSessionAndSync()
        applyStoredLanguage()
        eventLog.record(EventLog.Level.INFO, "app", "Cola Music v${BuildConfig.VERSION_NAME} started")
    }

    private fun installCrashHandler() {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current !is CrashHandler) {
            Thread.setDefaultUncaughtExceptionHandler(
                CrashHandler(
                    context = this,
                    fallback = current,
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE,
                    eventLog = eventLog,
                )
            )
        }
    }

    private fun applyStoredLanguage() {
        appScope.launch {
            runCatching {
                val lang = languagePrefs.language.first()
                withContext(Dispatchers.Main) {
                    languagePrefs.apply(lang)
                }
            }
        }
    }

    private fun observeSessionAndSync() {
        var lastLoggedIn = false
        combine(
            sessionStore.current,
            embySessionStore.current,
            plexSessionStore.current,
        ) { sub, emby, plex -> sub != null || emby != null || plex != null }
            .onEach { loggedIn ->
                if (loggedIn && !lastLoggedIn) {
                    eventLog.record(EventLog.Level.INFO, "sync", "Session active; scheduling album sync")
                    librarySync.runOnceNow()
                    librarySync.schedulePeriodic()
                }
                lastLoggedIn = loggedIn
            }
            .launchIn(appScope)
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PLAYBACK,
                getString(R.string.notification_channel_playback),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_DOWNLOADS,
                getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_UPDATES,
                getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_HIGH
            )
        )
    }

    companion object {
        const val CHANNEL_PLAYBACK = "cola_playback"
        const val CHANNEL_DOWNLOADS = "cola_downloads"
        const val CHANNEL_UPDATES = "cola_updates"
    }
}
