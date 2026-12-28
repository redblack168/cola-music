package com.colamusic.core.common

/**
 * Triggers a background refresh of the local Room/FTS album cache so newly
 * imported server items become locally searchable (including Chinese substring
 * and pinyin lookups) right away.
 */
interface LibrarySyncTrigger {
    fun syncNow(replaceExisting: Boolean = true)
}
