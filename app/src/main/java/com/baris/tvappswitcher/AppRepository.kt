package com.baris.tvappswitcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Resources
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * High-performance in-memory repository for installed TV applications.
 *
 * Pre-fetches and caches app metadata and icons asynchronously off the UI thread
 * so that opening the dock overlay or triggering app switching happens in 0ms (zero jank).
 * Automatically monitors package addition, removal, and updates via broadcast.
 */
object AppRepository {
    private const val TAG = "AppRepository"
    private const val MIN_ICON_CACHE_KB = 8 * 1024
    private const val MAX_ICON_CACHE_KB = 16 * 1024

    private val refreshExecutor: ExecutorService =
        Executors.newSingleThreadExecutor(backgroundThreadFactory("AppRepo-Refresh"))
    private val iconExecutor: ExecutorService =
        Executors.newFixedThreadPool(2, backgroundThreadFactory("AppRepo-Icon"))
    private val prewarmExecutor: ExecutorService =
        Executors.newSingleThreadExecutor(backgroundThreadFactory("AppRepo-Prewarm"))
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var cachedAllApps: List<AppInfo> = emptyList()

    @Volatile
    private var cachedResolveInfos: Map<String, ResolveInfo> = emptyMap()

    private val iconCacheMaxSizeKb: Int =
        ((Runtime.getRuntime().maxMemory() / 1024L) / 8L)
            .toInt()
            .coerceIn(MIN_ICON_CACHE_KB, MAX_ICON_CACHE_KB)

    private val iconCache =
        object : LruCache<String, Drawable>(iconCacheMaxSizeKb) {
            override fun sizeOf(
                key: String,
                value: Drawable,
            ): Int = estimateDrawableSizeKb(value, depth = 0).coerceAtLeast(1)
        }

    private val iconRequestLock = Any()
    private val inFlightIconRequests = mutableMapOf<String, MutableList<(Drawable?) -> Unit>>()
    private val packageVersions = ConcurrentHashMap<String, AtomicLong>()
    private val prewarmGeneration = AtomicLong(0L)

    private val isInitialized = AtomicBoolean(false)
    private val isFetching = AtomicBoolean(false)
    private val activeBackgroundTasks = AtomicInteger(0)

    private val listeners = mutableListOf<() -> Unit>()

    private data class LoadedAppsResult(
        val apps: List<AppInfo>,
        val resolveInfos: Map<String, ResolveInfo>,
    )

    private val packageChangeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                if (context != null && intent != null) {
                    onPackageChanged(context, intent)
                }
            }
        }

    private fun backgroundThreadFactory(prefix: String): ThreadFactory {
        val counter = AtomicInteger(1)
        return ThreadFactory { runnable ->
            Thread(
                {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    runnable.run()
                },
                "$prefix-${counter.getAndIncrement()}",
            ).apply {
                isDaemon = true
            }
        }
    }

    internal fun onPackageChanged(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action
        val packageName = intent.data?.schemeSpecificPart
        Log.d(TAG, "Package change detected: $action for $packageName")
        if (packageName != null &&
            (action == Intent.ACTION_PACKAGE_REMOVED || action == Intent.ACTION_PACKAGE_REPLACED)
        ) {
            evictIcon(packageName)
        }
        refreshAppsAsync(context.applicationContext)
    }

    fun init(context: Context) {
        if (isInitialized.compareAndSet(false, true)) {
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_PACKAGE_ADDED)
                    addAction(Intent.ACTION_PACKAGE_REMOVED)
                    addAction(Intent.ACTION_PACKAGE_REPLACED)
                    addDataScheme("package")
                }
            ContextCompat.registerReceiver(
                context.applicationContext,
                packageChangeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            refreshAppsAsync(context.applicationContext)
        }
    }

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    fun getAllApps(context: Context): List<AppInfo> {
        if (!isInitialized.get()) {
            init(context)
        }
        val cached = cachedAllApps
        if (cached.isEmpty()) {
            // Synchronous fallback only if cache has never been populated
            val loaded = loadAppsFromPackageManager(context.applicationContext)
            cachedAllApps = loaded.apps
            cachedResolveInfos = loaded.resolveInfos
            return loaded.apps
        }
        return cached
    }

    fun getFilteredAndSortedApps(context: Context): List<AppInfo> {
        val allApps = getAllApps(context)
        val enabledFilter = ConfigManager.getEnabledPackages(context)
        val filtered =
            if (enabledFilter != null && enabledFilter.isNotEmpty()) {
                allApps.filter { enabledFilter.contains(it.packageName) }
            } else {
                allApps
            }
        return ConfigManager.sortApps(context, filtered)
    }

    fun refreshAppsAsync(
        context: Context,
        onComplete: (() -> Unit)? = null,
    ) {
        if (isFetching.getAndSet(true)) {
            onComplete?.let { mainHandler.post(it) }
            return
        }

        val appContext = context.applicationContext
        val pm = context.packageManager
        activeBackgroundTasks.incrementAndGet()
        refreshExecutor.execute {
            try {
                val loaded = loadAppsFromPackageManager(appContext, pm)
                cachedAllApps = loaded.apps
                cachedResolveInfos = loaded.resolveInfos
                pruneUninstalledPackages(appContext, loaded.apps.map { it.packageName }.toSet())
                Log.d(TAG, "Cached ${loaded.apps.size} TV apps successfully in background")

                mainHandler.post {
                    onComplete?.invoke()
                    val callbacks = synchronized(listeners) { listeners.toList() }
                    callbacks.forEach { it.invoke() }
                }

                prewarmIconsAsync(appContext, pm, loaded.apps, loaded.resolveInfos)
            } catch (e: Exception) {
                Log.e(TAG, "Error loading installed TV apps in background", e)
            } finally {
                isFetching.set(false)
                activeBackgroundTasks.decrementAndGet()
            }
        }
    }

    private fun prewarmIconsAsync(
        context: Context,
        pm: PackageManager,
        apps: List<AppInfo>,
        resolveInfos: Map<String, ResolveInfo>,
    ) {
        if (apps.isEmpty()) return
        val generation = prewarmGeneration.incrementAndGet()

        val enabledFilter = ConfigManager.getEnabledPackages(context)
        val enabledApps =
            if (enabledFilter != null && enabledFilter.isNotEmpty()) {
                ConfigManager.sortApps(context, apps.filter { enabledFilter.contains(it.packageName) })
            } else {
                ConfigManager.sortApps(context, apps)
            }
        val enabledPackages = enabledApps.mapTo(HashSet()) { it.packageName }
        val remainingApps = apps.filter { !enabledPackages.contains(it.packageName) }
        val prioritizedApps = enabledApps + remainingApps

        activeBackgroundTasks.incrementAndGet()
        prewarmExecutor.execute {
            try {
                for (app in prioritizedApps) {
                    if (prewarmGeneration.get() != generation) {
                        return@execute
                    }
                    if (iconCache.get(app.packageName) != null) {
                        continue
                    }
                    decodeAndCacheIconDeduplicated(
                        pm = pm,
                        packageName = app.packageName,
                        resolveInfo = resolveInfos[app.packageName],
                    )
                }
            } finally {
                activeBackgroundTasks.decrementAndGet()
            }
        }
    }

    private fun pruneUninstalledPackages(
        context: Context,
        installedPackages: Set<String>,
    ) {
        if (installedPackages.isEmpty()) return
        try {
            val cachedKeys = iconCache.snapshot().keys
            for (pkg in cachedKeys) {
                if (!installedPackages.contains(pkg)) {
                    evictIcon(pkg)
                }
            }

            val currentOrder = ConfigManager.getCustomAppOrder(context)
            if (currentOrder.isNotEmpty()) {
                val prunedOrder = currentOrder.filter { installedPackages.contains(it) }
                if (prunedOrder.size != currentOrder.size) {
                    ConfigManager.setCustomAppOrder(context, prunedOrder)
                }
            }

            val enabledPackages = ConfigManager.getEnabledPackages(context)
            if (enabledPackages != null) {
                val prunedEnabled = enabledPackages.filter { installedPackages.contains(it) }.toSet()
                if (prunedEnabled.size != enabledPackages.size) {
                    ConfigManager.setEnabledPackages(context, prunedEnabled)
                }
            }

            val customMappings = ConfigManager.getCustomMappings(context)
            if (customMappings.isNotEmpty()) {
                val invalidKeys = customMappings.filter { !installedPackages.contains(it.value) }.keys
                if (invalidKeys.isNotEmpty()) {
                    ConfigManager.removeCustomMappings(context, invalidKeys)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error pruning uninstalled packages", e)
        }
    }

    fun evictIcon(packageName: String) {
        packageVersions.computeIfAbsent(packageName) { AtomicLong(0L) }.incrementAndGet()
        iconCache.remove(packageName)
    }

    fun getCachedAppIcon(
        packageName: String,
        resources: Resources? = null,
    ): Drawable? = cloneDrawable(iconCache.get(packageName), resources)

    fun loadAppIconAsync(
        context: Context,
        packageName: String,
        onLoaded: (Drawable?) -> Unit,
    ) {
        val resources = context.resources
        val cached = iconCache.get(packageName)
        if (cached != null) {
            onLoaded(cloneDrawable(cached, resources))
            return
        }

        val shouldStartDecode: Boolean
        synchronized(iconRequestLock) {
            val rechecked = iconCache.get(packageName)
            if (rechecked != null) {
                onLoaded(cloneDrawable(rechecked, resources))
                return
            }
            val waiters = inFlightIconRequests[packageName]
            if (waiters != null) {
                waiters.add(onLoaded)
                shouldStartDecode = false
            } else {
                inFlightIconRequests[packageName] = mutableListOf(onLoaded)
                shouldStartDecode = true
            }
        }

        if (!shouldStartDecode) return

        val pm = context.packageManager
        val resolveInfo = cachedResolveInfos[packageName]
        val startVersion = getPackageVersion(packageName)

        activeBackgroundTasks.incrementAndGet()
        iconExecutor.execute {
            try {
                val decoded = decodeAppIcon(pm, packageName, resolveInfo)
                if (decoded != null && getPackageVersion(packageName) == startVersion) {
                    iconCache.put(packageName, decoded)
                }
                val callbacks =
                    synchronized(iconRequestLock) {
                        inFlightIconRequests.remove(packageName).orEmpty()
                    }
                if (callbacks.isNotEmpty()) {
                    mainHandler.post {
                        for (callback in callbacks) {
                            callback(cloneDrawable(decoded, resources))
                        }
                    }
                }
            } finally {
                activeBackgroundTasks.decrementAndGet()
            }
        }
    }

    fun bindAppIcon(
        imageView: ImageView,
        app: AppInfo,
    ) {
        val packageName = app.packageName
        imageView.setTag(R.id.tag_icon_package, packageName)

        val resources = imageView.resources
        val cached = iconCache.get(packageName) ?: app.icon
        if (cached != null) {
            imageView.setImageDrawable(cloneDrawable(cached, resources))
            return
        }

        imageView.setImageDrawable(null)
        loadAppIconAsync(imageView.context, packageName) { drawable ->
            if (imageView.getTag(R.id.tag_icon_package) == packageName && imageView.isAttachedToWindow) {
                imageView.setImageDrawable(drawable)
            }
        }
    }

    fun resolvePackageMetadataAndIconAsync(
        context: Context,
        packageName: String,
        onResolved: (label: String?, icon: Drawable?) -> Unit,
    ) {
        val pm = context.packageManager
        val resources = context.resources
        val startVersion = getPackageVersion(packageName)

        activeBackgroundTasks.incrementAndGet()
        iconExecutor.execute {
            try {
                var resolvedLabel: String? = null
                var resolvedIcon: Drawable? = null
                try {
                    val appInfo = pm.getApplicationInfo(packageName, 0)
                    resolvedLabel = pm.getApplicationLabel(appInfo).toString()
                    val cached = iconCache.get(packageName)
                    resolvedIcon =
                        if (cached != null) {
                            cached
                        } else {
                            val loadedIcon = pm.getApplicationIcon(appInfo)
                            if (getPackageVersion(packageName) == startVersion) {
                                iconCache.put(packageName, loadedIcon)
                            }
                            loadedIcon
                        }
                } catch (e: PackageManager.NameNotFoundException) {
                    resolvedLabel = null
                    resolvedIcon = null
                } catch (e: Exception) {
                    resolvedLabel = null
                    resolvedIcon = null
                }

                mainHandler.post {
                    onResolved(resolvedLabel, cloneDrawable(resolvedIcon, resources))
                }
            } finally {
                activeBackgroundTasks.decrementAndGet()
            }
        }
    }

    @Deprecated("Use bindAppIcon or loadAppIconAsync to avoid blocking the main thread")
    fun getAppIcon(
        context: Context,
        app: AppInfo,
    ): Drawable? {
        val cached = iconCache.get(app.packageName) ?: app.icon
        if (cached != null) {
            return cloneDrawable(cached, context.resources)
        }
        val decoded = decodeAppIcon(context.packageManager, app.packageName, cachedResolveInfos[app.packageName])
        if (decoded != null) {
            iconCache.put(app.packageName, decoded)
        }
        return cloneDrawable(decoded, context.resources)
    }

    private fun decodeAndCacheIconDeduplicated(
        pm: PackageManager,
        packageName: String,
        resolveInfo: ResolveInfo?,
    ) {
        synchronized(iconRequestLock) {
            if (iconCache.get(packageName) != null || inFlightIconRequests.containsKey(packageName)) {
                return
            }
            inFlightIconRequests[packageName] = mutableListOf()
        }

        val startVersion = getPackageVersion(packageName)
        val decoded = decodeAppIcon(pm, packageName, resolveInfo)
        if (decoded != null && getPackageVersion(packageName) == startVersion) {
            iconCache.put(packageName, decoded)
        }

        val callbacks =
            synchronized(iconRequestLock) {
                inFlightIconRequests.remove(packageName).orEmpty()
            }
        if (callbacks.isNotEmpty()) {
            mainHandler.post {
                for (callback in callbacks) {
                    callback(cloneDrawable(decoded))
                }
            }
        }
    }

    private fun decodeAppIcon(
        pm: PackageManager,
        packageName: String,
        resolveInfo: ResolveInfo?,
    ): Drawable? = try {
        if (resolveInfo != null) {
            resolveInfo.activityInfo?.loadIcon(pm) ?: pm.getApplicationIcon(packageName)
        } else {
            val intent = pm.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                val ri = pm.compatResolveActivity(intent, 0)
                ri?.activityInfo?.loadIcon(pm) ?: pm.getApplicationIcon(packageName)
            } else {
                pm.getApplicationIcon(packageName)
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun getPackageVersion(packageName: String): Long = packageVersions[packageName]?.get() ?: 0L

    private fun cloneDrawable(
        drawable: Drawable?,
        resources: Resources? = null,
    ): Drawable? {
        if (drawable == null) return null
        val state = drawable.constantState ?: return drawable
        return if (resources != null) {
            state.newDrawable(resources)
        } else {
            state.newDrawable()
        }
    }

    private fun estimateDrawableSizeKb(
        drawable: Drawable?,
        depth: Int,
    ): Int {
        if (drawable == null || depth > 3) return 1
        return when (drawable) {
            is BitmapDrawable -> {
                val bytes = drawable.bitmap?.allocationByteCount ?: 0
                (bytes / 1024).coerceAtLeast(1)
            }
            is AdaptiveIconDrawable -> {
                val fg = estimateDrawableSizeKb(drawable.foreground, depth + 1)
                val bg = estimateDrawableSizeKb(drawable.background, depth + 1)
                (fg + bg).coerceAtLeast(1)
            }
            is LayerDrawable -> {
                var total = 0
                for (i in 0 until drawable.numberOfLayers) {
                    total += estimateDrawableSizeKb(drawable.getDrawable(i), depth + 1)
                }
                total.coerceAtLeast(1)
            }
            else -> {
                val w = drawable.intrinsicWidth
                val h = drawable.intrinsicHeight
                if (w > 0 && h > 0) {
                    ((w.toLong() * h.toLong() * 4L) / 1024L).toInt().coerceAtLeast(1)
                } else {
                    1
                }
            }
        }
    }

    private fun loadAppsFromPackageManager(
        context: Context,
        pm: PackageManager = context.packageManager,
    ): LoadedAppsResult {
        val appsMap = mutableMapOf<String, AppInfo>()
        val resolveInfoMap = mutableMapOf<String, ResolveInfo>()
        val selfPkg = context.packageName

        // 1. Query Leanback Launcher apps (primary TV interface apps)
        val leanbackIntent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            }
        val leanbackList = pm.compatQueryIntentActivities(leanbackIntent, 0)
        for (ri in leanbackList) {
            val pkg = ri.activityInfo.packageName
            if (pkg == selfPkg) continue
            try {
                val rawLabel =
                    try {
                        ri.loadLabel(pm).toString()
                    } catch (e: Exception) {
                        ""
                    }
                val appLabel =
                    try {
                        pm.getApplicationLabel(ri.activityInfo.applicationInfo).toString()
                    } catch (e: Exception) {
                        ""
                    }
                val label =
                    when {
                        appLabel.isNotBlank() && !appLabel.contains('.') -> appLabel
                        rawLabel.isNotBlank() && !rawLabel.contains('.') -> rawLabel
                        rawLabel.isNotBlank() -> rawLabel.substringAfterLast('.')
                        else -> pkg.substringAfterLast('.')
                    }
                val actName = ri.activityInfo.name ?: ""
                if (ConfigManager.isSystemExcludedApp(context, pkg, actName, label)) continue

                appsMap[pkg] = AppInfo(label, pkg, null)
                resolveInfoMap[pkg] = ri
            } catch (e: Exception) {
                // Ignore single package resolution failure
            }
        }

        // 2. Query Standard Launcher apps as fallback (sideloaded or non-leanback apps)
        val standardIntent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        val standardList = pm.compatQueryIntentActivities(standardIntent, 0)
        for (ri in standardList) {
            val pkg = ri.activityInfo.packageName
            if (pkg == selfPkg || appsMap.containsKey(pkg)) continue
            try {
                val rawLabel =
                    try {
                        ri.loadLabel(pm).toString()
                    } catch (e: Exception) {
                        ""
                    }
                val appLabel =
                    try {
                        pm.getApplicationLabel(ri.activityInfo.applicationInfo).toString()
                    } catch (e: Exception) {
                        ""
                    }
                val label =
                    when {
                        appLabel.isNotBlank() && !appLabel.contains('.') -> appLabel
                        rawLabel.isNotBlank() && !rawLabel.contains('.') -> rawLabel
                        rawLabel.isNotBlank() -> rawLabel.substringAfterLast('.')
                        else -> pkg.substringAfterLast('.')
                    }
                val actName = ri.activityInfo.name ?: ""
                if (ConfigManager.isSystemExcludedApp(context, pkg, actName, label)) continue

                appsMap[pkg] = AppInfo(label, pkg, null)
                resolveInfoMap[pkg] = ri
            } catch (e: Exception) {
                // Ignore single package resolution failure
            }
        }

        return LoadedAppsResult(appsMap.values.toList(), resolveInfoMap)
    }

    internal fun resetForTesting() {
        prewarmGeneration.incrementAndGet()
        cachedAllApps = emptyList()
        cachedResolveInfos = emptyMap()
        iconCache.evictAll()
        synchronized(iconRequestLock) {
            inFlightIconRequests.clear()
        }
        packageVersions.clear()
        synchronized(listeners) {
            listeners.clear()
        }
        isInitialized.set(false)
        isFetching.set(false)
    }

    internal fun setCachedAppsForTesting(
        apps: List<AppInfo>,
        resolveInfos: Map<String, ResolveInfo> = emptyMap(),
    ) {
        cachedAllApps = apps
        cachedResolveInfos = resolveInfos
        isInitialized.set(true)
    }

    internal fun isIconCachedForTesting(packageName: String): Boolean = iconCache.get(packageName) != null

    internal fun getCachedIconCountForTesting(): Int = iconCache.snapshot().size

    internal fun awaitBackgroundTasksForTesting(timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (activeBackgroundTasks.get() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        return activeBackgroundTasks.get() == 0
    }
}
