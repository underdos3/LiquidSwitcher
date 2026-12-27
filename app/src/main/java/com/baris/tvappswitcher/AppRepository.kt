package com.baris.tvappswitcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * High-performance in-memory repository for installed TV applications.
 *
 * Pre-fetches and caches app metadata and icons asynchronously off the UI thread
 * so that opening the dock overlay or triggering app switching happens in 0ms (zero jank).
 * Automatically monitors package addition, removal, and updates via broadcast.
 */
object AppRepository {
    private const val TAG = "AppRepository"
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fetchLock = Any()

    @Volatile
    private var cachedAllApps: List<AppInfo> = emptyList()

    @Volatile
    private var hasLoadedOnce: Boolean = false

    private val iconCache = android.util.LruCache<String, android.graphics.drawable.Drawable>(30)

    private val isInitialized = AtomicBoolean(false)
    private var registeredContext: Context? = null
    private var inFlightFuture: CompletableFuture<List<AppInfo>>? = null
    private val pendingCallbacks = mutableListOf<() -> Unit>()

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
    @Volatile
    internal var onBeforeScanForTesting: (() -> Unit)? = null

    private val packageChangeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                Log.d(TAG, "Package change detected: ${intent?.action} for ${intent?.data?.schemeSpecificPart}")
                context?.let { refreshAppsAsync(it.applicationContext) }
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

    fun getCachedFilteredAndSortedApps(context: Context): List<AppInfo> = filterAndSortApps(context, cachedAllApps)

    fun getAllApps(context: Context): List<AppInfo> {
        if (!isInitialized.get()) {
            init(context)
        }
        if (hasLoadedOnce) {
            return cachedAllApps
        }
        val future = startOrJoinScan(context.applicationContext, onComplete = null)
        return try {
            future.get()
        } catch (e: Exception) {
            Log.e(TAG, "Interrupted while awaiting in-flight app scan", e)
            cachedAllApps
        }
    }

    fun getFilteredAndSortedApps(context: Context): List<AppInfo> = filterAndSortApps(context, getAllApps(context))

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
        startOrJoinScan(context.applicationContext, onComplete)
    }

    private fun startOrJoinScan(
        appContext: Context,
        onComplete: (() -> Unit)?,
    ): CompletableFuture<List<AppInfo>> {
        val shouldStartScan: Boolean
        val future: CompletableFuture<List<AppInfo>>
        synchronized(fetchLock) {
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

        if (!shouldStartScan) {
            return future
        }

        executor.execute {
            var loaded: List<AppInfo> = cachedAllApps
            var scanSucceeded = false
            try {
                onBeforeScanForTesting?.invoke()
                loaded = loadAppsFromPackageManager(appContext)
                cachedAllApps = loaded
                hasLoadedOnce = true
                scanSucceeded = true
                pruneUninstalledPackages(appContext, loaded.map { it.packageName }.toSet())
                Log.d(TAG, "Cached ${loaded.size} TV apps successfully in background")
            } catch (e: Exception) {
                Log.e(TAG, "Error loading installed TV apps in background", e)
            } finally {
                synchronized(fetchLock) {
                    val callbacksToRun = pendingCallbacks.toList()
                    pendingCallbacks.clear()
                    if (scanSucceeded || callbacksToRun.isNotEmpty()) {
                        mainHandler.post {
                            callbacksToRun.forEach { it.invoke() }
                            if (scanSucceeded) {
                                val registeredListeners = synchronized(listeners) { listeners.toList() }
                                registeredListeners.forEach { it.invoke() }
                            }
                        }
                    }
                    if (inFlightFuture === future) {
                        inFlightFuture = null
                    }
                }
                future.complete(loaded)
            }
        }
        return future
    }

    @VisibleForTesting
    internal fun awaitInFlightScanForTesting(timeoutMs: Long = 5_000L) {
        val future = synchronized(fetchLock) { inFlightFuture } ?: return
        future.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    @VisibleForTesting
    internal fun resetForTesting() {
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
        hasLoadedOnce = false
        iconCache.evictAll()
        scanCount.set(0)
        mainThreadScanCount.set(0)
        loadLabelCallCount.set(0)
        getApplicationLabelCallCount.set(0)
        onBeforeScanForTesting = null
    }

    @VisibleForTesting
    internal fun pruneUninstalledPackages(
        context: Context,
        installedPackages: Set<String>,
    ) {
        if (installedPackages.isEmpty()) return
        try {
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

    fun getAppIcon(
        context: Context,
        app: AppInfo,
    ): android.graphics.drawable.Drawable? {
        app.icon?.let { return it }
        val cached = iconCache.get(app.packageName)
        if (cached != null) {
            app.icon = cached
            return cached
        }

        return try {
            val pm = context.packageManager
            val intent = pm.getLaunchIntentForPackage(app.packageName)
            val drawable =
                if (intent != null) {
                    val ri = pm.compatResolveActivity(intent, 0)
                    ri?.activityInfo?.loadIcon(pm) ?: pm.getApplicationIcon(app.packageName)
                } else {
                    pm.getApplicationIcon(app.packageName)
                }
            iconCache.put(app.packageName, drawable)
            app.icon = drawable
            drawable
        } catch (e: Exception) {
            null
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
    internal fun loadAppsFromPackageManager(context: Context): List<AppInfo> {
        scanCount.incrementAndGet()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            mainThreadScanCount.incrementAndGet()
        }

        val pm = context.packageManager
        val appsMap = mutableMapOf<String, AppInfo>()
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
            } catch (e: Exception) {
                // Ignore single package resolution failure
            }
        }

        return appsMap.values.toList()
    }
}
