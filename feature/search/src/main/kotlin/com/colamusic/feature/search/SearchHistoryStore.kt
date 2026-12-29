package com.colamusic.feature.search

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

private val Context.searchHistoryStore by preferencesDataStore(name = "cola_search_history")

/**
 * Durable search history store backed by Preferences DataStore.
 *
 * Guarantees:
 * - Single-row deletes and clear-all durably remove entries (case-insensitive trimmed match;
 *   removes the preference key completely when empty).
 * - Persisted `remember_history` opt-out (default `true`); turning it off immediately clears
 *   stored entries and blocks future recordings across app restarts.
 * - Monotonic [mutationEpoch] prevents late async responses from re-adding entries after a
 *   delete, clear, or opt-out occurred while a search was in flight.
 */
@Singleton
class SearchHistoryStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.searchHistoryStore)

    private val mutationEpoch = AtomicLong(0L)

    val rememberHistory: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_REMEMBER] ?: true
    }

    val recent: Flow<List<String>> = dataStore.data.map { prefs ->
        if (prefs[KEY_REMEMBER] == false) {
            emptyList()
        } else {
            decode(prefs[KEY_RECENT])
        }
    }

    /** Captures the current mutation epoch before launching an async action. */
    fun currentEpoch(): Long = mutationEpoch.get()

    /**
     * Records a deliberate user search query. Skipped if [expectedEpoch] is stale (indicating
     * a delete/clear/opt-out occurred since the action started) or if history recording is disabled.
     */
    suspend fun record(query: String, expectedEpoch: Long? = null) {
        val q = query.trim().replace(SEP, " ")
        if (q.isEmpty()) return
        if (expectedEpoch != null && expectedEpoch != mutationEpoch.get()) return
        dataStore.edit { prefs ->
            if (expectedEpoch != null && expectedEpoch != mutationEpoch.get()) return@edit
            if (prefs[KEY_REMEMBER] == false) return@edit
            val existing = decode(prefs[KEY_RECENT])
            val next = (listOf(q) + existing.filterNot { it.equals(q, ignoreCase = true) })
                .take(MAX_ENTRIES)
            prefs[KEY_RECENT] = next.joinToString(SEP)
        }
    }

    suspend fun remove(query: String) {
        val target = query.trim()
        mutationEpoch.incrementAndGet()
        dataStore.edit { prefs ->
            val existing = decode(prefs[KEY_RECENT])
            val remaining = existing.filterNot { it.equals(target, ignoreCase = true) }
            if (remaining.isEmpty()) {
                prefs.remove(KEY_RECENT)
            } else {
                prefs[KEY_RECENT] = remaining.joinToString(SEP)
            }
        }
    }

    suspend fun clear() {
        mutationEpoch.incrementAndGet()
        dataStore.edit { prefs ->
            prefs.remove(KEY_RECENT)
        }
    }

    suspend fun setRememberHistory(enabled: Boolean) {
        mutationEpoch.incrementAndGet()
        dataStore.edit { prefs ->
            prefs[KEY_REMEMBER] = enabled
            if (!enabled) {
                prefs.remove(KEY_RECENT)
            }
        }
    }

    private fun decode(raw: String?): List<String> =
        raw.orEmpty()
            .split(SEP)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    private companion object {
        val KEY_RECENT = stringPreferencesKey("recent_queries")
        val KEY_REMEMBER = booleanPreferencesKey("remember_history")
        const val SEP = "\u001F"
        const val MAX_ENTRIES = 10
    }
}
