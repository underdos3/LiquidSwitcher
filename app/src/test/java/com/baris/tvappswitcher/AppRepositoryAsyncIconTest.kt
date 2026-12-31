package com.baris.tvappswitcher

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [TrackingPackageManagerShadow::class])
class AppRepositoryAsyncIconTest {
    private lateinit var activity: Activity
    private lateinit var rootContainer: FrameLayout

    @Before
    fun setUp() {
        TrackingPackageManagerShadow.reset()
        AppRepository.resetForTesting()
        activity = Robolectric.buildActivity(Activity::class.java).create().start().resume().visible().get()
        activity.setTheme(R.style.Theme_TVAppSwitcher)
        rootContainer = FrameLayout(activity)
        activity.setContentView(rootContainer)
        ConfigManager
            .getPrefs(activity)
            .edit()
            .clear()
            .putInt("switch_delay_seconds", 0)
            .commit()
    }

    @After
    fun tearDown() {
        AppRepository.awaitBackgroundTasksForTesting()
        shadowOf(Looper.getMainLooper()).idle()
        AppRepository.resetForTesting()
        TrackingPackageManagerShadow.reset()
    }

    private fun registerMockApp(
        pkg: String,
        label: String,
        icon: Drawable,
        leanback: Boolean = true,
        addLauncherIntent: Boolean = true,
    ): ResolveInfo {
        val shadowPm = shadowOf(activity.packageManager)

        val appInfo =
            ApplicationInfo().apply {
                packageName = pkg
                name = label
                nonLocalizedLabel = label
            }
        val actInfo =
            ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.MainActivity"
                applicationInfo = appInfo
                nonLocalizedLabel = label
                this.icon = TrackingPackageManagerShadow.MOCK_ICON_RES_ID
            }
        val pkgInfo =
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = appInfo
                activities = arrayOf(actInfo)
            }
        shadowPm.installPackage(pkgInfo)
        shadowPm.setApplicationIcon(pkg, icon)

        val resolveInfo =
            ResolveInfo().apply {
                activityInfo = actInfo
                nonLocalizedLabel = label
            }
        if (addLauncherIntent) {
            val intent =
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(
                        if (leanback) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER,
                    )
                }
            shadowPm.addResolveInfoForIntent(intent, resolveInfo)

            val launchIntent =
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setPackage(pkg)
                }
            shadowPm.addResolveInfoForIntent(launchIntent, resolveInfo)
        }
        return resolveInfo
    }

    private fun createBitmapIcon(color: Int): BitmapDrawable {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return BitmapDrawable(activity.resources, bmp)
    }

    @Test
    fun zeroMainThreadIconCallsAcrossAllAdaptersAndOverlay() {
        val apps =
            (1..5).map { idx ->
                val pkg = "com.example.app$idx"
                registerMockApp(pkg, "App $idx", createBitmapIcon(Color.rgb(idx * 40, 80, 160)))
                AppInfo("App $idx", pkg, null)
            }
        // Non-launcher installed app for MappingAdapter fallback
        val nonLauncherPkg = "com.example.nonlauncher"
        registerMockApp(
            pkg = nonLauncherPkg,
            label = "NonLauncher Tool",
            icon = createBitmapIcon(Color.GREEN),
            addLauncherIntent = false,
        )
        val uninstalledPkg = "com.example.uninstalled"

        AppRepository.setCachedAppsForTesting(apps)
        TrackingPackageManagerShadow.resetCounters()

        // 1. AppListAdapter
        val listAdapter = AppListAdapter(apps) {}
        val listHolder = listAdapter.onCreateViewHolder(rootContainer, 0)
        rootContainer.addView(listHolder.itemView)
        listAdapter.onBindViewHolder(listHolder, 0)

        // 2. AppVisibilityAdapter
        val visAdapter = AppVisibilityAdapter(apps, mutableSetOf(apps[1].packageName)) {}
        val visHolder = visAdapter.onCreateViewHolder(rootContainer, 0)
        rootContainer.addView(visHolder.itemView)
        visAdapter.onBindViewHolder(visHolder, 1)

        // 3. ReorderAppAdapter
        val reorderAdapter = ReorderAppAdapter(apps.toMutableList()) {}
        val reorderHolder = reorderAdapter.onCreateViewHolder(rootContainer, 0)
        rootContainer.addView(reorderHolder.itemView)
        reorderAdapter.onBindViewHolder(reorderHolder, 2)

        // 4. MappingAdapter (cached app, non-launcher installed app, and uninstalled app)
        val mappings =
            linkedMapOf(
                KeyEvent.KEYCODE_1 to apps[3].packageName,
                KeyEvent.KEYCODE_2 to nonLauncherPkg,
                KeyEvent.KEYCODE_3 to uninstalledPkg,
            )
        val mappingAdapter = MappingAdapter(activity, mappings) {}
        val mappingHolderCached = mappingAdapter.onCreateViewHolder(rootContainer, 0)
        val mappingHolderNonLauncher = mappingAdapter.onCreateViewHolder(rootContainer, 0)
        val mappingHolderUninstalled = mappingAdapter.onCreateViewHolder(rootContainer, 0)
        rootContainer.addView(mappingHolderCached.itemView)
        rootContainer.addView(mappingHolderNonLauncher.itemView)
        rootContainer.addView(mappingHolderUninstalled.itemView)
        mappingAdapter.onBindViewHolder(mappingHolderCached, 0)
        mappingAdapter.onBindViewHolder(mappingHolderNonLauncher, 1)
        mappingAdapter.onBindViewHolder(mappingHolderUninstalled, 2)

        // 5. AppSwitcherOverlay.populateApps
        val overlay = AppSwitcherOverlay(activity)
        overlay.show(apps, 0) {}
        shadowOf(Looper.getMainLooper()).runOneTask()

        // Assert ZERO PackageManager icon/metadata calls ran on the main thread
        assertEquals(
            "Expected zero main-thread PackageManager icon IPCs during view binding",
            0,
            TrackingPackageManagerShadow.mainThreadCalls.get(),
        )

        // Wait for background decodes and drain main looper
        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "Expected background thread icon decodes to run",
            TrackingPackageManagerShadow.backgroundThreadCalls.get() > 0,
        )
        assertNotNull(listHolder.ivIcon.drawable)
        assertNotNull(visHolder.ivIcon.drawable)
        assertNotNull(reorderHolder.ivIcon.drawable)
        assertNotNull(mappingHolderCached.ivIcon.drawable)
        assertEquals("NonLauncher Tool", mappingHolderNonLauncher.tvName.text.toString())
        assertNotNull(mappingHolderNonLauncher.ivIcon.drawable)
        assertEquals(
            activity.getString(R.string.app_uninstalled_fmt, uninstalledPkg),
            mappingHolderUninstalled.tvName.text.toString(),
        )
        assertNotNull(mappingHolderUninstalled.ivIcon.drawable)

        overlay.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun fiftyAppBenchmarkMeasuresMainThreadCallsAndWallClockTime() {
        val appCount = 50
        val apps =
            (1..appCount).map { idx ->
                val pkg = "com.example.tvapp$idx"
                registerMockApp(pkg, "TV App $idx", createBitmapIcon(Color.rgb(idx * 5, 100, 200)))
                AppInfo("TV App $idx", pkg, null)
            }
        AppRepository.setCachedAppsForTesting(apps)

        // Simulate realistic 2ms per-icon IPC/bitmap decode cost
        TrackingPackageManagerShadow.simulatedDelayMs = 2L

        // Baseline: synchronous main-thread PackageManager icon decode loop (old behavior)
        TrackingPackageManagerShadow.resetCounters()
        val syncStartNs = System.nanoTime()
        for (app in apps) {
            activity.packageManager.getApplicationIcon(app.packageName)
        }
        val syncElapsedMs = (System.nanoTime() - syncStartNs) / 1_000_000.0
        val syncMainThreadCalls = TrackingPackageManagerShadow.mainThreadCalls.get()

        // New behavior: non-blocking bindAppIcon with cold cache
        AppRepository.resetForTesting()
        AppRepository.setCachedAppsForTesting(apps)
        TrackingPackageManagerShadow.resetCounters()

        val imageViews =
            apps.map {
                ImageView(activity).also { rootContainer.addView(it) }
            }

        val asyncStartNs = System.nanoTime()
        apps.forEachIndexed { i, app ->
            AppRepository.bindAppIcon(imageViews[i], app)
        }
        val asyncElapsedMs = (System.nanoTime() - asyncStartNs) / 1_000_000.0
        val asyncMainThreadCalls = TrackingPackageManagerShadow.mainThreadCalls.get()

        println(
            "50-App Icon Binding Benchmark: " +
                "sync=${"%.2f".format(syncElapsedMs)}ms (mainThreadCalls=$syncMainThreadCalls) vs " +
                "async=${"%.2f".format(asyncElapsedMs)}ms (mainThreadCalls=$asyncMainThreadCalls)",
        )

        assertTrue("Baseline sync path should invoke PackageManager on main thread", syncMainThreadCalls >= appCount)
        assertEquals("Async binding must perform zero main-thread PackageManager calls", 0, asyncMainThreadCalls)
        assertTrue(
            "Async main-thread binding (${asyncElapsedMs}ms) should be significantly faster than sync (${syncElapsedMs}ms)",
            asyncElapsedMs < syncElapsedMs,
        )

        // Wait for all 50 icons to finish decoding in the background
        assertTrue(AppRepository.awaitBackgroundTasksForTesting(10_000L))
        shadowOf(Looper.getMainLooper()).idle()

        // Verify all 50 icons fit in the expanded memory-bounded LruCache without thrashing
        assertEquals(appCount, AppRepository.getCachedIconCountForTesting())
        for (i in apps.indices) {
            assertNotNull("ImageView $i should have received its decoded icon", imageViews[i].drawable)
        }
    }

    @Test
    fun concurrentRequestsForSamePackageAreDeduplicatedAndCloned() {
        val pkg = "com.example.dedup"
        registerMockApp(pkg, "Dedup App", createBitmapIcon(Color.BLUE))
        AppRepository.setCachedAppsForTesting(listOf(AppInfo("Dedup App", pkg, null)))

        val decodeStarted = CountDownLatch(1)
        val releaseDecode = CountDownLatch(1)
        TrackingPackageManagerShadow.onIconDecodeHook = { requestedPkg ->
            if (requestedPkg == pkg) {
                decodeStarted.countDown()
                releaseDecode.await(5, TimeUnit.SECONDS)
            }
        }
        TrackingPackageManagerShadow.resetCounters()

        val results = mutableListOf<Drawable?>()
        repeat(5) {
            AppRepository.loadAppIconAsync(activity, pkg) { drawable ->
                results.add(drawable)
            }
        }

        assertTrue("First background decode should start", decodeStarted.await(5, TimeUnit.SECONDS))
        releaseDecode.countDown()
        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("All 5 callers should receive a drawable", 5, results.size)
        results.forEach { assertNotNull(it) }
        assertEquals(
            "Concurrent requests for the same package must decode only once",
            1,
            TrackingPackageManagerShadow.iconDecodeCountFor(pkg),
        )
        // Each caller gets a cloned Drawable instance to prevent shared mutable state bugs
        for (i in 0 until results.size) {
            for (j in i + 1 until results.size) {
                assertNotSame(results[i], results[j])
            }
        }
    }

    @Test
    fun refreshAppsAsyncNotifiesListenersBeforePrewarmingAndPrioritizesEnabledApps() {
        val enabledPkgs = listOf("com.example.dock1", "com.example.dock2", "com.example.dock3")
        val otherPkgs = (1..5).map { "com.example.other$it" }
        (otherPkgs + enabledPkgs).forEachIndexed { idx, pkg ->
            registerMockApp(pkg, "App $idx", createBitmapIcon(Color.rgb(idx * 25, 120, 180)))
        }

        ConfigManager.setEnabledPackages(activity, enabledPkgs.toSet())
        ConfigManager.setCustomAppOrder(activity, enabledPkgs)

        val decodedOrder = Collections.synchronizedList(mutableListOf<String>())
        TrackingPackageManagerShadow.onIconDecodeHook = { pkg ->
            decodedOrder.add(pkg)
        }

        var listenerNotified = false
        AppRepository.addListener { listenerNotified = true }

        var onCompleteCalled = false
        AppRepository.refreshAppsAsync(activity) { onCompleteCalled = true }

        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(listenerNotified)
        assertTrue(onCompleteCalled)
        assertEquals(enabledPkgs.size + otherPkgs.size, AppRepository.getCachedIconCountForTesting())

        // Enabled dock apps must be pre-warmed before remaining apps
        assertEquals(enabledPkgs, decodedOrder.take(enabledPkgs.size))

        // Second refresh should preserve valid cached icons without re-decoding them
        decodedOrder.clear()
        AppRepository.refreshAppsAsync(activity)
        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Valid cached icons should be preserved across refreshes", decodedOrder.isEmpty())
    }

    @Test
    fun recycledViewHolderNeverDisplaysStaleIconAndDetachedViewSkipsUpdate() {
        val pkgA = "com.example.pkga"
        val pkgB = "com.example.pkgb"
        val iconA = ColorDrawable(Color.RED)
        val iconB = ColorDrawable(Color.GREEN)
        registerMockApp(pkgA, "App A", iconA)
        registerMockApp(pkgB, "App B", iconB)
        AppRepository.setCachedAppsForTesting(
            listOf(AppInfo("App A", pkgA, null), AppInfo("App B", pkgB, null)),
        )

        val pkgAStarted = CountDownLatch(1)
        val releasePkgA = CountDownLatch(1)
        TrackingPackageManagerShadow.onIconDecodeHook = { requestedPkg ->
            if (requestedPkg == pkgA) {
                pkgAStarted.countDown()
                releasePkgA.await(5, TimeUnit.SECONDS)
            }
        }

        // Attached ImageView simulating a RecyclerView ViewHolder
        val holderImageView = ImageView(activity)
        rootContainer.addView(holderImageView)
        assertTrue(holderImageView.isAttachedToWindow)

        // Bind pkgA, wait until decode is in-flight, then recycle/rebind to pkgB
        AppRepository.bindAppIcon(holderImageView, AppInfo("App A", pkgA, null))
        assertTrue(pkgAStarted.await(5, TimeUnit.SECONDS))

        AppRepository.bindAppIcon(holderImageView, AppInfo("App B", pkgB, null))
        assertEquals(pkgB, holderImageView.getTag(R.id.tag_icon_package))

        // Release pkgA and wait for both decodes + main looper
        releasePkgA.countDown()
        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        val boundDrawable = holderImageView.drawable as? ColorDrawable
        assertNotNull(boundDrawable)
        assertEquals("Recycled ImageView must display pkgB's icon, never pkgA's", Color.GREEN, boundDrawable!!.color)

        // Detached ImageView must not receive late setImageDrawable updates
        AppRepository.evictIcon(pkgA)
        val detachedImageView = ImageView(activity)
        assertFalse(detachedImageView.isAttachedToWindow)
        AppRepository.bindAppIcon(detachedImageView, AppInfo("App A", pkgA, null))
        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("Detached ImageView should not be updated asynchronously", detachedImageView.drawable)
    }

    @Test
    fun packageRemovalAndReplacementEvictStaleIconsFromCache() {
        val pkgReplace = "com.example.replace"
        val pkgRemove = "com.example.remove"
        val pkgPrune = "com.example.prune"

        registerMockApp(pkgReplace, "Replace App", ColorDrawable(Color.RED))
        registerMockApp(pkgRemove, "Remove App", ColorDrawable(Color.BLUE))
        registerMockApp(pkgPrune, "Prune App", ColorDrawable(Color.YELLOW))

        AppRepository.refreshAppsAsync(activity)
        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(AppRepository.isIconCachedForTesting(pkgReplace))
        assertTrue(AppRepository.isIconCachedForTesting(pkgRemove))
        assertTrue(AppRepository.isIconCachedForTesting(pkgPrune))

        // 1. Package replaced: update icon to GREEN and fire ACTION_PACKAGE_REPLACED
        shadowOf(activity.packageManager).setApplicationIcon(pkgReplace, ColorDrawable(Color.GREEN))
        val replacedIntent =
            Intent(Intent.ACTION_PACKAGE_REPLACED).apply {
                data = Uri.parse("package:$pkgReplace")
            }
        AppRepository.onPackageChanged(activity, replacedIntent)
        // Eviction happens synchronously on broadcast receipt
        assertFalse(AppRepository.isIconCachedForTesting(pkgReplace))

        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()
        val updatedIcon = AppRepository.getCachedAppIcon(pkgReplace) as? ColorDrawable
        assertNotNull(updatedIcon)
        assertEquals(Color.GREEN, updatedIcon!!.color)

        // 2. Package removed: fire ACTION_PACKAGE_REMOVED
        val removedIntent =
            Intent(Intent.ACTION_PACKAGE_REMOVED).apply {
                data = Uri.parse("package:$pkgRemove")
            }
        AppRepository.onPackageChanged(activity, removedIntent)
        assertFalse(AppRepository.isIconCachedForTesting(pkgRemove))

        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        // 3. pruneUninstalledPackages evicts icons for packages no longer returned by PackageManager
        shadowOf(activity.packageManager).removePackage(pkgPrune)
        val leanbackIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) }
        val existingLeanback = activity.packageManager.compatQueryIntentActivities(leanbackIntent, 0)
        shadowOf(activity.packageManager).removeResolveInfosForIntent(leanbackIntent, pkgPrune)
        assertTrue(existingLeanback.isNotEmpty())

        AppRepository.refreshAppsAsync(activity)
        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse("Uninstalled package icon should be evicted by pruneUninstalledPackages", AppRepository.isIconCachedForTesting(pkgPrune))
    }

    @Test
    fun mainActivityInlinePreviewBindsWithoutMainThreadIconIpc() {
        val apps =
            (1..4).map { idx ->
                val pkg = "com.example.preview$idx"
                registerMockApp(pkg, "Preview $idx", createBitmapIcon(Color.CYAN))
                AppInfo("Preview $idx", pkg, null)
            }
        AppRepository.setCachedAppsForTesting(apps)
        TrackingPackageManagerShadow.resetCounters()

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        val mainActivity = controller.get()

        assertEquals(
            "MainActivity creation and inline preview must not invoke PackageManager icon IPCs on main thread",
            0,
            TrackingPackageManagerShadow.mainThreadCalls.get(),
        )

        val previewContainer = mainActivity.findViewById<LinearLayout>(R.id.llAppsInlinePreview)
        assertEquals(apps.size, previewContainer.childCount)

        assertTrue(AppRepository.awaitBackgroundTasksForTesting())
        shadowOf(Looper.getMainLooper()).idle()

        controller.pause().stop().destroy()
    }
}

@Implements(className = "android.app.ApplicationPackageManager")
class TrackingPackageManagerShadow : ShadowApplicationPackageManager() {
    private fun <T> trackCall(
        packageName: String?,
        isIconDecode: Boolean = false,
        block: () -> T,
    ): T {
        val depth = callDepth.get() ?: 0
        callDepth.set(depth + 1)
        try {
            if (depth == 0) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    mainThreadCalls.incrementAndGet()
                } else {
                    backgroundThreadCalls.incrementAndGet()
                }
                if (isIconDecode && packageName != null) {
                    decodeCounts.computeIfAbsent(packageName) { AtomicInteger(0) }.incrementAndGet()
                    onIconDecodeHook?.invoke(packageName)
                    val delay = simulatedDelayMs
                    if (delay > 0L) {
                        try {
                            Thread.sleep(delay)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                    }
                }
            }
            return block()
        } finally {
            callDepth.set(depth)
        }
    }

    @Implementation
    override fun getLaunchIntentForPackage(packageName: String): Intent? = trackCall(packageName) { super.getLaunchIntentForPackage(packageName) }

    @Implementation
    override fun getApplicationIcon(packageName: String): Drawable = trackCall(packageName, isIconDecode = true) { super.getApplicationIcon(packageName) }

    @Implementation
    override fun getApplicationIcon(info: ApplicationInfo): Drawable = trackCall(info.packageName, isIconDecode = true) { super.getApplicationIcon(info) }

    @Implementation
    override fun getDrawable(
        packageName: String,
        resId: Int,
        applicationInfo: ApplicationInfo?,
    ): Drawable? = if (resId == MOCK_ICON_RES_ID) {
        trackCall(packageName, isIconDecode = true) {
            super.getApplicationIcon(packageName)
        }
    } else {
        super.getDrawable(packageName, resId, applicationInfo)
    }

    companion object {
        const val MOCK_ICON_RES_ID = 0x7f089999
        private val callDepth = ThreadLocal<Int>()
        val mainThreadCalls = AtomicInteger(0)
        val backgroundThreadCalls = AtomicInteger(0)
        private val decodeCounts = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

        @Volatile
        var simulatedDelayMs: Long = 0L

        @Volatile
        var onIconDecodeHook: ((String) -> Unit)? = null

        fun iconDecodeCountFor(packageName: String): Int = decodeCounts[packageName]?.get() ?: 0

        fun resetCounters() {
            mainThreadCalls.set(0)
            backgroundThreadCalls.set(0)
            decodeCounts.clear()
        }

        fun reset() {
            resetCounters()
            simulatedDelayMs = 0L
            onIconDecodeHook = null
        }
    }
}
