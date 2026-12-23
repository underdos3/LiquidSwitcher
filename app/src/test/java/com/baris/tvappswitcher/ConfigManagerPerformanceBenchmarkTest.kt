package com.baris.tvappswitcher

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
class ConfigManagerPerformanceBenchmarkTest {
    private lateinit var context: Context
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConfigManager.clearCacheForTesting()
        ConfigManager.getPrefs(context).edit().clear().commit()
    }

    @Test
    fun benchmarkGetCustomMappingsBeforeAndAfter() {
        val mappings = (1..25).associate { i -> (100 + i) to "com.example.tv.app$i" }
        val prefs = ConfigManager.getPrefs(context)
        prefs.edit().putString("custom_mappings", json.encodeToString(mappings)).commit()

        // Warmup
        repeat(100) {
            val raw = prefs.getString("custom_mappings", null)!!
            json.decodeFromString<Map<Int, String>>(raw)
            ConfigManager.getCustomMappings(context)
        }

        val iterations = 2_000
        val beforeNs =
            measureNanoTime {
                repeat(iterations) {
                    val raw = prefs.getString("custom_mappings", null)!!
                    val decoded = json.decodeFromString<Map<Int, String>>(raw)
                    assertEquals(25, decoded.size)
                }
            }
        val afterNs =
            measureNanoTime {
                repeat(iterations) {
                    val cached = ConfigManager.getCustomMappings(context)
                    assertEquals(25, cached.size)
                }
            }

        println("getCustomMappings ($iterations iters): before=${beforeNs / 1_000_000.0}ms, after=${afterNs / 1_000_000.0}ms")
        assertTrue(
            "Expected cached getCustomMappings ($afterNs ns) to be faster than uncached JSON decode ($beforeNs ns)",
            afterNs < beforeNs,
        )
    }

    @Test
    fun benchmarkRecordAppUsedBeforeAndAfter() {
        val prefs = ConfigManager.getPrefs(context)
        val initial = (1..40).associate { i -> "com.example.app$i" to (1_000L + i) }
        val initialJson = json.encodeToString(initial)
        prefs.edit().putString("app_recency_timestamps", initialJson).commit()

        // Warmup
        repeat(20) { i ->
            val raw = prefs.getString("app_recency_timestamps", null)!!
            val map = json.decodeFromString<Map<String, Long>>(raw).toMutableMap()
            map["com.example.app${i % 40 + 1}"] = System.currentTimeMillis()
            prefs.edit().putString("app_recency_timestamps", json.encodeToString(map)).apply()
        }

        val iterations = 500
        val beforeNs =
            measureNanoTime {
                repeat(iterations) { i ->
                    val raw = prefs.getString("app_recency_timestamps", null)!!
                    val map = json.decodeFromString<Map<String, Long>>(raw).toMutableMap()
                    map["com.example.app${i % 40 + 1}"] = System.currentTimeMillis()
                    prefs.edit().putString("app_recency_timestamps", json.encodeToString(map)).apply()
                }
            }

        ConfigManager.clearCacheForTesting()
        prefs.edit().putString("app_recency_timestamps", initialJson).commit()
        // Prime cache
        ConfigManager.getAppRecency(context)

        val afterNs =
            measureNanoTime {
                repeat(iterations) { i ->
                    ConfigManager.recordAppUsed(context, "com.example.app${i % 40 + 1}")
                }
            }
        ConfigManager.flushRecencyWritesForTesting()

        println("recordAppUsed ($iterations iters): before=${beforeNs / 1_000_000.0}ms, after=${afterNs / 1_000_000.0}ms")
        assertTrue(
            "Expected async cached recordAppUsed ($afterNs ns) to be faster than synchronous decode+encode ($beforeNs ns)",
            afterNs < beforeNs,
        )
    }

    @Test
    fun benchmarkCustomSortBeforeAndAfter() {
        val appCount = 400
        val customOrder = (0 until appCount).map { i -> "com.example.app$i" }.reversed()
        val apps = (0 until appCount).map { i -> AppInfo("App $i", "com.example.app$i", null) }

        ConfigManager.setCustomAppOrder(context, customOrder)
        ConfigManager.setSortMode(context, ConfigManager.SortMode.CUSTOM)

        // Verify identical sort order between baseline indexOf and indexed ConfigManager.sortApps
        val baselineSorted =
            apps.sortedWith(
                compareBy<AppInfo> {
                    val idx = customOrder.indexOf(it.packageName)
                    if (idx >= 0) idx else Int.MAX_VALUE
                }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
        val optimizedSorted = ConfigManager.sortApps(context, apps)
        assertEquals(baselineSorted.map { it.packageName }, optimizedSorted.map { it.packageName })

        // Warmup
        repeat(5) {
            apps.sortedWith(
                compareBy<AppInfo> {
                    val idx = customOrder.indexOf(it.packageName)
                    if (idx >= 0) idx else Int.MAX_VALUE
                }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
            ConfigManager.sortApps(context, apps)
        }

        val iterations = 50
        val beforeNs =
            measureNanoTime {
                repeat(iterations) {
                    apps.sortedWith(
                        compareBy<AppInfo> {
                            val idx = customOrder.indexOf(it.packageName)
                            if (idx >= 0) idx else Int.MAX_VALUE
                        }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                    )
                }
            }
        val afterNs =
            measureNanoTime {
                repeat(iterations) {
                    ConfigManager.sortApps(context, apps)
                }
            }

        println("SortMode.CUSTOM ($appCount apps x $iterations iters): before=${beforeNs / 1_000_000.0}ms, after=${afterNs / 1_000_000.0}ms")
        assertTrue(
            "Expected indexed SortMode.CUSTOM ($afterNs ns) to be faster than O(N^2 log N) indexOf ($beforeNs ns)",
            afterNs < beforeNs,
        )
    }
}
