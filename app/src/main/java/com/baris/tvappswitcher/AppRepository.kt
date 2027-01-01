package com.baris.tvappswitcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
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
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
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

    @VisibleForTesting
    internal const val PACKAGE_CHANGE_DEBOUNCE_MS = 300L

    private val refreshExecutor: ExecutorService =
        Executors.newSingleThreadExecutor(backgroundThreadFactory("AppRepo-Refresh"))
    private val iconExecutor: ExecutorService =
        Executors.newFixedThreadPool(2, backgroundThreadFactory("AppRepo-Icon"))
    private val prewarmExecutor: ExecutorService =
        Executors.newSingleThreadExecutor(backgroundThreadFactory("AppRepo-Prewarm"))
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fetchLock = Any()

    @Volatile
    private var cachedAllApps: List<AppInfo> = emptyList()

    @Volatile
    private var cachedAppsByPackage: Map<String, AppInfo> = emptyMap()

    @Volatile
    private var cachedResolveInfos: Map<String, ResolveInfo> = emptyMap()

    @Volatile
    private var hasLoadedOnce: Boolean = false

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
    private val packageRefreshLock = Any()
    private var pendingPackageRefreshRunnable: Runnable? = null

    private val isInitialized = AtomicBoolean(false)
    private var registeredContext: Context? = null
    private var inFlightFuture: CompletableFuture<List<AppInfo>>? = null
    private val pendingCallbacks = mutableListOf<() -> Unit>()
    private val activeBackgroundTasks = AtomicInteger(0)

    private val listeners = mutableListOf<() -> Unit>()

    @VisibleForTesting
    internal val scanCount = AtomicInteger(0)

    @VisibleForTesting
    internal val mainThreadScanCount = AtomicInteger(0)

    @VisibleForTesting
    internal val loadLabelCallCount = AtomicInteger(0)

    @VisibleForTesting
    internal val getApplicationLabelCallCount = AtomicInteger(0)

    @VisibleForTesting
    internal val filteredAndSortedCallCount = AtomicInteger(0)

    @VisibleForTesting
    internal val bindAppIconCallCount = AtomicInteger(0)

    @VisibleForTesting
    internal val prewarmPassCount = AtomicInteger(0)

    @VisibleForTesting
    @Volatile
    internal var onBeforeScanForTesting: (() -> Unit)? = null

    private data class LoadedAppsResult(
        val apps: List<AppInfo>,
        val appsByPackage: Map<String, AppInfo>,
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

    private data class PrewarmDecodeResult(
        val sizeKb: Int,
        val budgetExceeded: Boolean,
    )

    internal fun onPackageChanged(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action ?: return
        val packageName = intent.data?.schemeSpecificPart
        val isReplacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        if (isReplacing &&
            (action == Intent.ACTION_PACKAGE_REMOVED || action == Intent.ACTION_PACKAGE_ADDED)
        ) {
            Log.d(TAG, "Ignoring intermediate package replacement broadcast: $action for $packageName")
            return
        }
        Log.d(TAG, "Package change detected: $action for $packageName")
        if (packageName != null &&
            (action == Intent.ACTION_PACKAGE_REMOVED || action == Intent.ACTION_PACKAGE_REPLACED)
        ) {
            evictIcon(packageName)
        }
        scheduleDebouncedRefresh(context.applicationContext)
    }

    private fun scheduleDebouncedRefresh(appContext: Context) {
        synchronized(packageRefreshLock) {
            pendingPackageRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            val runnable =
                object : Runnable {
                    override fun run() {
                        synchronized(packageRefreshLock) {
                            if (pendingPackageRefreshRunnable === this) {
                                pendingPackageRefreshRunnable = null
                            }
                        }
                        refreshAppsAsync(appContext)
                    }
                }
            pendingPackageRefreshRunnable = runnable
            mainHandler.postDelayed(runnable, PACKAGE_CHANGE_DEBOUNCE_MS)
        }
    }

    fun onVisibilityChanged(context: Context) {
        val appContext = context.applicationContext
        val apps = cachedAllApps
        val resolveInfos = cachedResolveInfos

        val notifyListeners = {
            val registeredListeners = synchronized(listeners) { listeners.toList() }
            registeredListeners.forEach { it.invoke() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            notifyListeners()
        } else {
            mainHandler.post(notifyListeners)
        }

        if (apps.isNotEmpty()) {
            prewarmIconsAsync(appContext, appContext.packageManager, apps, resolveInfos)
        }
    }

    fun init(context: Context) {
        if (isInitialized.compareAndSet(false, true)) {
            val appContext = context.applicationContext
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_PACKAGE_ADDED)
                    addAction(Intent.ACTION_PACKAGE_REMOVED)
                    addAction(Intent.ACTION_PACKAGE_REPLACED)
                    addDataScheme("package")
                }
            ContextCompat.registerReceiver(
                appContext,
                packageChangeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            registeredContext = appContext
            if (!hasLoadedOnce) {
                refreshAppsAsync(appContext)
            }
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

    fun hasCachedApps(): Boolean = hasLoadedOnce

    fun isScanInFlight(): Boolean = synchronized(fetchLock) { inFlightFuture != null }

    fun getCachedApps(): List<AppInfo> = cachedAllApps

    fun getCachedApp(packageName: String): AppInfo? = cachedAppsByPackage[packageName]

    fun getCachedFilteredAndSortedApps(context: Context): List<AppInfo> {
        filteredAndSortedCallCount.incrementAndGet()
        return filterAndSortApps(context, cachedAllApps)
    }

    fun getAllAppsAsync(
        context: Context,
        onLoaded: (List<AppInfo>) -> Unit,
    ) {
        if (!isInitialized.get()) {
            init(context)
        }
        if (hasLoadedOnce) {
            onLoaded(cachedAllApps)
            return
        }
        startOrJoinScan(
            appContext = context.applicationContext,
            pm = context.packageManager,
            onComplete = { onLoaded(cachedAllApps) },
            onlyIfNotLoaded = true,
        )
    }

    @WorkerThread
    fun getAllApps(context: Context): List<AppInfo> {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val message = "AppRepository.getAllApps() must not be called on the main thread; use getAllAppsAsync() or getCachedApp()."
            if (isDebuggable(context)) {
                throw IllegalStateException(message)
            }
            Log.w(TAG, message)
        }
        if (!isInitialized.get()) {
            init(context)
        }
        if (hasLoadedOnce) {
            return cachedAllApps
        }
        val future = startOrJoinScan(context.applicationContext, context.packageManager, onComplete = null)
        return try {
            future.get()
        } catch (e: Exception) {
            Log.e(TAG, "Interrupted while awaiting in-flight app scan", e)
            cachedAllApps
        }
    }

    private fun isDebuggable(context: Context): Boolean = try {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    } catch (_: Exception) {
        false
    }

    private fun filterAndSortApps(
        context: Context,
        allApps: List<AppInfo>,
    ): List<AppInfo> {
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
        startOrJoinScan(context.applicationContext, context.packageManager, onComplete)
    }

    private fun startOrJoinScan(
        appContext: Context,
        pm: PackageManager,
        onComplete: (() -> Unit)?,
        onlyIfNotLoaded: Boolean = false,
    ): CompletableFuture<List<AppInfo>> {
        var invokeImmediately = false
        val shouldStartScan: Boolean
        val future: CompletableFuture<List<AppInfo>>
        synchronized(fetchLock) {
            if (onlyIfNotLoaded && hasLoadedOnce) {
                invokeImmediately = true
                shouldStartScan = false
                future = CompletableFuture.completedFuture(cachedAllApps)
            } else {
                if (onComplete != null) {
                    pendingCallbacks.add(onComplete)
                }
                val existing = inFlightFuture
                if (existing != null) {
                    shouldStartScan = false
                    future = existing
                } else {
                    shouldStartScan = true
                    future = CompletableFuture()
                    inFlightFuture = future
                }
            }
        }

        if (invokeImmediately) {
            onComplete?.invoke()
            return future
        }

        if (!shouldStartScan) {
            return future
        }

        activeBackgroundTasks.incrementAndGet()
        refreshExecutor.execute {
            var loadedApps: List<AppInfo> = cachedAllApps
            var loadedResolveInfos: Map<String, ResolveInfo> = cachedResolveInfos
            var scanSucceeded = false
            try {
                onBeforeScanForTesting?.invoke()
                val loaded = loadAppsWithResolveInfos(appContext, pm)
                loadedApps = loaded.apps
                loadedResolveInfos = loaded.resolveInfos
                cachedAllApps = loaded.apps
                cachedAppsByPackage = loaded.appsByPackage
                cachedResolveInfos = loaded.resolveInfos
                hasLoadedOnce = true
                scanSucceeded = true
                pruneUninstalledPackages(appContext, loaded.apps.map { it.packageName }.toSet())
                Log.d(TAG, "Cached ${loaded.apps.size} TV apps successfully in background")
            } catch (e: Exception) {
                Log.e(TAG, "Error loading installed TV apps in background", e)
            } finally {
                val callbacksToRun: List<() -> Unit>
                synchronized(fetchLock) {
                    callbacksToRun = pendingCallbacks.toList()
                    pendingCallbacks.clear()
                    if (inFlightFuture === future) {
                        inFlightFuture = null
                    }
                }
                if (scanSucceeded || callbacksToRun.isNotEmpty()) {
                    mainHandler.post {
                        callbacksToRun.forEach { it.invoke() }
                        if (scanSucceeded) {
                            val registeredListeners = synchronized(listeners) { listeners.toList() }
                            registeredListeners.forEach { it.invoke() }
                        }
                    }
                }
                if (scanSucceeded) {
                    prewarmIconsAsync(appContext, pm, loadedApps, loadedResolveInfos)
                }
                future.complete(loadedApps)
                activeBackgroundTasks.decrementAndGet()
            }
        }
        return future
    }

    private fun prewarmIconsAsync(
        context: Context,
        pm: PackageManager,
        apps: List<AppInfo>,
        resolveInfos: Map<String, ResolveInfo>,
    ) {
        val generation = prewarmGeneration.incrementAndGet()
        if (apps.isEmpty()) return

        val enabledApps = filterAndSortApps(context, apps)
        if (enabledApps.isEmpty()) return

        prewarmPassCount.incrementAndGet()
        activeBackgroundTasks.incrementAndGet()
        prewarmExecutor.execute {
            try {
                var cumulativePrewarmedKb = 0
                for (app in enabledApps) {
                    if (prewarmGeneration.get() != generation) {
                        return@execute
                    }
                    val existing = iconCache.get(app.packageName)
                    if (existing != null) {
                        cumulativePrewarmedKb += estimateDrawableSizeKb(existing, depth = 0).coerceAtLeast(1)
                        if (cumulativePrewarmedKb >= iconCacheMaxSizeKb) {
                            break
                        }
                        continue
                    }
                    val remainingBudgetKb = iconCacheMaxSizeKb - cumulativePrewarmedKb
                    if (remainingBudgetKb <= 0) {
                        break
                    }
                    val result =
                        decodeAndCacheIconDeduplicated(
                            pm = pm,
                            packageName = app.packageName,
                            resolveInfo = resolveInfos[app.packageName],
                            remainingBudgetKb = remainingBudgetKb,
                        )
                    if (result.budgetExceeded) {
                        break
                    }
                    cumulativePrewarmedKb += result.sizeKb
                    if (cumulativePrewarmedKb >= iconCacheMaxSizeKb) {
                        break
                    }
                }
            } finally {
                activeBackgroundTasks.decrementAndGet()
            }
        }
    }

    @VisibleForTesting
    internal fun awaitInFlightScanForTesting(timeoutMs: Long = 5_000L) {
        val future = synchronized(fetchLock) { inFlightFuture } ?: return
        future.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    @VisibleForTesting
    internal fun resetForTesting() {
        prewarmGeneration.incrementAndGet()
        synchronized(packageRefreshLock) {
            pendingPackageRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingPackageRefreshRunnable = null
        }
        val activeFuture = synchronized(fetchLock) { inFlightFuture }
        if (activeFuture != null) {
            try {
                activeFuture.get(5_000L, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
            }
        }
        synchronized(fetchLock) {
            inFlightFuture = null
            pendingCallbacks.clear()
        }
        synchronized(listeners) {
            listeners.clear()
        }
        registeredContext?.let { ctx ->
            try {
                ctx.unregisterReceiver(packageChangeReceiver)
            } catch (_: Exception) {
            }
        }
        registeredContext = null
        isInitialized.set(false)
        cachedAllApps = emptyList()
        cachedAppsByPackage = emptyMap()
        cachedResolveInfos = emptyMap()
        hasLoadedOnce = false
        iconCache.evictAll()
        synchronized(iconRequestLock) {
            inFlightIconRequests.clear()
        }
        packageVersions.clear()
        scanCount.set(0)
        mainThreadScanCount.set(0)
        loadLabelCallCount.set(0)
        getApplicationLabelCallCount.set(0)
        filteredAndSortedCallCount.set(0)
        bindAppIconCallCount.set(0)
        prewarmPassCount.set(0)
        onBeforeScanForTesting = null
    }

    @VisibleForTesting
    internal fun pruneUninstalledPackages(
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
                val invalidKeys =
                    customMappings
                        .filter { !SystemAction.isActionTarget(it.value) && !installedPackages.contains(it.value) }
                        .keys
                if (invalidKeys.isNotEmpty()) {
                    ConfigManager.removeCustomMappings(context, invalidKeys)
                }
            }

            val excludedKeyPackages = ConfigManager.getExcludedKeyPackages(context)
            if (excludedKeyPackages.isNotEmpty()) {
                val prunedExcluded = excludedKeyPackages.filter { installedPackages.contains(it) }.toSet()
                if (prunedExcluded.size != excludedKeyPackages.size) {
                    ConfigManager.setExcludedKeyPackages(context, prunedExcluded)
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
        bindAppIconCallCount.incrementAndGet()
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
                    val appInfo = pm.compatGetApplicationInfo(packageName, 0)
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

    private fun decodeAndCacheIconDeduplicated(
        pm: PackageManager,
        packageName: String,
        resolveInfo: ResolveInfo?,
        remainingBudgetKb: Int? = null,
    ): PrewarmDecodeResult {
        synchronized(iconRequestLock) {
            val existing = iconCache.get(packageName)
            if (existing != null) {
                return PrewarmDecodeResult(
                    sizeKb = estimateDrawableSizeKb(existing, depth = 0).coerceAtLeast(1),
                    budgetExceeded = false,
                )
            }
            if (inFlightIconRequests.containsKey(packageName)) {
                return PrewarmDecodeResult(sizeKb = 0, budgetExceeded = false)
            }
            inFlightIconRequests[packageName] = mutableListOf()
        }

        val startVersion = getPackageVersion(packageName)
        val decoded = decodeAppIcon(pm, packageName, resolveInfo)
        val decodedSizeKb =
            if (decoded != null) {
                estimateDrawableSizeKb(decoded, depth = 0).coerceAtLeast(1)
            } else {
                0
            }
        val budgetExceeded = remainingBudgetKb != null && decoded != null && decodedSizeKb > remainingBudgetKb
        if (decoded != null && !budgetExceeded && getPackageVersion(packageName) == startVersion) {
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
        return PrewarmDecodeResult(
            sizeKb = if (decoded != null && !budgetExceeded) decodedSizeKb else 0,
            budgetExceeded = budgetExceeded,
        )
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

    private fun resolveAppLabel(
        pm: PackageManager,
        ri: ResolveInfo,
        pkg: String,
    ): String {
        val appLabel =
            try {
                getApplicationLabelCallCount.incrementAndGet()
                pm.getApplicationLabel(ri.activityInfo.applicationInfo).toString()
            } catch (e: Exception) {
                ""
            }
        if (appLabel.isNotBlank() && !appLabel.contains('.')) {
            return appLabel
        }

        val rawLabel =
            try {
                loadLabelCallCount.incrementAndGet()
                ri.loadLabel(pm).toString()
            } catch (e: Exception) {
                ""
            }
        return when {
            rawLabel.isNotBlank() && !rawLabel.contains('.') -> rawLabel
            rawLabel.isNotBlank() -> rawLabel.substringAfterLast('.')
            else -> pkg.substringAfterLast('.')
        }
    }

    @VisibleForTesting
    internal fun loadAppsFromPackageManager(context: Context): List<AppInfo> = loadAppsWithResolveInfos(context, context.packageManager).apps

    private fun loadAppsWithResolveInfos(
        context: Context,
        pm: PackageManager = context.packageManager,
    ): LoadedAppsResult {
        scanCount.incrementAndGet()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            mainThreadScanCount.incrementAndGet()
        }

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
                val actName = ri.activityInfo.name ?: ""
                if (ConfigManager.isSystemExcludedPackageOrActivity(context, pkg, actName)) continue
                val label = resolveAppLabel(pm, ri, pkg)
                if (ConfigManager.isSystemExcludedLabel(context, label)) continue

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
                val actName = ri.activityInfo.name ?: ""
                if (ConfigManager.isSystemExcludedPackageOrActivity(context, pkg, actName)) continue
                val label = resolveAppLabel(pm, ri, pkg)
                if (ConfigManager.isSystemExcludedLabel(context, label)) continue

                appsMap[pkg] = AppInfo(label, pkg, null)
                resolveInfoMap[pkg] = ri
            } catch (e: Exception) {
                // Ignore single package resolution failure
            }
        }

        return LoadedAppsResult(
            apps = appsMap.values.toList(),
            appsByPackage = appsMap.toMap(),
            resolveInfos = resolveInfoMap,
        )
    }

    internal fun setCachedAppsForTesting(
        apps: List<AppInfo>,
        resolveInfos: Map<String, ResolveInfo> = emptyMap(),
    ) {
        cachedAllApps = apps
        cachedAppsByPackage = apps.associateBy { it.packageName }
        cachedResolveInfos = resolveInfos
        hasLoadedOnce = true
        isInitialized.set(true)
    }

    internal fun isIconCachedForTesting(packageName: String): Boolean = iconCache.get(packageName) != null

    internal fun getCachedIconCountForTesting(): Int = iconCache.snapshot().size

    internal fun getIconCacheMaxSizeKbForTesting(): Int = iconCacheMaxSizeKb

    internal fun getIconCacheEvictionCountForTesting(): Int = iconCache.evictionCount()

    internal fun awaitBackgroundTasksForTesting(timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (activeBackgroundTasks.get() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        return activeBackgroundTasks.get() == 0
    }
}
