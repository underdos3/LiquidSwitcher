package com.baris.tvappswitcher

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.annotation.VisibleForTesting
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@Serializable
data class OemExclusions(
    val excludedPackages: List<String> = emptyList(),
    val excludedKeywords: List<String> = emptyList(),
    val excludedLabels: List<String> = emptyList(),
)

object ConfigManager {
    private const val PREFS_NAME = "tv_switcher_prefs"
    private const val KEY_NEXT = "key_switch_next"
    private const val KEY_PREV = "key_switch_prev"
    private const val KEY_SWITCH_DELAY = "switch_delay_seconds"
    private const val KEY_CUSTOM_MAPPINGS = "custom_mappings"
    private const val KEY_ENABLED_PACKAGES = "enabled_packages"
    private const val KEY_EXCLUDED_KEY_PACKAGES = "excluded_key_packages"
    private const val KEY_IS_LISTENING = "is_listening"
    private const val KEY_LISTENING_TARGET = "listening_target"
    private const val KEY_SORT_MODE = "app_sort_mode"
    private const val KEY_CUSTOM_APP_ORDER = "custom_app_order"
    private const val KEY_APP_RECENCY = "app_recency_timestamps"
    private const val KEY_DOCK_SCALE = "dock_scale_percent"
    private const val KEY_DOCK_TRANSPARENCY = "dock_transparency_percent"
    private const val KEY_SOUND_EFFECTS_ENABLED = "sound_effects_enabled"
    private const val KEY_DOCK_BOTTOM_MARGIN = "dock_bottom_margin_dp"
    private const val KEY_DOCK_BACKGROUND_DIM = "dock_background_dim_percent"
    private const val KEY_SINGLE_KEY_MODE = "single_key_mode"
    private const val KEY_SHOW_COUNTDOWN_BAR = "show_countdown_bar"
    private const val KEY_SHOW_APP_NAME = "show_app_name"

    private val json = Json { ignoreUnknownKeys = true }

    private val cacheLock = Any()
    private var cachedPrefs: SharedPreferences? = null
    private var cacheGeneration: Long = 0L

    private var cachedCustomAppOrder: List<String>? = null
    private var cachedCustomAppOrderRaw: String? = null

    private var cachedAppRecency: Map<String, Long>? = null
    private var cachedAppRecencyRaw: String? = null
    private var hasPendingRecencyWrite: Boolean = false
    private var pendingRecencyFuture: ScheduledFuture<*>? = null

    private var cachedCustomMappings: Map<Int, String>? = null
    private var cachedCustomMappingsRaw: String? = null

    private var cachedExcludedKeyPackages: Set<String>? = null
    private var cachedExcludedKeyPackagesRaw: String? = null

    private const val DEFAULT_RECENCY_FLUSH_DELAY_MS = 250L

    @VisibleForTesting
    internal var recencyFlushDelayMs: Long = DEFAULT_RECENCY_FLUSH_DELAY_MS

    @VisibleForTesting
    internal var customMappingsDecodeCount: Int = 0
        private set

    @VisibleForTesting
    internal var appRecencyDecodeCount: Int = 0
        private set

    @VisibleForTesting
    internal var customAppOrderDecodeCount: Int = 0
        private set

    @VisibleForTesting
    internal var excludedKeyPackagesDecodeCount: Int = 0
        private set

    @VisibleForTesting
    internal var dockStyleWriteCount: Int = 0
        private set

    private val recencyWriteExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "ConfigManager-RecencyWriter").apply {
                isDaemon = true
            }
        }

    // Keep a strong reference because SharedPreferences holds listeners weakly.
    private val prefsChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
            synchronized(cacheLock) {
                if (sharedPreferences !== cachedPrefs) return@synchronized
                when (key) {
                    null -> invalidateAllCachesLocked()
                    KEY_CUSTOM_MAPPINGS -> {
                        val raw = sharedPreferences.getString(KEY_CUSTOM_MAPPINGS, null)
                        if (raw != cachedCustomMappingsRaw) {
                            cachedCustomMappings = null
                            cachedCustomMappingsRaw = null
                        }
                    }
                    KEY_CUSTOM_APP_ORDER -> {
                        val raw = sharedPreferences.getString(KEY_CUSTOM_APP_ORDER, null)
                        if (raw != cachedCustomAppOrderRaw) {
                            cachedCustomAppOrder = null
                            cachedCustomAppOrderRaw = null
                        }
                    }
                    KEY_EXCLUDED_KEY_PACKAGES -> {
                        val raw = sharedPreferences.getString(KEY_EXCLUDED_KEY_PACKAGES, null)
                        if (raw != cachedExcludedKeyPackagesRaw) {
                            cachedExcludedKeyPackages = null
                            cachedExcludedKeyPackagesRaw = null
                        }
                    }
                    KEY_APP_RECENCY -> {
                        val raw = sharedPreferences.getString(KEY_APP_RECENCY, null)
                        if (raw == null || (!hasPendingRecencyWrite && raw != cachedAppRecencyRaw)) {
                            pendingRecencyFuture?.cancel(false)
                            pendingRecencyFuture = null
                            hasPendingRecencyWrite = false
                            cachedAppRecency = null
                            cachedAppRecencyRaw = null
                            cacheGeneration++
                        }
                    }
                }
            }
        }

    private val oemExclusionsLock = Any()

    @Volatile
    private var cachedOemExclusions: OemExclusions? = null

    @VisibleForTesting
    internal var oemExclusionsParseCount = 0
        private set

    private fun ensureCacheBoundLocked(prefs: SharedPreferences) {
        if (cachedPrefs !== prefs) {
            cachedPrefs?.unregisterOnSharedPreferenceChangeListener(prefsChangeListener)
            invalidateAllCachesLocked()
            cachedPrefs = prefs
            prefs.registerOnSharedPreferenceChangeListener(prefsChangeListener)
        }
    }

    private fun invalidateAllCachesLocked() {
        pendingRecencyFuture?.cancel(false)
        pendingRecencyFuture = null
        hasPendingRecencyWrite = false
        cachedCustomAppOrder = null
        cachedCustomAppOrderRaw = null
        cachedAppRecency = null
        cachedAppRecencyRaw = null
        cachedCustomMappings = null
        cachedCustomMappingsRaw = null
        cachedExcludedKeyPackages = null
        cachedExcludedKeyPackagesRaw = null
        cacheGeneration++
    }

    @VisibleForTesting
    internal fun clearCacheForTesting() {
        synchronized(cacheLock) {
            cachedPrefs?.unregisterOnSharedPreferenceChangeListener(prefsChangeListener)
            cachedPrefs = null
            invalidateAllCachesLocked()
            customMappingsDecodeCount = 0
            appRecencyDecodeCount = 0
            customAppOrderDecodeCount = 0
            excludedKeyPackagesDecodeCount = 0
            dockStyleWriteCount = 0
            recencyFlushDelayMs = DEFAULT_RECENCY_FLUSH_DELAY_MS
        }
        synchronized(oemExclusionsLock) {
            cachedOemExclusions = null
            oemExclusionsParseCount = 0
        }
    }

    @VisibleForTesting
    internal fun flushRecencyWritesForTesting(timeoutMs: Long = 5_000L) {
        val target: Pair<SharedPreferences, Long> =
            synchronized(cacheLock) {
                val prefs = cachedPrefs ?: return
                if (!hasPendingRecencyWrite) return
                pendingRecencyFuture?.cancel(false)
                pendingRecencyFuture = null
                prefs to cacheGeneration
            }
        recencyWriteExecutor
            .submit { persistRecencySnapshot(target.first, target.second) }
            .get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    enum class SortMode(
        val key: String,
    ) {
        NAME("NAME"),
        RECENCY("RECENCY"),
        CUSTOM("CUSTOM"),
        ;

        companion object {
            fun fromKey(key: String?): SortMode = entries.find { it.key.equals(key, ignoreCase = true) } ?: NAME
        }
    }

    sealed class KeyBindingTarget {
        data object SwitchNext : KeyBindingTarget()

        data object SwitchPrev : KeyBindingTarget()

        data class CustomShortcut(
            val keyCode: Int,
        ) : KeyBindingTarget()
    }

    sealed class KeyBindingConflict {
        data object SwitchNext : KeyBindingConflict()

        data object SwitchPrev : KeyBindingConflict()

        data class CustomShortcut(
            val keyCode: Int,
            val target: String,
        ) : KeyBindingConflict()
    }

    fun getPrefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getNextKey(context: Context): Int = getPrefs(context).getInt(KEY_NEXT, KeyEvent.KEYCODE_CHANNEL_UP)

    fun setNextKey(
        context: Context,
        keyCode: Int,
    ) {
        getPrefs(context).edit().putInt(KEY_NEXT, keyCode).apply()
    }

    fun getPrevKey(context: Context): Int = getPrefs(context).getInt(KEY_PREV, KeyEvent.KEYCODE_CHANNEL_DOWN)

    fun setPrevKey(
        context: Context,
        keyCode: Int,
    ) {
        getPrefs(context).edit().putInt(KEY_PREV, keyCode).apply()
    }

    fun findKeyBindingConflict(
        context: Context,
        keyCode: Int,
        excludeTarget: KeyBindingTarget? = null,
    ): KeyBindingConflict? {
        if (excludeTarget != KeyBindingTarget.SwitchNext && getNextKey(context) == keyCode) {
            return KeyBindingConflict.SwitchNext
        }
        if (!isSingleKeyMode(context) &&
            excludeTarget != KeyBindingTarget.SwitchPrev &&
            getPrevKey(context) == keyCode
        ) {
            return KeyBindingConflict.SwitchPrev
        }
        val existingShortcut = getCustomMappings(context)[keyCode]
        if (existingShortcut != null && excludeTarget != KeyBindingTarget.CustomShortcut(keyCode)) {
            return KeyBindingConflict.CustomShortcut(keyCode, existingShortcut)
        }
        return null
    }

    fun resolveShortcutTargetLabel(
        context: Context,
        target: String,
    ): String {
        if (SystemAction.isActionTarget(target)) {
            return SystemAction.fromId(target)?.let { context.getString(it.labelRes) } ?: target
        }
        AppRepository.getCachedApp(target)?.name?.let { return it }
        return try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(target, 0)
            pm.getApplicationLabel(appInfo).toString().ifBlank { target }
        } catch (_: Exception) {
            target
        }
    }

    fun getSwitchDelaySeconds(context: Context): Int = getPrefs(context).getInt(KEY_SWITCH_DELAY, 2)

    fun setSwitchDelaySeconds(
        context: Context,
        seconds: Int,
    ) {
        getPrefs(context).edit().putInt(KEY_SWITCH_DELAY, seconds).apply()
    }

    fun getSwitchDelayLabel(
        context: Context,
        seconds: Int,
    ): String = when (seconds) {
        0 -> context.getString(R.string.delay_label_manual)
        1 -> context.getString(R.string.delay_label_1s)
        else -> context.getString(R.string.delay_label_ns, seconds)
    }

    fun getSortMode(context: Context): SortMode {
        val key = getPrefs(context).getString(KEY_SORT_MODE, SortMode.NAME.key)
        return SortMode.fromKey(key)
    }

    fun setSortMode(
        context: Context,
        mode: SortMode,
    ) {
        getPrefs(context).edit().putString(KEY_SORT_MODE, mode.key).apply()
    }

    fun getCustomAppOrder(context: Context): List<String> {
        val prefs = getPrefs(context)
        return synchronized(cacheLock) {
            getCustomAppOrderLocked(prefs)
        }
    }

    private fun getCustomAppOrderLocked(prefs: SharedPreferences): List<String> {
        ensureCacheBoundLocked(prefs)
        val jsonString = prefs.getString(KEY_CUSTOM_APP_ORDER, null)
        val cached = cachedCustomAppOrder
        if (cached != null && jsonString == cachedCustomAppOrderRaw) {
            return cached
        }
        val decoded =
            if (jsonString == null) {
                emptyList()
            } else {
                customAppOrderDecodeCount++
                try {
                    Collections.unmodifiableList(json.decodeFromString<List<String>>(jsonString).toList())
                } catch (e: Exception) {
                    emptyList()
                }
            }
        cachedCustomAppOrder = decoded
        cachedCustomAppOrderRaw = jsonString
        return decoded
    }

    fun setCustomAppOrder(
        context: Context,
        order: List<String>,
    ) {
        val prefs = getPrefs(context)
        val snapshot = Collections.unmodifiableList(order.toList())
        val encoded = json.encodeToString(snapshot)
        synchronized(cacheLock) {
            ensureCacheBoundLocked(prefs)
            cachedCustomAppOrder = snapshot
            cachedCustomAppOrderRaw = encoded
            prefs.edit().putString(KEY_CUSTOM_APP_ORDER, encoded).apply()
        }
    }

    fun getAppRecency(context: Context): Map<String, Long> {
        val prefs = getPrefs(context)
        return synchronized(cacheLock) {
            getAppRecencyLocked(prefs)
        }
    }

    private fun getAppRecencyLocked(prefs: SharedPreferences): Map<String, Long> {
        ensureCacheBoundLocked(prefs)
        val cached = cachedAppRecency
        if (hasPendingRecencyWrite && cached != null) {
            return cached
        }
        val jsonString = prefs.getString(KEY_APP_RECENCY, null)
        if (cached != null && jsonString == cachedAppRecencyRaw) {
            return cached
        }
        val decoded =
            if (jsonString == null) {
                emptyMap()
            } else {
                appRecencyDecodeCount++
                try {
                    Collections.unmodifiableMap(HashMap(json.decodeFromString<Map<String, Long>>(jsonString)))
                } catch (e: Exception) {
                    emptyMap()
                }
            }
        cachedAppRecency = decoded
        cachedAppRecencyRaw = jsonString
        return decoded
    }

    fun recordAppUsed(
        context: Context,
        packageName: String,
    ) {
        val prefs = getPrefs(context)
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val current = getAppRecencyLocked(prefs)
            val updated = HashMap<String, Long>(current.size + 1)
            updated.putAll(current)
            updated[packageName] = now
            cachedAppRecency = Collections.unmodifiableMap(updated)
            hasPendingRecencyWrite = true
            scheduleRecencyPersistLocked(prefs, cacheGeneration)
        }
    }

    private fun scheduleRecencyPersistLocked(
        prefs: SharedPreferences,
        expectedGeneration: Long,
    ) {
        pendingRecencyFuture?.cancel(false)
        pendingRecencyFuture =
            recencyWriteExecutor.schedule(
                { persistRecencySnapshot(prefs, expectedGeneration) },
                recencyFlushDelayMs,
                TimeUnit.MILLISECONDS,
            )
    }

    private fun persistRecencySnapshot(
        prefs: SharedPreferences,
        expectedGeneration: Long,
    ) {
        val snapshot =
            synchronized(cacheLock) {
                if (cacheGeneration != expectedGeneration || !hasPendingRecencyWrite) {
                    return
                }
                cachedAppRecency ?: return
            }
        val encoded = json.encodeToString(snapshot)
        synchronized(cacheLock) {
            if (cacheGeneration != expectedGeneration) {
                return
            }
            prefs.edit().putString(KEY_APP_RECENCY, encoded).apply()
            cachedAppRecencyRaw = encoded
            if (cachedAppRecency === snapshot) {
                hasPendingRecencyWrite = false
                pendingRecencyFuture = null
            }
        }
    }

    fun sortApps(
        context: Context,
        apps: List<AppInfo>,
    ): List<AppInfo> = when (getSortMode(context)) {
        SortMode.NAME -> {
            apps.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
        SortMode.RECENCY -> {
            val recencyMap = getAppRecency(context)
            apps.sortedWith(
                compareByDescending<AppInfo> { recencyMap[it.packageName] ?: 0L }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
        }
        SortMode.CUSTOM -> {
            val customOrder = getCustomAppOrder(context)
            val orderIndex = HashMap<String, Int>(customOrder.size)
            for (i in customOrder.indices) {
                orderIndex.putIfAbsent(customOrder[i], i)
            }
            apps.sortedWith(
                compareBy<AppInfo> {
                    orderIndex[it.packageName] ?: Int.MAX_VALUE
                }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
        }
    }

    fun getCustomMappings(context: Context): Map<Int, String> {
        val prefs = getPrefs(context)
        return synchronized(cacheLock) {
            getCustomMappingsLocked(prefs)
        }
    }

    private fun getCustomMappingsLocked(prefs: SharedPreferences): Map<Int, String> {
        ensureCacheBoundLocked(prefs)
        val jsonString = prefs.getString(KEY_CUSTOM_MAPPINGS, null)
        val cached = cachedCustomMappings
        if (cached != null && jsonString == cachedCustomMappingsRaw) {
            return cached
        }
        val decoded =
            if (jsonString == null) {
                emptyMap()
            } else {
                customMappingsDecodeCount++
                try {
                    Collections.unmodifiableMap(HashMap(json.decodeFromString<Map<Int, String>>(jsonString)))
                } catch (e: Exception) {
                    emptyMap()
                }
            }
        cachedCustomMappings = decoded
        cachedCustomMappingsRaw = jsonString
        return decoded
    }

    fun saveCustomMapping(
        context: Context,
        keyCode: Int,
        packageName: String,
    ) {
        val prefs = getPrefs(context)
        synchronized(cacheLock) {
            val current = getCustomMappingsLocked(prefs)
            val updated = HashMap<Int, String>(current.size + 1)
            updated.putAll(current)
            updated[keyCode] = packageName
            val snapshot = Collections.unmodifiableMap(updated)
            val encoded = json.encodeToString(updated)
            cachedCustomMappings = snapshot
            cachedCustomMappingsRaw = encoded
            prefs.edit().putString(KEY_CUSTOM_MAPPINGS, encoded).apply()
        }
    }

    fun reassignCustomMapping(
        context: Context,
        oldKeyCode: Int,
        newKeyCode: Int,
        packageName: String,
    ) {
        val prefs = getPrefs(context)
        synchronized(cacheLock) {
            val current = getCustomMappingsLocked(prefs)
            val updated = HashMap<Int, String>(current.size + 1)
            updated.putAll(current)
            if (oldKeyCode != newKeyCode) {
                updated.remove(oldKeyCode)
            }
            updated[newKeyCode] = packageName
            val snapshot = Collections.unmodifiableMap(updated)
            val encoded = json.encodeToString(updated)
            cachedCustomMappings = snapshot
            cachedCustomMappingsRaw = encoded
            prefs.edit().putString(KEY_CUSTOM_MAPPINGS, encoded).apply()
        }
    }

    fun removeCustomMapping(
        context: Context,
        keyCode: Int,
    ) {
        removeCustomMappings(context, listOf(keyCode))
    }

    fun removeCustomMappings(
        context: Context,
        keyCodes: Collection<Int>,
    ) {
        if (keyCodes.isEmpty()) return
        val prefs = getPrefs(context)
        synchronized(cacheLock) {
            val current = getCustomMappingsLocked(prefs)
            val updated = HashMap<Int, String>(current)
            var changed = false
            for (code in keyCodes) {
                if (updated.remove(code) != null) {
                    changed = true
                }
            }
            if (changed) {
                val snapshot = Collections.unmodifiableMap(updated)
                val encoded = json.encodeToString(updated)
                cachedCustomMappings = snapshot
                cachedCustomMappingsRaw = encoded
                prefs.edit().putString(KEY_CUSTOM_MAPPINGS, encoded).apply()
            }
        }
    }

    fun getEnabledPackages(context: Context): Set<String>? = getPrefs(context).getStringSet(KEY_ENABLED_PACKAGES, null)

    fun setEnabledPackages(
        context: Context,
        packages: Set<String>,
    ) {
        getPrefs(context).edit().putStringSet(KEY_ENABLED_PACKAGES, packages).apply()
    }

    fun getExcludedKeyPackages(context: Context): Set<String> {
        val prefs = getPrefs(context)
        return synchronized(cacheLock) {
            getExcludedKeyPackagesLocked(prefs)
        }
    }

    private fun getExcludedKeyPackagesLocked(prefs: SharedPreferences): Set<String> {
        ensureCacheBoundLocked(prefs)
        val jsonString = prefs.getString(KEY_EXCLUDED_KEY_PACKAGES, null)
        val cached = cachedExcludedKeyPackages
        if (cached != null && jsonString == cachedExcludedKeyPackagesRaw) {
            return cached
        }
        val decoded =
            if (jsonString == null) {
                emptySet()
            } else {
                excludedKeyPackagesDecodeCount++
                try {
                    Collections.unmodifiableSet(LinkedHashSet(json.decodeFromString<List<String>>(jsonString)))
                } catch (e: Exception) {
                    emptySet()
                }
            }
        cachedExcludedKeyPackages = decoded
        cachedExcludedKeyPackagesRaw = jsonString
        return decoded
    }

    fun setExcludedKeyPackages(
        context: Context,
        packages: Set<String>,
    ) {
        val prefs = getPrefs(context)
        val cleaned = LinkedHashSet<String>(packages.size)
        for (pkg in packages) {
            if (pkg.isNotBlank()) {
                cleaned.add(pkg)
            }
        }
        val snapshot = Collections.unmodifiableSet(cleaned)
        val encoded = json.encodeToString(cleaned.toList())
        synchronized(cacheLock) {
            ensureCacheBoundLocked(prefs)
            cachedExcludedKeyPackages = snapshot
            cachedExcludedKeyPackagesRaw = encoded
            prefs.edit().putString(KEY_EXCLUDED_KEY_PACKAGES, encoded).apply()
        }
    }

    fun isPackageKeyExcluded(
        context: Context,
        packageName: String?,
    ): Boolean {
        if (packageName.isNullOrBlank()) return false
        return getExcludedKeyPackages(context).contains(packageName)
    }

    fun setListening(
        context: Context,
        listening: Boolean,
        target: String = "",
    ) {
        getPrefs(context)
            .edit()
            .putBoolean(KEY_IS_LISTENING, listening)
            .putString(KEY_LISTENING_TARGET, target)
            .apply()
    }

    fun isListening(context: Context): Boolean = getPrefs(context).getBoolean(KEY_IS_LISTENING, false)

    fun getListeningTarget(context: Context): String = getPrefs(context).getString(KEY_LISTENING_TARGET, "") ?: ""

    fun getKeyLabel(keyCode: Int): String = when (keyCode) {
        KeyEvent.KEYCODE_CHANNEL_UP -> "Program Up (CH+)"
        KeyEvent.KEYCODE_CHANNEL_DOWN -> "Program Down (CH-)"
        KeyEvent.KEYCODE_PROG_RED -> "Red Button"
        KeyEvent.KEYCODE_PROG_GREEN -> "Green Button"
        KeyEvent.KEYCODE_PROG_YELLOW -> "Yellow Button"
        KeyEvent.KEYCODE_PROG_BLUE -> "Blue Button"
        KeyEvent.KEYCODE_0 -> "Number 0"
        KeyEvent.KEYCODE_1 -> "Number 1"
        KeyEvent.KEYCODE_2 -> "Number 2"
        KeyEvent.KEYCODE_3 -> "Number 3"
        KeyEvent.KEYCODE_4 -> "Number 4"
        KeyEvent.KEYCODE_5 -> "Number 5"
        KeyEvent.KEYCODE_6 -> "Number 6"
        KeyEvent.KEYCODE_7 -> "Number 7"
        KeyEvent.KEYCODE_8 -> "Number 8"
        KeyEvent.KEYCODE_9 -> "Number 9"
        KeyEvent.KEYCODE_GUIDE -> "TV Guide / EPG"
        KeyEvent.KEYCODE_INFO -> "Info"
        KeyEvent.KEYCODE_CAPTIONS -> "Subtitles / CC"
        KeyEvent.KEYCODE_BOOKMARK -> "Bookmark / Fav"
        KeyEvent.KEYCODE_TV_INPUT -> "Source / Input"
        KeyEvent.KEYCODE_DVR -> "DVR / Recordings"
        KeyEvent.KEYCODE_SETTINGS -> "Settings"
        KeyEvent.KEYCODE_HELP -> "Help"
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "Play / Pause"
        KeyEvent.KEYCODE_MEDIA_PLAY -> "Play"
        KeyEvent.KEYCODE_MEDIA_PAUSE -> "Pause"
        KeyEvent.KEYCODE_MEDIA_STOP -> "Stop"
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "Fast Forward"
        KeyEvent.KEYCODE_MEDIA_REWIND -> "Rewind"
        KeyEvent.KEYCODE_MEDIA_NEXT -> "Media Next"
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Media Prev"
        KeyEvent.KEYCODE_LAST_CHANNEL -> "Last Channel / Recall"
        KeyEvent.KEYCODE_TV -> "Live TV"
        KeyEvent.KEYCODE_MENU -> "Menu"
        KeyEvent.KEYCODE_MUTE -> "Mute"
        KeyEvent.KEYCODE_VOLUME_UP -> "Volume Up"
        KeyEvent.KEYCODE_VOLUME_DOWN -> "Volume Down"
        KeyEvent.KEYCODE_PAGE_UP -> "Page Up"
        KeyEvent.KEYCODE_PAGE_DOWN -> "Page Down"
        KeyEvent.KEYCODE_WINDOW -> "Multi-Window / Overview"
        else -> {
            val name = KeyEvent.keyCodeToString(keyCode).replace("KEYCODE_", "")
            "$name ($keyCode)"
        }
    }

    data class DockPreviewStyle(
        val scalePercent: Int,
        val transparencyPercent: Int,
        val bottomMarginDp: Int,
        val dimPercent: Int,
        val showAppName: Boolean,
        val countdownEnabled: Boolean,
        val switchDelaySeconds: Int,
    )

    fun getDockPreviewStyle(context: Context): DockPreviewStyle = DockPreviewStyle(
        scalePercent = getDockScalePercent(context),
        transparencyPercent = getDockTransparencyPercent(context),
        bottomMarginDp = getDockBottomMarginDp(context),
        dimPercent = getDockBackgroundDimPercent(context),
        showAppName = isShowAppNameEnabled(context),
        countdownEnabled = isCountdownBarEnabled(context),
        switchDelaySeconds = getSwitchDelaySeconds(context),
    )

    fun setDockStyle(
        context: Context,
        scalePercent: Int? = null,
        transparencyPercent: Int? = null,
        bottomMarginDp: Int? = null,
        dimPercent: Int? = null,
    ) {
        if (scalePercent == null && transparencyPercent == null && bottomMarginDp == null && dimPercent == null) {
            return
        }
        val editor = getPrefs(context).edit()
        scalePercent?.let { editor.putInt(KEY_DOCK_SCALE, it.coerceIn(60, 140)) }
        transparencyPercent?.let { editor.putInt(KEY_DOCK_TRANSPARENCY, it.coerceIn(0, 90)) }
        bottomMarginDp?.let { editor.putInt(KEY_DOCK_BOTTOM_MARGIN, it.coerceIn(0, 72)) }
        dimPercent?.let { editor.putInt(KEY_DOCK_BACKGROUND_DIM, it.coerceIn(0, 80)) }
        editor.apply()
        dockStyleWriteCount++
    }

    fun getDockScalePercent(context: Context): Int = getPrefs(context).getInt(KEY_DOCK_SCALE, 100).coerceIn(60, 140)

    fun setDockScalePercent(
        context: Context,
        percent: Int,
    ) {
        getPrefs(context).edit().putInt(KEY_DOCK_SCALE, percent.coerceIn(60, 140)).apply()
        dockStyleWriteCount++
    }

    fun getDockTransparencyPercent(context: Context): Int = getPrefs(context).getInt(KEY_DOCK_TRANSPARENCY, 35).coerceIn(0, 90)

    fun setDockTransparencyPercent(
        context: Context,
        percent: Int,
    ) {
        getPrefs(context).edit().putInt(KEY_DOCK_TRANSPARENCY, percent.coerceIn(0, 90)).apply()
        dockStyleWriteCount++
    }

    fun isSoundEffectsEnabled(context: Context): Boolean = getPrefs(context).getBoolean(KEY_SOUND_EFFECTS_ENABLED, true)

    fun setSoundEffectsEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        getPrefs(context).edit().putBoolean(KEY_SOUND_EFFECTS_ENABLED, enabled).apply()
    }

    fun getDockBottomMarginDp(context: Context): Int = getPrefs(context).getInt(KEY_DOCK_BOTTOM_MARGIN, 24).coerceIn(0, 72)

    fun setDockBottomMarginDp(
        context: Context,
        marginDp: Int,
    ) {
        getPrefs(context).edit().putInt(KEY_DOCK_BOTTOM_MARGIN, marginDp.coerceIn(0, 72)).apply()
        dockStyleWriteCount++
    }

    fun getDockBackgroundDimPercent(context: Context): Int = getPrefs(context).getInt(KEY_DOCK_BACKGROUND_DIM, 0).coerceIn(0, 80)

    fun setDockBackgroundDimPercent(
        context: Context,
        percent: Int,
    ) {
        getPrefs(context).edit().putInt(KEY_DOCK_BACKGROUND_DIM, percent.coerceIn(0, 80)).apply()
        dockStyleWriteCount++
    }

    fun isSingleKeyMode(context: Context): Boolean = getPrefs(context).getBoolean(KEY_SINGLE_KEY_MODE, false)

    fun setSingleKeyMode(
        context: Context,
        enabled: Boolean,
    ) {
        getPrefs(context).edit().putBoolean(KEY_SINGLE_KEY_MODE, enabled).apply()
    }

    fun isCountdownBarEnabled(context: Context): Boolean = getPrefs(context).getBoolean(KEY_SHOW_COUNTDOWN_BAR, true)

    fun setCountdownBarEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        getPrefs(context).edit().putBoolean(KEY_SHOW_COUNTDOWN_BAR, enabled).apply()
    }

    fun isShowAppNameEnabled(context: Context): Boolean = getPrefs(context).getBoolean(KEY_SHOW_APP_NAME, true)

    fun setShowAppNameEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        getPrefs(context).edit().putBoolean(KEY_SHOW_APP_NAME, enabled).apply()
    }

    private fun getOemExclusions(context: Context): OemExclusions {
        cachedOemExclusions?.let { return it }
        synchronized(oemExclusionsLock) {
            cachedOemExclusions?.let { return it }
            oemExclusionsParseCount++
            val jsonString = try {
                context.resources.openRawResource(R.raw.oem_exclusions).bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                "{\"excludedPackages\":[],\"excludedKeywords\":[],\"excludedLabels\":[]}"
            }
            val parsed = try {
                json.decodeFromString<OemExclusions>(jsonString)
            } catch (e: Exception) {
                OemExclusions()
            }
            cachedOemExclusions = parsed
            return parsed
        }
    }

    /**
     * Checks package-name and activity-name OEM exclusions without requiring any label lookup IPC.
     */
    fun isSystemExcludedPackageOrActivity(
        context: Context,
        pkg: String,
        activityName: String = "",
    ): Boolean {
        val exclusions = getOemExclusions(context)
        val lowerPkg = pkg.lowercase()
        val lowerAct = activityName.lowercase()

        // 1. Explicit packages to exclude
        if (exclusions.excludedPackages.contains(lowerPkg)) return true

        // 2. Keywords in package name or activity name
        for (kw in exclusions.excludedKeywords) {
            if (lowerPkg.contains(kw) || lowerAct.contains(kw)) {
                return true
            }
        }

        return false
    }

    /**
     * Checks label-based OEM exclusions after label resolution.
     */
    fun isSystemExcludedLabel(
        context: Context,
        label: String,
    ): Boolean {
        if (label.isEmpty()) return false
        val exclusions = getOemExclusions(context)
        val lowerLabel = label.lowercase()

        for (kw in exclusions.excludedKeywords) {
            if (lowerLabel.contains(kw)) {
                return true
            }
        }

        if (exclusions.excludedLabels.contains(lowerLabel)) {
            return true
        }

        return false
    }

    /**
     * Determines whether an application or component is an internal OEM service/stub
     * (e.g. NetflixLauncher, WebView, DisclaimerCustomization, factorymenu) that should be
     * excluded from the dock switcher.
     */
    fun isSystemExcludedApp(
        context: Context,
        pkg: String,
        activityName: String = "",
        label: String = "",
    ): Boolean = isSystemExcludedPackageOrActivity(context, pkg, activityName) || isSystemExcludedLabel(context, label)
}
