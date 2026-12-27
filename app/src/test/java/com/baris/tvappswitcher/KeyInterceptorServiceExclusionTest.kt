package com.baris.tvappswitcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyInterceptorServiceExclusionTest {
    private lateinit var context: Context
    private lateinit var service: KeyInterceptorService
    private val sampleApps =
        listOf(
            AppInfo("Live TV", "com.livetv.iptv", ColorDrawable(Color.BLUE)),
            AppInfo("Netflix", "com.netflix.ninja", ColorDrawable(Color.RED)),
            AppInfo("YouTube", "com.google.android.youtube.tv", ColorDrawable(Color.GREEN)),
        )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(R.style.Theme_TVAppSwitcher)
        ConfigManager.clearCacheForTesting()
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .putInt("switch_delay_seconds", 0)
            .commit()

        AppRepository.resetForTesting()
        seedAppRepositoryCache(sampleApps)

        val controller = Robolectric.buildService(KeyInterceptorService::class.java)
        service = controller.get()
        service.setTheme(R.style.Theme_TVAppSwitcher)
        controller.create()
        // Advance past KeyInterceptorService.keyRepeatThrottleMs (140ms) from initial uptimeMillis
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
    }

    @After
    fun tearDown() {
        service.onDestroy()
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun seedAppRepositoryCache(apps: List<AppInfo>) {
        val field = AppRepository::class.java.getDeclaredField("cachedAllApps")
        field.isAccessible = true
        field.set(AppRepository, apps)
        val loadedField = AppRepository::class.java.getDeclaredField("hasLoadedOnce")
        loadedField.isAccessible = true
        loadedField.setBoolean(AppRepository, true)
    }

    private fun sendWindowStateChanged(packageName: String) {
        @Suppress("DEPRECATION")
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        event.packageName = packageName
        service.onAccessibilityEvent(event)
        @Suppress("DEPRECATION")
        event.recycle()
    }

    private fun getCurrentForegroundPackage(): String? {
        val field = KeyInterceptorService::class.java.getDeclaredField("currentForegroundPackage")
        field.isAccessible = true
        return field.get(service) as? String
    }

    private fun getOverlay(): AppSwitcherOverlay {
        val field = KeyInterceptorService::class.java.getDeclaredField("overlay")
        field.isAccessible = true
        return field.get(service) as AppSwitcherOverlay
    }

    private fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val method = KeyInterceptorService::class.java.getDeclaredMethod("onKeyEvent", KeyEvent::class.java)
        method.isAccessible = true
        return method.invoke(service, event) as Boolean
    }

    @Test
    fun excludedForegroundAppBypassesSwitcherKeysAndCustomShortcuts() {
        ConfigManager.setExcludedKeyPackages(context, setOf("com.livetv.iptv"))
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.google.android.youtube.tv")

        sendWindowStateChanged("com.livetv.iptv")

        // Switcher next/prev keys pass through for both ACTION_DOWN and ACTION_UP
        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP)))
        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP)))
        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN)))
        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_DOWN)))

        // Custom shortcut keys also pass through for both ACTION_DOWN and ACTION_UP
        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_RED)))
        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PROG_RED)))

        assertFalse(getOverlay().isVisible())
    }

    @Test
    fun returningToLauncherOrNonExcludedAppRestoresInterceptionWithoutDisruptingForegroundTracking() {
        ConfigManager.setExcludedKeyPackages(context, setOf("com.livetv.iptv"))
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.google.android.youtube.tv")

        sendWindowStateChanged("com.livetv.iptv")
        assertEquals("com.livetv.iptv", getCurrentForegroundPackage())
        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP)))

        // Returning to TV launcher clears excluded active window but preserves currentForegroundPackage
        sendWindowStateChanged("com.google.android.tvlauncher")
        assertEquals("com.livetv.iptv", getCurrentForegroundPackage())
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_RED)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PROG_RED)))

        // Switching to a non-excluded app restores interception and updates currentForegroundPackage
        sendWindowStateChanged("com.netflix.ninja")
        assertEquals("com.netflix.ninja", getCurrentForegroundPackage())
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP)))
    }

    @Test
    fun transientSystemWindowsDoNotClearExcludedForegroundApp() {
        ConfigManager.setExcludedKeyPackages(context, setOf("com.livetv.iptv"))

        sendWindowStateChanged("com.livetv.iptv")

        val transientPackages =
            listOf(
                "com.android.systemui",
                "com.google.android.inputmethod.latin",
                "com.google.android.katniss",
                "com.google.android.googlequicksearchbox",
                "android",
            )

        for (transientPkg in transientPackages) {
            sendWindowStateChanged(transientPkg)
            assertFalse(
                "Keys should remain excluded after transient window $transientPkg",
                dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP)),
            )
            assertFalse(
                "ACTION_UP should remain excluded after transient window $transientPkg",
                dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP)),
            )
        }
    }

    @Test
    fun keyListeningModeRemainsUnaffectedByExclusionList() {
        ConfigManager.setExcludedKeyPackages(context, setOf("com.livetv.iptv"))
        sendWindowStateChanged("com.livetv.iptv")

        ConfigManager.setListening(context, true, "NEXT")
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP)))
    }

    @Test
    fun activeOverlayDismissalRemainsUnaffectedByExclusionList() {
        ConfigManager.setExcludedKeyPackages(context, setOf("com.livetv.iptv"))
        sendWindowStateChanged("com.livetv.iptv")

        val overlay = getOverlay()
        overlay.show(sampleApps, 0) {}
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(overlay.isVisible())

        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)
        assertFalse(overlay.isVisible())
    }

    @Test
    fun pruneUninstalledPackagesRemovesStaleExcludedPackages() {
        ConfigManager.setExcludedKeyPackages(
            context,
            setOf("com.livetv.iptv", "com.uninstalled.game", "com.netflix.ninja"),
        )

        AppRepository.pruneUninstalledPackages(
            context,
            setOf("com.livetv.iptv", "com.netflix.ninja"),
        )

        assertEquals(
            setOf("com.livetv.iptv", "com.netflix.ninja"),
            ConfigManager.getExcludedKeyPackages(context),
        )
        assertFalse(ConfigManager.isPackageKeyExcluded(context, "com.uninstalled.game"))
    }
}
