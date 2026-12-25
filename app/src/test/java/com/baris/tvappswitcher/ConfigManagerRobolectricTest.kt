package com.baris.tvappswitcher

import android.content.Context
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConfigManagerRobolectricTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun testSwitchDelayLabelsWithContext() {
        assertEquals("Manual (Press OK to Switch)", ConfigManager.getSwitchDelayLabel(context, 0))
        assertEquals("1 second", ConfigManager.getSwitchDelayLabel(context, 1))
        assertEquals("3 seconds", ConfigManager.getSwitchDelayLabel(context, 3))

        assertEquals("Manual", ConfigManager.getSwitchDelayShortLabel(context, 0))
        assertEquals("1s", ConfigManager.getSwitchDelayShortLabel(context, 1))
        assertEquals("4s", ConfigManager.getSwitchDelayShortLabel(context, 4))
    }

    @Test
    fun testKeyPreferencesPersistence() {
        assertEquals(KeyEvent.KEYCODE_CHANNEL_UP, ConfigManager.getNextKey(context))
        assertEquals(KeyEvent.KEYCODE_CHANNEL_DOWN, ConfigManager.getPrevKey(context))

        ConfigManager.setNextKey(context, KeyEvent.KEYCODE_PROG_RED)
        ConfigManager.setPrevKey(context, KeyEvent.KEYCODE_PROG_BLUE)

        assertEquals(KeyEvent.KEYCODE_PROG_RED, ConfigManager.getNextKey(context))
        assertEquals(KeyEvent.KEYCODE_PROG_BLUE, ConfigManager.getPrevKey(context))
    }

    @Test
    fun testDockGeometryAndVisualPreferences() {
        assertEquals(100, ConfigManager.getDockScalePercent(context))
        assertEquals(35, ConfigManager.getDockTransparencyPercent(context))
        assertEquals(24, ConfigManager.getDockBottomMarginDp(context))
        assertEquals(0, ConfigManager.getDockBackgroundDimPercent(context))

        ConfigManager.setDockScalePercent(context, 125)
        ConfigManager.setDockTransparencyPercent(context, 50)
        ConfigManager.setDockBottomMarginDp(context, 40)
        ConfigManager.setDockBackgroundDimPercent(context, 20)

        assertEquals(125, ConfigManager.getDockScalePercent(context))
        assertEquals(50, ConfigManager.getDockTransparencyPercent(context))
        assertEquals(40, ConfigManager.getDockBottomMarginDp(context))
        assertEquals(20, ConfigManager.getDockBackgroundDimPercent(context))

        // Clamping boundaries
        ConfigManager.setDockScalePercent(context, 250)
        assertEquals(140, ConfigManager.getDockScalePercent(context))

        ConfigManager.setDockScalePercent(context, 10)
        assertEquals(60, ConfigManager.getDockScalePercent(context))
    }

    @Test
    fun testCustomKeyMappingsPersistence() {
        assertTrue(ConfigManager.getCustomMappings(context).isEmpty())

        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_YELLOW, "com.google.android.youtube.tv")
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_GREEN, "com.spotify.tv.android")

        val mappings = ConfigManager.getCustomMappings(context)
        assertEquals(2, mappings.size)
        assertEquals("com.google.android.youtube.tv", mappings[KeyEvent.KEYCODE_PROG_YELLOW])
        assertEquals("com.spotify.tv.android", mappings[KeyEvent.KEYCODE_PROG_GREEN])

        ConfigManager.removeCustomMapping(context, KeyEvent.KEYCODE_PROG_YELLOW)
        val afterRemove = ConfigManager.getCustomMappings(context)
        assertEquals(1, afterRemove.size)
        assertFalse(afterRemove.containsKey(KeyEvent.KEYCODE_PROG_YELLOW))
        assertTrue(afterRemove.containsKey(KeyEvent.KEYCODE_PROG_GREEN))
    }

    @Test
    fun testCustomAppOrderPersistence() {
        val testOrder = listOf("com.netflix.ninja", "com.google.android.youtube.tv", "com.spotify.tv.android")
        ConfigManager.setCustomAppOrder(context, testOrder)

        val retrieved = ConfigManager.getCustomAppOrder(context)
        assertEquals(testOrder, retrieved)
    }

    @Test
    fun testEnabledPackagesPersistence() {
        val enabledSet = setOf("com.netflix.ninja", "com.google.android.youtube.tv")
        ConfigManager.setEnabledPackages(context, enabledSet)

        val retrieved = ConfigManager.getEnabledPackages(context)
        assertEquals(enabledSet, retrieved)
    }

    @Test
    fun testRecencyRecording() {
        assertTrue(ConfigManager.getAppRecency(context).isEmpty())

        ConfigManager.recordAppUsed(context, "com.netflix.ninja")
        val recency = ConfigManager.getAppRecency(context)
        assertEquals(1, recency.size)
        assertTrue(recency.containsKey("com.netflix.ninja"))
        assertTrue(recency["com.netflix.ninja"]!! > 0L)
    }

    @Test
    fun testTogglesPersistence() {
        assertTrue(ConfigManager.isSoundEffectsEnabled(context))
        assertTrue(ConfigManager.isCountdownBarEnabled(context))
        assertTrue(ConfigManager.isShowAppNameEnabled(context))
        assertFalse(ConfigManager.isSingleKeyMode(context))

        ConfigManager.setSoundEffectsEnabled(context, false)
        ConfigManager.setCountdownBarEnabled(context, false)
        ConfigManager.setShowAppNameEnabled(context, false)
        ConfigManager.setSingleKeyMode(context, true)

        assertFalse(ConfigManager.isSoundEffectsEnabled(context))
        assertFalse(ConfigManager.isCountdownBarEnabled(context))
        assertFalse(ConfigManager.isShowAppNameEnabled(context))
        assertTrue(ConfigManager.isSingleKeyMode(context))
    }

    @Test
    fun testCustomMappingsCacheHitsAndWriteThrough() {
        ConfigManager.clearCacheForTesting()
        ConfigManager
            .getPrefs(context)
            .edit()
            .putString(
                "custom_mappings",
                """{"${KeyEvent.KEYCODE_PROG_RED}":"com.netflix.ninja"}""",
            ).commit()

        val firstRead = ConfigManager.getCustomMappings(context)
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_RED to "com.netflix.ninja"), firstRead)
        assertEquals(1, ConfigManager.customMappingsDecodeCount)

        // Repeated reads should hit the in-memory cache without re-decoding JSON
        repeat(50) {
            assertEquals(firstRead, ConfigManager.getCustomMappings(context))
        }
        assertEquals(1, ConfigManager.customMappingsDecodeCount)

        // Write-through updates should update both cache and SharedPreferences without re-decoding
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_BLUE, "com.google.android.youtube.tv")
        val afterSave = ConfigManager.getCustomMappings(context)
        assertEquals(2, afterSave.size)
        assertEquals("com.google.android.youtube.tv", afterSave[KeyEvent.KEYCODE_PROG_BLUE])
        assertEquals(1, ConfigManager.customMappingsDecodeCount)

        ConfigManager.removeCustomMappings(context, listOf(KeyEvent.KEYCODE_PROG_RED))
        val afterRemove = ConfigManager.getCustomMappings(context)
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_BLUE to "com.google.android.youtube.tv"), afterRemove)
        assertEquals(1, ConfigManager.customMappingsDecodeCount)

        // Clearing cache and re-reading should restore the persisted state from SharedPreferences
        ConfigManager.clearCacheForTesting()
        val reloaded = ConfigManager.getCustomMappings(context)
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_BLUE to "com.google.android.youtube.tv"), reloaded)
        assertEquals(1, ConfigManager.customMappingsDecodeCount)

        // Clearing SharedPreferences directly should invalidate cached state
        ConfigManager.getPrefs(context).edit().clear().commit()
        assertTrue(ConfigManager.getCustomMappings(context).isEmpty())
    }

    @Test
    fun testCustomAppOrderCacheHitsAndInvalidation() {
        ConfigManager.clearCacheForTesting()
        val initialOrder = listOf("com.netflix.ninja", "com.spotify.tv.android")
        ConfigManager.setCustomAppOrder(context, initialOrder)

        assertEquals(initialOrder, ConfigManager.getCustomAppOrder(context))
        assertEquals(0, ConfigManager.customAppOrderDecodeCount)

        // Cold read from SharedPreferences decodes once, subsequent reads hit cache
        ConfigManager.clearCacheForTesting()
        assertEquals(initialOrder, ConfigManager.getCustomAppOrder(context))
        assertEquals(1, ConfigManager.customAppOrderDecodeCount)
        repeat(25) {
            assertEquals(initialOrder, ConfigManager.getCustomAppOrder(context))
        }
        assertEquals(1, ConfigManager.customAppOrderDecodeCount)

        // Direct SharedPreferences clear invalidates cache
        ConfigManager.getPrefs(context).edit().clear().commit()
        assertTrue(ConfigManager.getCustomAppOrder(context).isEmpty())
    }

    @Test
    fun testRecordAppUsedImmediateVisibilityAndAsyncFlush() {
        ConfigManager.clearCacheForTesting()
        ConfigManager.recencyFlushDelayMs = 60_000L

        ConfigManager.recordAppUsed(context, "com.netflix.ninja")
        ConfigManager.recordAppUsed(context, "com.google.android.youtube.tv")
        ConfigManager.recordAppUsed(context, "com.spotify.tv.android")

        // Readers see fresh timestamps immediately from the in-memory cache
        val immediate = ConfigManager.getAppRecency(context)
        assertEquals(3, immediate.size)
        assertTrue(immediate["com.netflix.ninja"]!! > 0L)
        assertTrue(immediate["com.google.android.youtube.tv"]!! > 0L)
        assertTrue(immediate["com.spotify.tv.android"]!! > 0L)
        assertEquals(0, ConfigManager.appRecencyDecodeCount)

        // Flush coalesced background write and verify persistence after cache reset
        ConfigManager.flushRecencyWritesForTesting()
        val persistedRaw = ConfigManager.getPrefs(context).getString("app_recency_timestamps", null)
        assertTrue(!persistedRaw.isNullOrBlank())

        ConfigManager.clearCacheForTesting()
        val reloaded = ConfigManager.getAppRecency(context)
        assertEquals(immediate, reloaded)
        assertEquals(1, ConfigManager.appRecencyDecodeCount)
    }

    @Test
    fun testConcurrentConfigReadsAndWrites() {
        ConfigManager.clearCacheForTesting()
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val writerThread =
            Thread {
                try {
                    for (i in 1..100) {
                        ConfigManager.saveCustomMapping(context, 200 + (i % 5), "com.example.app$i")
                        ConfigManager.setCustomAppOrder(context, listOf("com.example.app$i", "com.example.other"))
                        ConfigManager.recordAppUsed(context, "com.example.app$i")
                        if (i % 10 == 0) {
                            ConfigManager.removeCustomMappings(context, listOf(200))
                        }
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }
        val readerThread =
            Thread {
                try {
                    for (i in 1..200) {
                        ConfigManager.getCustomMappings(context).entries.forEach { _ -> }
                        ConfigManager.getCustomAppOrder(context).forEach { _ -> }
                        ConfigManager.getAppRecency(context).entries.forEach { _ -> }
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }

        writerThread.start()
        readerThread.start()
        writerThread.join(5_000L)
        readerThread.join(5_000L)
        ConfigManager.flushRecencyWritesForTesting()

        assertTrue("Unexpected concurrency errors: $errors", errors.isEmpty())
    }

    @Test
    fun testExcludedKeyPackagesCachePersistenceInvalidationAndLookup() {
        ConfigManager.clearCacheForTesting()

        // Default is empty and null/blank lookups are safe
        assertTrue(ConfigManager.getExcludedKeyPackages(context).isEmpty())
        assertFalse(ConfigManager.isPackageKeyExcluded(context, null))
        assertFalse(ConfigManager.isPackageKeyExcluded(context, ""))
        assertFalse(ConfigManager.isPackageKeyExcluded(context, "com.livetv.iptv"))
        assertEquals(0, ConfigManager.excludedKeyPackagesDecodeCount)

        // Write-through updates cache immediately without JSON decode
        val initialExcluded = setOf("com.livetv.iptv", "com.retro.game")
        ConfigManager.setExcludedKeyPackages(context, initialExcluded)
        assertEquals(initialExcluded, ConfigManager.getExcludedKeyPackages(context))
        assertTrue(ConfigManager.isPackageKeyExcluded(context, "com.livetv.iptv"))
        assertTrue(ConfigManager.isPackageKeyExcluded(context, "com.retro.game"))
        assertFalse(ConfigManager.isPackageKeyExcluded(context, "com.netflix.ninja"))
        assertEquals(0, ConfigManager.excludedKeyPackagesDecodeCount)

        // Cold read after cache clear decodes once; subsequent hot-path lookups hit cache
        ConfigManager.clearCacheForTesting()
        assertEquals(initialExcluded, ConfigManager.getExcludedKeyPackages(context))
        assertEquals(1, ConfigManager.excludedKeyPackagesDecodeCount)
        repeat(50) {
            assertTrue(ConfigManager.isPackageKeyExcluded(context, "com.livetv.iptv"))
            assertFalse(ConfigManager.isPackageKeyExcluded(context, "com.netflix.ninja"))
        }
        assertEquals(1, ConfigManager.excludedKeyPackagesDecodeCount)

        // External SharedPreferences write invalidates cache and triggers reload
        ConfigManager
            .getPrefs(context)
            .edit()
            .putString("excluded_key_packages", """["com.plexapp.android"]""")
            .commit()
        assertTrue(ConfigManager.isPackageKeyExcluded(context, "com.plexapp.android"))
        assertFalse(ConfigManager.isPackageKeyExcluded(context, "com.livetv.iptv"))
        assertEquals(2, ConfigManager.excludedKeyPackagesDecodeCount)

        // Direct SharedPreferences clear invalidates cache
        ConfigManager.getPrefs(context).edit().clear().commit()
        assertTrue(ConfigManager.getExcludedKeyPackages(context).isEmpty())
        assertFalse(ConfigManager.isPackageKeyExcluded(context, "com.plexapp.android"))

        // Corrupted JSON falls back safely to emptySet
        ConfigManager
            .getPrefs(context)
            .edit()
            .putString("excluded_key_packages", "not-valid-json")
            .commit()
        assertTrue(ConfigManager.getExcludedKeyPackages(context).isEmpty())
    }

    @Test
    fun testExcludedKeyPackagesIndependentFromEnabledPackages() {
        ConfigManager.clearCacheForTesting()
        val enabledDockApps = setOf("com.livetv.iptv", "com.netflix.ninja")
        val excludedKeyApps = setOf("com.livetv.iptv")

        ConfigManager.setEnabledPackages(context, enabledDockApps)
        ConfigManager.setExcludedKeyPackages(context, excludedKeyApps)

        assertEquals(enabledDockApps, ConfigManager.getEnabledPackages(context))
        assertEquals(excludedKeyApps, ConfigManager.getExcludedKeyPackages(context))
        assertTrue(ConfigManager.isPackageKeyExcluded(context, "com.livetv.iptv"))
        assertFalse(ConfigManager.isPackageKeyExcluded(context, "com.netflix.ninja"))

        // Clearing excluded key packages does not touch dock visibility
        ConfigManager.setExcludedKeyPackages(context, emptySet())
        assertEquals(enabledDockApps, ConfigManager.getEnabledPackages(context))
        assertTrue(ConfigManager.getExcludedKeyPackages(context).isEmpty())
    }
}
