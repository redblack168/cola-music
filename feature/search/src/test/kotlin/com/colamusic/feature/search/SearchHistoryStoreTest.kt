package com.colamusic.feature.search

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SearchHistoryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun openStore(file: File): Pair<SearchHistoryStore, CompletableJob> {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        return SearchHistoryStore(ds) to job
    }

    @Test
    fun recordDedupesCaseInsensitivelyKeepsMostRecentFirstAndCapsAtTen() = runBlocking {
        val file = File(tempFolder.newFolder(), "hist_order.preferences_pb")
        val (store, job) = openStore(file)
        try {
            for (i in 1..12) {
                store.record("Query $i")
            }
            val list = store.recent.first()
            assertEquals(10, list.size)
            assertEquals("Query 12", list.first())
            assertEquals("Query 3", list.last())

            // Re-recording existing entry with different case moves it to top without duplicate
            store.record("  query 5  ")
            val reordered = store.recent.first()
            assertEquals(10, reordered.size)
            assertEquals("query 5", reordered.first())
            assertEquals(1, reordered.count { it.equals("query 5", ignoreCase = true) })
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun singleRowDeleteAndClearAllPersistAcrossFreshLaunch() = runBlocking {
        val dir = tempFolder.newFolder()
        val file1 = File(dir, "hist_delete_1.preferences_pb")
        val (store1, job1) = openStore(file1)
        try {
            store1.record("周杰伦")
            store1.record("Jay Chou")
            store1.record("叶惠美")
            assertEquals(listOf("叶惠美", "Jay Chou", "周杰伦"), store1.recent.first())

            // Case-insensitive trimmed single-row delete
            store1.remove("  jay chou ")
            assertEquals(listOf("叶惠美", "周杰伦"), store1.recent.first())
        } finally {
            job1.cancelAndJoin()
        }

        // Copy persisted DataStore file to a fresh path to simulate a clean cold process start
        val file2 = File(dir, "hist_delete_2.preferences_pb")
        file1.copyTo(file2, overwrite = true)
        val (store2, job2) = openStore(file2)
        try {
            assertEquals(listOf("叶惠美", "周杰伦"), store2.recent.first())
            store2.clear()
            assertTrue(store2.recent.first().isEmpty())
        } finally {
            job2.cancelAndJoin()
        }

        // Third fresh launch still empty
        val file3 = File(dir, "hist_delete_3.preferences_pb")
        file2.copyTo(file3, overwrite = true)
        val (store3, job3) = openStore(file3)
        try {
            assertTrue(store3.recent.first().isEmpty())
        } finally {
            job3.cancelAndJoin()
        }
    }

    @Test
    fun optOutClearsHistoryBlocksRecordingAndPersistsAcrossFreshLaunch() = runBlocking {
        val dir = tempFolder.newFolder()
        val file1 = File(dir, "hist_optout_1.preferences_pb")
        val (store1, job1) = openStore(file1)
        try {
            assertTrue(store1.rememberHistory.first())
            store1.record("晴天")
            assertEquals(listOf("晴天"), store1.recent.first())

            store1.setRememberHistory(false)
            assertFalse(store1.rememberHistory.first())
            assertTrue(store1.recent.first().isEmpty())

            // Recording while opted out is ignored
            store1.record("夜曲")
            assertTrue(store1.recent.first().isEmpty())
        } finally {
            job1.cancelAndJoin()
        }

        // Fresh launch remembers opt-out and stays empty
        val file2 = File(dir, "hist_optout_2.preferences_pb")
        file1.copyTo(file2, overwrite = true)
        val (store2, job2) = openStore(file2)
        try {
            assertFalse(store2.rememberHistory.first())
            assertTrue(store2.recent.first().isEmpty())
            store2.record("稻香")
            assertTrue(store2.recent.first().isEmpty())

            // Re-enabling allows recording again
            store2.setRememberHistory(true)
            assertTrue(store2.rememberHistory.first())
            store2.record("七里香")
            assertEquals(listOf("七里香"), store2.recent.first())
        } finally {
            job2.cancelAndJoin()
        }
    }

    @Test
    fun lateRecordWithStaleEpochCannotReAddEntryAfterRemoveOrClear() = runBlocking {
        val file = File(tempFolder.newFolder(), "hist_race.preferences_pb")
        val (store, job) = openStore(file)
        try {
            store.record("晴天")
            val epochBeforeRemove = store.currentEpoch()

            // User deletes entry while an older search is still in flight
            store.remove("晴天")
            assertTrue(store.recent.first().isEmpty())

            // Late response tries to record with captured epoch -> ignored!
            store.record("晴天", expectedEpoch = epochBeforeRemove)
            assertTrue(store.recent.first().isEmpty())

            // Same protection across clear()
            val epochBeforeClear = store.currentEpoch()
            store.clear()
            store.record("夜曲", expectedEpoch = epochBeforeClear)
            assertTrue(store.recent.first().isEmpty())

            // New deliberate search captures current epoch and succeeds
            val freshEpoch = store.currentEpoch()
            store.record("稻香", expectedEpoch = freshEpoch)
            assertEquals(listOf("稻香"), store.recent.first())
        } finally {
            job.cancelAndJoin()
        }
    }
}
