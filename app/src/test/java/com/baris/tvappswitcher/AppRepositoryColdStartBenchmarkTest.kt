package com.baris.tvappswitcher

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.baris.tvappswitcher.dialogs.AppSelectionDialog
import com.baris.tvappswitcher.dialogs.AppVisibilityDialog
import com.baris.tvappswitcher.dialogs.ExcludedAppsDialog
import com.baris.tvappswitcher.dialogs.ReorderAppsDialog
import com.baris.tvappswitcher.dialogs.clearPendingDialogRequestsForTesting
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
class AppRepositoryColdStartBenchmarkTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearPendingDialogRequestsForTesting()
        ShadowDialog.reset()
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
        ConfigManager.getPrefs(context).edit().clear().commit()
    }

    @After
    fun tearDown() {
        clearPendingDialogRequestsForTesting()
        ShadowDialog.reset()
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
    }

    @Suppress("DEPRECATION")
    private fun registerFakeApp(
        pkg: String,
        activityName: String,
        appLabel: String,
        rawLabel: String,
        leanback: Boolean,
    ) {
        val appInfo =
            ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = appLabel
            }
        val actInfo =
            ActivityInfo().apply {
                packageName = pkg
                name = activityName
                applicationInfo = appInfo
            }
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo = actInfo
                nonLocalizedLabel = rawLabel
            }

        val intent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(if (leanback) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
            }
        shadowOf(context.packageManager).addResolveInfoForIntent(intent, resolveInfo)
    }

    private fun populateInstalledPackages(
        leanbackCount: Int,
        standardCount: Int,
        oemExcludedCount: Int,
    ) {
        for (i in 1..leanbackCount) {
            registerFakeApp(
                pkg = "com.example.tv.leanback$i",
                activityName = "com.example.tv.leanback$i.MainActivity",
                appLabel = "TV App $i",
                rawLabel = "TV App $i Activity",
                leanback = true,
            )
        }
        for (i in 1..standardCount) {
            registerFakeApp(
                pkg = "com.example.tv.standard$i",
                activityName = "com.example.tv.standard$i.LauncherActivity",
                appLabel = "Standard App $i",
                rawLabel = "Standard App $i Activity",
                leanback = false,
            )
        }
        for (i in 1..oemExcludedCount) {
            registerFakeApp(
                pkg = "com.oem.factorymenu.stub$i",
                activityName = "com.oem.factorymenu.stub$i.StubActivity",
                appLabel = "OEM Stub $i",
                rawLabel = "OEM Stub $i",
                leanback = true,
            )
        }
    }

    @Test
    fun coldStartMainActivityRunsSingleBackgroundScanAndBuildsPreviewOnce() {
        populateInstalledPackages(
            leanbackCount = 50,
            standardCount = 15,
            oemExcludedCount = 5,
        )

        val scanStarted = CountDownLatch(1)
        val allowScanToProceed = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScanToProceed.await(5, TimeUnit.SECONDS)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()

        assertTrue("Background scan should have started during onCreate()", scanStarted.await(5, TimeUnit.SECONDS))
        assertFalse("Cold start must return before background scan completes", AppRepository.hasCachedApps())
        assertEquals("Cold start must run zero synchronous scans on main thread", 0, AppRepository.mainThreadScanCount.get())
        assertEquals("Preview must not be built before initial scan completes", 0, activity.inlinePreviewRebuildCount)

        allowScanToProceed.countDown()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertEquals("Cold start must run exactly one PackageManager scan", 1, AppRepository.scanCount.get())
        assertEquals("Zero scans should execute on the main thread", 0, AppRepository.mainThreadScanCount.get())
        assertEquals("Inline preview should be built exactly once on cold start", 1, activity.inlinePreviewRebuildCount)
        assertEquals("loadLabel() should be skipped for all clean appLabel + OEM-excluded apps", 0, AppRepository.loadLabelCallCount.get())
        assertEquals("getApplicationLabel() should be skipped for the 5 OEM-excluded apps", 65, AppRepository.getApplicationLabelCallCount.get())

        val previewContainer = activity.findViewById<LinearLayout>(R.id.llAppsInlinePreview)
        assertEquals(65, previewContainer.childCount)

        // Subsequent onResume with unchanged app list must skip rebuild
        controller.pause().resume()
        ShadowLooper.idleMainLooper()
        assertEquals("Unchanged app list on subsequent onResume must skip preview rebuild", 1, activity.inlinePreviewRebuildCount)

        controller.destroy()
    }

    @Test
    fun switcherLookInlineDockPreviewRendersPlaceholdersWithoutBlockingThenUpdatesOnScanCompletion() {
        populateInstalledPackages(
            leanbackCount = 5,
            standardCount = 0,
            oemExcludedCount = 0,
        )

        val scanStarted = CountDownLatch(1)
        val allowScanToProceed = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScanToProceed.await(5, TimeUnit.SECONDS)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()

        assertTrue("Background scan should have started during onCreate()", scanStarted.await(5, TimeUnit.SECONDS))
        assertFalse("Cold start must return before background scan completes", AppRepository.hasCachedApps())

        // Open Switcher Look tab while background scan is still in flight
        activity.findViewById<View>(R.id.tabSwitcherLook).performClick()

        val previewCard = activity.findViewById<View>(R.id.inlineDockPreviewCard)
        val previewIcons = activity.findViewById<LinearLayout>(R.id.llInlinePreviewIcons)
        val previewAppName = activity.findViewById<TextView>(R.id.tvInlinePreviewAppName)

        assertFalse("Opening Switcher Look tab must not block on background scan", AppRepository.hasCachedApps())
        assertEquals(View.VISIBLE, previewCard.visibility)
        assertEquals(3, previewIcons.childCount)
        assertEquals(activity.getString(R.string.inline_preview_sample_app), previewAppName.text.toString())

        // Release background scan and drain main looper
        allowScanToProceed.countDown()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertTrue("Background scan should have populated cache", AppRepository.hasCachedApps())
        val expectedPreviewApps = AppRepository.getCachedFilteredAndSortedApps(activity).take(5)
        assertEquals(5, expectedPreviewApps.size)
        assertEquals(5, previewIcons.childCount)
        assertEquals(expectedPreviewApps[2].name, previewAppName.text.toString())

        controller.destroy()
    }

    @Test
    fun singleFlightDeduplicatesConcurrentRefreshAndGetAllApps() {
        populateInstalledPackages(
            leanbackCount = 50,
            standardCount = 0,
            oemExcludedCount = 0,
        )

        val scanStarted = CountDownLatch(1)
        val allowScanToProceed = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScanToProceed.await(5, TimeUnit.SECONDS)
        }

        val callback1Count = AtomicInteger(0)
        val callback2Count = AtomicInteger(0)

        AppRepository.refreshAppsAsync(context) { callback1Count.incrementAndGet() }
        assertTrue(scanStarted.await(5, TimeUnit.SECONDS))

        // Second refresh while first is in flight must queue callback instead of firing early or starting a 2nd scan
        AppRepository.refreshAppsAsync(context) { callback2Count.incrementAndGet() }
        ShadowLooper.idleMainLooper()
        assertEquals("First callback must not fire before scan completes", 0, callback1Count.get())
        assertEquals("Queued callback must not fire prematurely while scan is in flight", 0, callback2Count.get())

        // Concurrent dialog caller via getAllApps() must join the in-flight scan
        val callerStarted = CountDownLatch(1)
        val callerExecutor = Executors.newSingleThreadExecutor()
        val callerFuture =
            callerExecutor.submit<List<AppInfo>> {
                callerStarted.countDown()
                AppRepository.getAllApps(context)
            }
        assertTrue(callerStarted.await(5, TimeUnit.SECONDS))

        allowScanToProceed.countDown()
        val dialogApps = callerFuture.get(5, TimeUnit.SECONDS)
        callerExecutor.shutdownNow()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertEquals("Concurrent callers must trigger exactly one scan", 1, AppRepository.scanCount.get())
        assertEquals(50, dialogApps.size)
        assertEquals(1, callback1Count.get())
        assertEquals(1, callback2Count.get())
    }

    @Test
    fun lazyLabelLookupMatchesBaselineAndSkipsUnnecessaryLoadLabelCalls() {
        // 1. Clean leanback appLabel -> loadLabel must be skipped
        registerFakeApp(
            pkg = "com.netflix.ninja",
            activityName = "com.netflix.ninja.MainActivity",
            appLabel = "Netflix",
            rawLabel = "Netflix Activity",
            leanback = true,
        )
        // 2. Clean standard appLabel -> loadLabel must be skipped
        registerFakeApp(
            pkg = "com.spotify.tv.android",
            activityName = "com.spotify.tv.android.SpotifyTVActivity",
            appLabel = "Spotify",
            rawLabel = "Spotify Activity",
            leanback = false,
        )
        // 3. Dotted appLabel -> falls back to clean rawLabel
        registerFakeApp(
            pkg = "com.example.dottedapp",
            activityName = "com.example.dottedapp.MainActivity",
            appLabel = "com.example.dottedapp.App",
            rawLabel = "Dotted Fallback",
            leanback = true,
        )
        // 4. Blank appLabel, dotted rawLabel -> falls back to rawLabel suffix
        registerFakeApp(
            pkg = "com.example.blankapp",
            activityName = "com.example.blankapp.MainActivity",
            appLabel = "   ",
            rawLabel = "com.example.blankapp.CustomSuffix",
            leanback = true,
        )
        // 5. Blank appLabel, blank rawLabel -> falls back to pkg suffix
        registerFakeApp(
            pkg = "com.example.pkgfallback",
            activityName = "com.example.pkgfallback.MainActivity",
            appLabel = "",
            rawLabel = "",
            leanback = false,
        )
        // 6. OEM excluded by exact package -> both getApplicationLabel and loadLabel must be skipped
        registerFakeApp(
            pkg = "com.android.tv.settings",
            activityName = "com.android.tv.settings.MainSettings",
            appLabel = "com.android.tv.settings.Settings",
            rawLabel = "Settings",
            leanback = true,
        )
        // 7. OEM excluded by activity keyword -> both getApplicationLabel and loadLabel must be skipped
        registerFakeApp(
            pkg = "com.example.oemtool",
            activityName = "com.example.oemtool.FactoryMenuActivity",
            appLabel = "",
            rawLabel = "Factory Menu",
            leanback = true,
        )
        // 8. OEM excluded by resolved label -> excluded after label resolution
        registerFakeApp(
            pkg = "com.example.webviewwrapper",
            activityName = "com.example.webviewwrapper.MainActivity",
            appLabel = "WebView",
            rawLabel = "WebView",
            leanback = false,
        )

        val loaded = AppRepository.loadAppsFromPackageManager(context)
        val byPackage = loaded.associate { it.packageName to it.name }

        val expected =
            mapOf(
                "com.netflix.ninja" to "Netflix",
                "com.spotify.tv.android" to "Spotify",
                "com.example.dottedapp" to "Dotted Fallback",
                "com.example.blankapp" to "CustomSuffix",
                "com.example.pkgfallback" to "pkgfallback",
            )
        assertEquals(expected, byPackage)

        // Cases 6 and 7 are excluded before any label IPC -> 6 getApplicationLabel calls (not 8)
        assertEquals(6, AppRepository.getApplicationLabelCallCount.get())
        // Only cases 3, 4, and 5 should have triggered ri.loadLabel(pm)
        assertEquals(
            "ri.loadLabel(pm) must only be called when appLabel is blank or contains a dot and package/activity is not excluded",
            3,
            AppRepository.loadLabelCallCount.get(),
        )
    }

    @Test
    fun keyInterceptorServiceAttachesToInFlightScanWithoutDuplicateScan() {
        populateInstalledPackages(
            leanbackCount = 20,
            standardCount = 5,
            oemExcludedCount = 2,
        )

        val scanStarted = CountDownLatch(1)
        val allowScanToProceed = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScanToProceed.await(5, TimeUnit.SECONDS)
        }

        val serviceController = Robolectric.buildService(KeyInterceptorService::class.java).create()
        val service = serviceController.get()

        assertTrue("Service onCreate() should start background scan via AppRepository.init()", scanStarted.await(5, TimeUnit.SECONDS))
        assertFalse(AppRepository.hasCachedApps())

        // Trigger live preview while scan is still in flight
        service.showLivePreview()
        assertEquals("showLivePreview() must not run a synchronous scan on main thread", 0, AppRepository.mainThreadScanCount.get())

        // Release the single background scan and let main-thread callbacks run
        allowScanToProceed.countDown()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertEquals("Service startup + showLivePreview() must execute exactly one scan", 1, AppRepository.scanCount.get())
        assertEquals(0, AppRepository.mainThreadScanCount.get())
        assertTrue(AppRepository.hasCachedApps())

        service.hideLivePreviewIfActive()
        serviceController.destroy()
    }

    @Test
    fun configManagerGetOemExclusionsParsesOnceUnderConcurrency() {
        ConfigManager.clearCacheForTesting()
        assertEquals(0, ConfigManager.oemExclusionsParseCount)

        val threadCount = 8
        val barrier = CyclicBarrier(threadCount)
        val pool = Executors.newFixedThreadPool(threadCount)
        val results =
            (1..threadCount).map {
                pool.submit<Boolean> {
                    barrier.await(5, TimeUnit.SECONDS)
                    ConfigManager.isSystemExcludedApp(context, "com.android.tv.settings")
                }
            }

        results.forEach { future ->
            assertTrue(future.get(5, TimeUnit.SECONDS))
        }
        pool.shutdownNow()

        assertEquals(
            "R.raw.oem_exclusions must be parsed at most once under concurrent thread access",
            1,
            ConfigManager.oemExclusionsParseCount,
        )
    }

    @Test
    fun benchmarkColdStartMainThreadBeforeAndAfter() {
        populateInstalledPackages(
            leanbackCount = 60,
            standardCount = 15,
            oemExcludedCount = 10,
        )

        // Warm up Robolectric activity inflation and resources so before/after timing is apples-to-apples
        val warmupController = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()
        warmupController.destroy()

        // --- Baseline simulation: cold start with sync scan on main thread (2 label IPCs per app) + 3 preview rebuilds ---
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()

        var baselineLoadLabelCalls = 0
        var baselineGetAppLabelCalls = 0
        var baselinePreviewRebuilds = 0
        val beforeMainThreadNs =
            measureNanoTime {
                val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
                val activity = controller.get()
                // Baseline main-thread synchronous scan (runs before async scan finishes)
                val pm = context.packageManager
                val appsMap = mutableMapOf<String, AppInfo>()
                val selfPkg = context.packageName
                val leanbackList =
                    pm.compatQueryIntentActivities(
                        Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) },
                        0,
                    )
                for (ri in leanbackList) {
                    val pkg = ri.activityInfo.packageName
                    if (pkg == selfPkg) continue
                    baselineLoadLabelCalls++
                    val rawLabel = ri.loadLabel(pm).toString()
                    baselineGetAppLabelCalls++
                    val appLabel = pm.getApplicationLabel(ri.activityInfo.applicationInfo).toString()
                    val label =
                        when {
                            appLabel.isNotBlank() && !appLabel.contains('.') -> appLabel
                            rawLabel.isNotBlank() && !rawLabel.contains('.') -> rawLabel
                            rawLabel.isNotBlank() -> rawLabel.substringAfterLast('.')
                            else -> pkg.substringAfterLast('.')
                        }
                    if (!ConfigManager.isSystemExcludedApp(context, pkg, ri.activityInfo.name ?: "", label)) {
                        appsMap[pkg] = AppInfo(label, pkg, null)
                    }
                }
                val standardList =
                    pm.compatQueryIntentActivities(
                        Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
                        0,
                    )
                for (ri in standardList) {
                    val pkg = ri.activityInfo.packageName
                    if (pkg == selfPkg || appsMap.containsKey(pkg)) continue
                    baselineLoadLabelCalls++
                    val rawLabel = ri.loadLabel(pm).toString()
                    baselineGetAppLabelCalls++
                    val appLabel = pm.getApplicationLabel(ri.activityInfo.applicationInfo).toString()
                    val label =
                        when {
                            appLabel.isNotBlank() && !appLabel.contains('.') -> appLabel
                            rawLabel.isNotBlank() && !rawLabel.contains('.') -> rawLabel
                            rawLabel.isNotBlank() -> rawLabel.substringAfterLast('.')
                            else -> pkg.substringAfterLast('.')
                        }
                    if (!ConfigManager.isSystemExcludedApp(context, pkg, ri.activityInfo.name ?: "", label)) {
                        appsMap[pkg] = AppInfo(label, pkg, null)
                    }
                }
                // Baseline rebuilt the inline preview 3 times (onCreate, onResume, appsLoadedListener)
                val container = activity.findViewById<LinearLayout>(R.id.llAppsInlinePreview)
                val sorted = ConfigManager.sortApps(context, appsMap.values.toList())
                repeat(3) {
                    baselinePreviewRebuilds++
                    container.removeAllViews()
                    sorted.forEach { _ -> container.addView(LinearLayout(activity)) }
                }
                controller.destroy()
            }
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        // --- Optimized cold start ---
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()

        val scanStarted = CountDownLatch(1)
        val allowScan = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScan.await(5, TimeUnit.SECONDS)
        }

        var controller: org.robolectric.android.controller.ActivityController<MainActivity>? = null
        val afterMainThreadNs =
            measureNanoTime {
                controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
            }
        val activity = controller!!.get()

        assertTrue(scanStarted.await(5, TimeUnit.SECONDS))
        allowScan.countDown()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        println(
            "Cold start benchmark (85 packages): " +
                "beforeMainThread=${beforeMainThreadNs / 1_000_000.0}ms, " +
                "afterMainThread=${afterMainThreadNs / 1_000_000.0}ms, " +
                "baselineLabelIpcs=${baselineLoadLabelCalls + baselineGetAppLabelCalls} " +
                "(loadLabel=$baselineLoadLabelCalls, getAppLabel=$baselineGetAppLabelCalls), " +
                "optimizedLabelIpcs=${AppRepository.loadLabelCallCount.get() + AppRepository.getApplicationLabelCallCount.get()} " +
                "(loadLabel=${AppRepository.loadLabelCallCount.get()}, getAppLabel=${AppRepository.getApplicationLabelCallCount.get()}), " +
                "scanCount=${AppRepository.scanCount.get()}, " +
                "mainThreadScanCount=${AppRepository.mainThreadScanCount.get()}, " +
                "previewRebuilds: $baselinePreviewRebuilds -> ${activity.inlinePreviewRebuildCount}",
        )

        assertEquals(1, AppRepository.scanCount.get())
        assertEquals(0, AppRepository.mainThreadScanCount.get())
        assertEquals(3, baselinePreviewRebuilds)
        assertEquals(1, activity.inlinePreviewRebuildCount)
        assertEquals(85, baselineLoadLabelCalls)
        assertEquals(0, AppRepository.loadLabelCallCount.get())
        assertEquals(75, AppRepository.getApplicationLabelCallCount.get())
        assertTrue(
            "Expected optimized main-thread cold start (${afterMainThreadNs / 1_000_000.0}ms) to be faster than baseline (${beforeMainThreadNs / 1_000_000.0}ms)",
            afterMainThreadNs < beforeMainThreadNs,
        )

        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        controller?.destroy()
    }

    @Test
    fun getAllAppsThrowsOnMainThreadInDebugBuilds() {
        try {
            AppRepository.getAllApps(context)
            fail("Expected IllegalStateException when calling AppRepository.getAllApps() on main thread")
        } catch (_: IllegalStateException) {
            // Expected in debug/test builds
        }

        AppRepository.setCachedAppsForTesting(listOf(AppInfo("Alpha", "com.example.alpha", null)))
        try {
            AppRepository.getAllApps(context)
            fail("Expected IllegalStateException when calling AppRepository.getAllApps() on main thread even when cached")
        } catch (_: IllegalStateException) {
            // Expected in debug/test builds
        }
    }

    @Test
    fun getAllAppsAsyncAndGetCachedAppDoNotBlockMainThread() {
        populateInstalledPackages(
            leanbackCount = 5,
            standardCount = 0,
            oemExcludedCount = 0,
        )

        assertNull(AppRepository.getCachedApp("com.example.tv.leanback1"))

        val scanStarted = CountDownLatch(1)
        val allowScan = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScan.await(5, TimeUnit.SECONDS)
        }

        val callback1Sizes = mutableListOf<Int>()
        val callback2Sizes = mutableListOf<Int>()
        AppRepository.getAllAppsAsync(context) { apps -> callback1Sizes.add(apps.size) }
        assertTrue(scanStarted.await(5, TimeUnit.SECONDS))

        AppRepository.getAllAppsAsync(context) { apps -> callback2Sizes.add(apps.size) }
        assertFalse("getAllAppsAsync must return before scan finishes", AppRepository.hasCachedApps())
        assertTrue(callback1Sizes.isEmpty())
        assertTrue(callback2Sizes.isEmpty())

        allowScan.countDown()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertEquals(1, AppRepository.scanCount.get())
        assertEquals(0, AppRepository.mainThreadScanCount.get())
        assertEquals(listOf(5), callback1Sizes)
        assertEquals(listOf(5), callback2Sizes)

        val cached = AppRepository.getCachedApp("com.example.tv.leanback1")
        assertNotNull(cached)
        assertEquals("TV App 1", cached?.name)

        // When already cached, getAllAppsAsync delivers immediately without starting another scan
        var immediateSize = -1
        AppRepository.getAllAppsAsync(context) { apps -> immediateSize = apps.size }
        assertEquals(5, immediateSize)
        assertEquals(1, AppRepository.scanCount.get())
    }

    @Test
    fun mappingAdapterBindsWithoutBlockingDuringColdStartAndRefreshesOnScanCompletion() {
        populateInstalledPackages(
            leanbackCount = 3,
            standardCount = 0,
            oemExcludedCount = 0,
        )
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.example.tv.leanback1")

        val scanStarted = CountDownLatch(1)
        val allowScan = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScan.await(5, TimeUnit.SECONDS)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()

        assertTrue("Background scan should start during onCreate()", scanStarted.await(5, TimeUnit.SECONDS))
        assertFalse("MainActivity startup with shortcuts must not block on background scan", AppRepository.hasCachedApps())
        assertEquals(0, AppRepository.mainThreadScanCount.get())

        val rvShortcuts = activity.findViewById<RecyclerView>(R.id.rvShortcuts)
        val initialAdapter = rvShortcuts.adapter as MappingAdapter
        val initialHolder = initialAdapter.onCreateViewHolder(rvShortcuts, 0)
        initialAdapter.onBindViewHolder(initialHolder, 0)
        assertFalse("MappingAdapter.onBindViewHolder must not block on background scan", AppRepository.hasCachedApps())
        assertEquals("com.example.tv.leanback1", initialHolder.tvName.text.toString())

        allowScan.countDown()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertTrue(AppRepository.hasCachedApps())
        val refreshedAdapter = rvShortcuts.adapter as MappingAdapter
        val refreshedHolder = refreshedAdapter.onCreateViewHolder(rvShortcuts, 0)
        refreshedAdapter.onBindViewHolder(refreshedHolder, 0)
        assertEquals("TV App 1", refreshedHolder.tvName.text.toString())
        assertEquals(1, AppRepository.scanCount.get())
        assertEquals(0, AppRepository.mainThreadScanCount.get())

        controller.destroy()
    }

    @Test
    fun allFourAppDialogsOpenAsynchronouslyWithoutBlockingAndGuardDuplicates() {
        val dialogFactories: List<Pair<String, (MainActivity) -> Unit>> =
            listOf(
                "AppVisibilityDialog" to { act -> AppVisibilityDialog(act) {}.show() },
                "ExcludedAppsDialog" to { act -> ExcludedAppsDialog(act) {}.show() },
                "ReorderAppsDialog" to { act -> ReorderAppsDialog(act) {}.show() },
                "AppSelectionDialog" to { act -> AppSelectionDialog(act, {}, {}).show() },
            )

        for ((name, openDialog) in dialogFactories) {
            clearPendingDialogRequestsForTesting()
            ShadowDialog.reset()
            AppRepository.resetForTesting()
            ConfigManager.clearCacheForTesting()
            ConfigManager.getPrefs(context).edit().clear().commit()
            populateInstalledPackages(
                leanbackCount = 3,
                standardCount = 0,
                oemExcludedCount = 0,
            )

            val scanStarted = CountDownLatch(1)
            val allowScan = CountDownLatch(1)
            AppRepository.onBeforeScanForTesting = {
                scanStarted.countDown()
                allowScan.await(5, TimeUnit.SECONDS)
            }

            val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
            val activity = controller.get()
            assertTrue("$name: scan should have started", scanStarted.await(5, TimeUnit.SECONDS))
            assertFalse("$name: scan should still be in flight", AppRepository.hasCachedApps())

            // Tap twice while scan is in flight; must return immediately and deduplicate
            openDialog(activity)
            openDialog(activity)

            assertFalse("$name: show() must not block on in-flight scan", AppRepository.hasCachedApps())
            assertNull("$name: dialog must not open before scan finishes", ShadowDialog.getLatestDialog())

            allowScan.countDown()
            AppRepository.awaitInFlightScanForTesting()
            ShadowLooper.idleMainLooper()

            val shownDialogs = ShadowDialog.getShownDialogs()
            assertEquals("$name: duplicate taps while pending must open only one dialog", 1, shownDialogs.size)
            val dialog = shownDialogs.single() as AlertDialog
            assertTrue("$name: dialog should be showing after scan completes", dialog.isShowing)
            assertEquals("$name: must execute exactly one scan", 1, AppRepository.scanCount.get())
            assertEquals("$name: must execute zero scans on main thread", 0, AppRepository.mainThreadScanCount.get())

            dialog.dismiss()
            controller.destroy()
        }
    }

    @Test
    fun pendingDialogDoesNotOpenIfActivityDestroyedBeforeScanCompletes() {
        populateInstalledPackages(
            leanbackCount = 3,
            standardCount = 0,
            oemExcludedCount = 0,
        )

        val scanStarted = CountDownLatch(1)
        val allowScan = CountDownLatch(1)
        AppRepository.onBeforeScanForTesting = {
            scanStarted.countDown()
            allowScan.await(5, TimeUnit.SECONDS)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        assertTrue(scanStarted.await(5, TimeUnit.SECONDS))

        AppVisibilityDialog(activity) {}.show()
        assertNull(ShadowDialog.getLatestDialog())

        // Destroy activity before scan finishes
        controller.pause().stop().destroy()

        allowScan.countDown()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertNull("Dialog must not open after activity is destroyed", ShadowDialog.getLatestDialog())
    }

    @Test
    fun appVisibilityDialogSaveDoesNotTriggerRedundantPackageScan() {
        populateInstalledPackages(
            leanbackCount = 3,
            standardCount = 0,
            oemExcludedCount = 0,
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        AppRepository.awaitInFlightScanForTesting()
        ShadowLooper.idleMainLooper()

        assertEquals(1, AppRepository.scanCount.get())

        AppVisibilityDialog(activity) {}.show()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertEquals(
            setOf("com.example.tv.leanback1", "com.example.tv.leanback2", "com.example.tv.leanback3"),
            ConfigManager.getEnabledPackages(activity),
        )
        assertEquals("Saving visibility preferences must not start a redundant package scan", 1, AppRepository.scanCount.get())
        assertFalse(AppRepository.isScanInFlight())

        controller.destroy()
    }
}
