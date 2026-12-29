package com.colamusic.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun debugTrackAcceptsNeutralOrDebugApkAndSkipsReleaseApk() {
        val neutralOnly = listOf(
            UpdateChecker.ApkAsset("Cola-Music-0.4.15.apk", "https://example.com/Cola-Music-0.4.15.apk"),
        )
        assertEquals(
            "Cola-Music-0.4.15.apk",
            UpdateChecker.selectApkAsset(neutralOnly, isDebugBuild = true)?.name,
        )

        val mixedAssets = listOf(
            UpdateChecker.ApkAsset("Cola-Music-0.4.16-release.apk", "https://example.com/release.apk"),
            UpdateChecker.ApkAsset("Cola-Music-0.4.16-debug.apk", "https://example.com/debug.apk"),
        )
        assertEquals(
            "Cola-Music-0.4.16-debug.apk",
            UpdateChecker.selectApkAsset(mixedAssets, isDebugBuild = true)?.name,
        )
        assertEquals(
            "Cola-Music-0.4.16-release.apk",
            UpdateChecker.selectApkAsset(mixedAssets, isDebugBuild = false)?.name,
        )

        val releaseOnly = listOf(
            UpdateChecker.ApkAsset("Cola-Music-0.4.16-release.apk", "https://example.com/release.apk"),
        )
        assertNull(UpdateChecker.selectApkAsset(releaseOnly, isDebugBuild = true))
        assertEquals(
            "Cola-Music-0.4.16-release.apk",
            UpdateChecker.selectApkAsset(releaseOnly, isDebugBuild = false)?.name,
        )
    }

    @Test
    fun versionComparisonHandlesDebugSuffixCleanly() {
        assertTrue(UpdateChecker.isNewer("0.4.15", "0.4.14-debug"))
        assertTrue(UpdateChecker.isNewer("0.4.16", "0.4.15-debug"))
        assertFalse(UpdateChecker.isNewer("0.4.15", "0.4.15-debug"))
        assertFalse(UpdateChecker.isNewer("0.4.8", "0.4.14-debug"))
    }
}
