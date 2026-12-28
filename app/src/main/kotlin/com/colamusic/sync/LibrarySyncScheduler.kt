package com.colamusic.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.colamusic.core.common.LibrarySyncTrigger
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibrarySyncScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : LibrarySyncTrigger {
    private val wm = WorkManager.getInstance(context)

    override fun syncNow(replaceExisting: Boolean) = runOnceNow(replaceExisting)

    fun runOnceNow(replaceExisting: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<AlbumSyncWorker>()
            .setConstraints(netConstraints())
            .build()
        wm.enqueueUniqueWork(
            AlbumSyncWorker.UNIQUE_NAME,
            if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            req,
        )
    }

    fun schedulePeriodic() {
        val req = PeriodicWorkRequestBuilder<AlbumSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(netConstraints())
            .build()
        wm.enqueueUniquePeriodicWork(
            AlbumSyncWorker.UNIQUE_NAME + ".periodic",
            ExistingPeriodicWorkPolicy.KEEP,
            req,
        )
    }

    private fun netConstraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LibrarySyncModule {
    @Binds
    abstract fun bindLibrarySyncTrigger(impl: LibrarySyncScheduler): LibrarySyncTrigger
}
