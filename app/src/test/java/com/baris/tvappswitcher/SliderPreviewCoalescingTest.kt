package com.baris.tvappswitcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SliderPreviewCoalescingTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(R.style.Theme_TVAppSwitcher)
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .putInt("switch_delay_seconds", 2)
            .putInt("dock_scale_percent", 100)
            .putInt("dock_transparency_percent", 35)
            .putInt("dock_bottom_margin_dp", 24)
            .putInt("dock_background_dim_percent", 0)
            .commit()
        setServiceEnabled(false)
    }

    @After
    fun tearDown() {
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun setServiceEnabled(enabled: Boolean) {
        val resolver = context.contentResolver
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, if (enabled) 1 else 0)
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
    }

    private fun makeApps(count: Int): List<AppInfo> = (0 until count).map { i ->
        AppInfo(
            name = "App $i",
            packageName = "com.example.slider.app$i",
            icon = ColorDrawable(Color.rgb((i * 41) % 255, (i * 83) % 255, (i * 127) % 255)),
        )
    }

    private fun seedCachedApps(apps: List<AppInfo>) {
        val appsField = AppRepository::class.java.getDeclaredField("cachedAllApps")
        appsField.isAccessible = true
        appsField.set(AppRepository, apps)

        val mapField = AppRepository::class.java.getDeclaredField("cachedAppsByPackage")
        mapField.isAccessible = true
        mapField.set(AppRepository, apps.associateBy { it.packageName })

        val loadedField = AppRepository::class.java.getDeclaredField("hasLoadedOnce")
        loadedField.isAccessible = true
        loadedField.setBoolean(AppRepository, true)
    }

    private fun collectSeekBars(root: ViewGroup): List<SeekBar> {
        val result = mutableListOf<SeekBar>()
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child is SeekBar) {
                result.add(child)
            } else if (child is ViewGroup) {
                result.addAll(collectSeekBars(child))
            }
        }
        return result
    }

    private fun getSeekBarListener(seekBar: SeekBar): SeekBar.OnSeekBarChangeListener {
        val field = SeekBar::class.java.getDeclaredField("mOnSeekBarChangeListener")
        field.isAccessible = true
        return checkNotNull(field.get(seekBar) as? SeekBar.OnSeekBarChangeListener)
    }

    private fun getOverlayView(overlay: AppSwitcherOverlay): View {
        val field = AppSwitcherOverlay::class.java.getDeclaredField("overlayView")
        field.isAccessible = true
        return checkNotNull(field.get(overlay) as? View)
    }

    @Test
    fun rapidTwentyTickBurstCoalescesToOnePreviewPerFrameAndUpdatesLabelImmediately() {
        seedCachedApps(makeApps(10))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        activity.findViewById<View>(R.id.tabSwitcherLook).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val paneDockSizing = activity.findViewById<ViewGroup>(R.id.paneDockSizing)
        val seekBars = collectSeekBars(paneDockSizing)
        assertEquals(4, seekBars.size)
        val transparencyBar = seekBars[1]
        val transparencyLabel = activity.findViewById<View>(R.id.rowDockTransparency).findViewById<TextView>(R.id.rowValue)
        val listener = getSeekBarListener(transparencyBar)

        val initialDispatches = activity.dockPreviewDispatchCount
        val initialWrites = ConfigManager.dockStyleWriteCount

        // Simulate 20 rapid slider ticks within a single display frame
        for (tick in 1..20) {
            val progress = (35 + tick * 2).coerceAtMost(90)
            listener.onProgressChanged(transparencyBar, progress, true)
            assertTrue(
                "Expected slider label to update immediately on tick $tick",
                transparencyLabel.text.toString().contains("$progress%"),
            )
        }

        // Before next frame: zero preview dispatches and zero SharedPreferences writes
        assertEquals(initialDispatches, activity.dockPreviewDispatchCount)
        assertEquals(initialWrites, ConfigManager.dockStyleWriteCount)

        // Advance one frame (< 150 ms idle timeout): exactly 1 coalesced preview pass, still 0 writes
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        assertEquals(initialDispatches + 1, activity.dockPreviewDispatchCount)
        assertEquals(initialWrites, ConfigManager.dockStyleWriteCount)

        // Stop tracking flushes once
        listener.onStopTrackingTouch(transparencyBar)
        assertEquals(initialWrites + 1, ConfigManager.dockStyleWriteCount)
        assertEquals(75, ConfigManager.getDockTransparencyPercent(activity))

        controller.pause().stop().destroy()
    }

    @Test
    fun deferredSliderWritesFlushOnceOnIdleTimeoutAndOnPause() {
        seedCachedApps(makeApps(8))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        activity.findViewById<View>(R.id.tabSwitcherLook).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val seekBars = collectSeekBars(activity.findViewById(R.id.paneDockSizing))
        val marginBar = seekBars[2]
        val dimBar = seekBars[3]

        val writesBeforeMargin = ConfigManager.dockStyleWriteCount
        repeat(5) {
            marginBar.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        }
        // Not flushed before 150 ms idle timeout
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertEquals(writesBeforeMargin, ConfigManager.dockStyleWriteCount)

        // Flushes once after 150 ms idle timeout
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        assertEquals(writesBeforeMargin + 1, ConfigManager.dockStyleWriteCount)
        assertEquals(24 + 5 * 4, ConfigManager.getDockBottomMarginDp(activity))

        // Adjust dim and immediately pause activity -> flushes once in onPause
        val writesBeforeDim = ConfigManager.dockStyleWriteCount
        repeat(3) {
            dimBar.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        }
        assertEquals(writesBeforeDim, ConfigManager.dockStyleWriteCount)

        controller.pause()
        assertEquals(writesBeforeDim + 1, ConfigManager.dockStyleWriteCount)
        assertEquals(15, ConfigManager.getDockBackgroundDimPercent(activity))

        controller.stop().destroy()
    }

    @Test
    fun overlayApplyLiveStyleUpdatesScopesWorkToChangedPropertiesAndClearsSnapshotOnDismiss() {
        val apps = makeApps(12)
        val overlay = AppSwitcherOverlay(context)
        try {
            val baseStyle =
                ConfigManager.DockPreviewStyle(
                    scalePercent = 100,
                    transparencyPercent = 35,
                    bottomMarginDp = 24,
                    dimPercent = 0,
                    showAppName = true,
                    countdownEnabled = true,
                    switchDelaySeconds = 2,
                )
            overlay.showOrUpdatePreview(apps, baseStyle)
            shadowOf(Looper.getMainLooper()).idle()

            val overlayView = getOverlayView(overlay)
            val dockPill = overlayView.findViewById<LiquidDockView>(R.id.flDockPill)
            assertNotNull(dockPill)

            val bindAfterOpen = AppRepository.bindAppIconCallCount.get()
            val wmUpdatesAfterOpen = overlay.windowManagerUpdateLayoutCountForTesting
            val populateAfterOpen = overlay.populateAppsCallCountForTesting
            val refreshAfterOpen = dockPill.refreshCustomizationCountForTesting
            val countdownStartsAfterOpen = overlay.countdownAnimationStartCountForTesting

            assertEquals(12, bindAfterOpen)
            assertEquals(1, countdownStartsAfterOpen)

            // 1. Transparency change -> only LiquidDockView.refreshCustomization
            val transStyle = baseStyle.copy(transparencyPercent = 60)
            overlay.updateLivePreviewStyle(transStyle)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(wmUpdatesAfterOpen, overlay.windowManagerUpdateLayoutCountForTesting)
            assertEquals(bindAfterOpen, AppRepository.bindAppIconCallCount.get())
            assertEquals(populateAfterOpen, overlay.populateAppsCallCountForTesting)
            assertEquals(refreshAfterOpen + 1, dockPill.refreshCustomizationCountForTesting)
            assertEquals(countdownStartsAfterOpen, overlay.countdownAnimationStartCountForTesting)

            // 2. Margin change -> only overlay bottom padding
            val marginStyle = transStyle.copy(bottomMarginDp = 48)
            overlay.updateLivePreviewStyle(marginStyle)
            shadowOf(Looper.getMainLooper()).idle()

            val expectedBottomPad = (48 * context.resources.displayMetrics.density).toInt()
            assertEquals(expectedBottomPad, overlayView.paddingBottom)
            assertEquals(wmUpdatesAfterOpen, overlay.windowManagerUpdateLayoutCountForTesting)
            assertEquals(bindAfterOpen, AppRepository.bindAppIconCallCount.get())
            assertEquals(populateAfterOpen, overlay.populateAppsCallCountForTesting)
            assertEquals(refreshAfterOpen + 1, dockPill.refreshCustomizationCountForTesting)
            assertEquals(countdownStartsAfterOpen, overlay.countdownAnimationStartCountForTesting)

            // 3. Dim change -> only WindowManager.updateViewLayout
            val dimStyle = marginStyle.copy(dimPercent = 30)
            overlay.updateLivePreviewStyle(dimStyle)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(wmUpdatesAfterOpen + 1, overlay.windowManagerUpdateLayoutCountForTesting)
            assertEquals(bindAfterOpen, AppRepository.bindAppIconCallCount.get())
            assertEquals(populateAfterOpen, overlay.populateAppsCallCountForTesting)
            assertEquals(refreshAfterOpen + 1, dockPill.refreshCustomizationCountForTesting)
            assertEquals(countdownStartsAfterOpen, overlay.countdownAnimationStartCountForTesting)

            // 4. Scale change -> refreshCustomization + populateApps (with 0 bindAppIcon rebinds) + 0 updateViewLayout
            val scaleStyle = dimStyle.copy(scalePercent = 120)
            overlay.updateLivePreviewStyle(scaleStyle)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(wmUpdatesAfterOpen + 1, overlay.windowManagerUpdateLayoutCountForTesting)
            assertEquals(bindAfterOpen, AppRepository.bindAppIconCallCount.get())
            assertEquals(populateAfterOpen + 1, overlay.populateAppsCallCountForTesting)
            assertEquals(refreshAfterOpen + 2, dockPill.refreshCustomizationCountForTesting)
            assertEquals(countdownStartsAfterOpen, overlay.countdownAnimationStartCountForTesting)

            // 5. Dismiss clears cached snapshot so next open applies full metrics cleanly
            overlay.dismiss()
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

            val reopenStyle = baseStyle.copy(bottomMarginDp = 12)
            overlay.showOrUpdatePreview(apps, reopenStyle)
            shadowOf(Looper.getMainLooper()).idle()

            val expectedReopenPad = (12 * context.resources.displayMetrics.density).toInt()
            assertEquals(expectedReopenPad, overlayView.paddingBottom)
            assertEquals(countdownStartsAfterOpen + 1, overlay.countdownAnimationStartCountForTesting)
        } finally {
            overlay.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun keyInterceptorServiceReusesActiveOverlayAppsWithoutResortingDuringLivePreview() {
        val apps = makeApps(10)
        seedCachedApps(apps)

        val serviceController = Robolectric.buildService(KeyInterceptorService::class.java).create()
        val service = serviceController.get()
        try {
            val baseStyle = ConfigManager.getDockPreviewStyle(context)
            service.showLivePreview(baseStyle)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, AppRepository.filteredAndSortedCallCount.get())

            // 20 subsequent live preview updates reuse active overlay apps with zero filter/sort calls
            for (i in 1..20) {
                service.showLivePreview(baseStyle.copy(transparencyPercent = (35 + i * 2).coerceAtMost(90)))
            }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, AppRepository.filteredAndSortedCallCount.get())
        } finally {
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun inlineDockPreviewReusesIconViewsWithZeroRebuildsWhenAppsUnchanged() {
        seedCachedApps(makeApps(8))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        activity.findViewById<View>(R.id.tabSwitcherLook).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val iconsContainer = activity.findViewById<LinearLayout>(R.id.llInlinePreviewIcons)
        assertEquals(5, iconsContainer.childCount)
        val initialChildren = (0 until iconsContainer.childCount).map { iconsContainer.getChildAt(it) }
        val rebuildsAfterOpen = activity.inlineDockPreviewIconsRebuildCount
        val bindCallsAfterOpen = AppRepository.bindAppIconCallCount.get()

        val seekBars = collectSeekBars(activity.findViewById(R.id.paneDockSizing))
        repeat(5) {
            seekBars[0].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            seekBars[1].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            seekBars[2].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            seekBars[3].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(rebuildsAfterOpen, activity.inlineDockPreviewIconsRebuildCount)
        assertEquals(bindCallsAfterOpen, AppRepository.bindAppIconCallCount.get())
        assertEquals(5, iconsContainer.childCount)
        for (i in initialChildren.indices) {
            assertSame("Expected inline preview icon view $i to be reused", initialChildren[i], iconsContainer.getChildAt(i))
        }

        controller.pause().stop().destroy()
    }

    @Test
    fun benchmarkTwentySliderTicksBeforeVsAfter() {
        val apps = makeApps(20)
        seedCachedApps(apps)
        val sortedApps = AppRepository.getCachedFilteredAndSortedApps(context)

        // --- BEFORE (simulated legacy uncoalesced per-tick pipeline) ---
        val legacyOverlay = AppSwitcherOverlay(context)
        legacyOverlay.showOrUpdatePreview(sortedApps)
        shadowOf(Looper.getMainLooper()).idle()
        val legacyView = getOverlayView(legacyOverlay)
        val legacyDockPill = legacyView.findViewById<LiquidDockView>(R.id.flDockPill)

        val beforeStartWrites = ConfigManager.dockStyleWriteCount
        val beforeStartSorts = AppRepository.filteredAndSortedCallCount.get()
        val beforeStartBinds = AppRepository.bindAppIconCallCount.get()

        val beforeNs =
            measureNanoTime {
                for (tick in 1..20) {
                    val margin = (24 + tick * 2).coerceAtMost(72)
                    ConfigManager.setDockBottomMarginDp(context, margin)
                    val sorted = AppRepository.getCachedFilteredAndSortedApps(context)
                    legacyDockPill.refreshCustomization()
                    legacyView.setPadding(0, 56, 0, margin)
                    legacyOverlay.populateAppsForTesting(sorted)
                    // Legacy populateApps unconditionally called bindAppIcon for every app
                    for (i in sorted.indices) {
                        AppRepository.bindAppIcon(legacyOverlay.activeHolders[i].ivOverlayAppIcon, sorted[i])
                    }
                    legacyOverlay.updateSelectionForTesting(sorted.size / 2)
                }
            }
        val beforeWrites = ConfigManager.dockStyleWriteCount - beforeStartWrites
        val beforeSorts = AppRepository.filteredAndSortedCallCount.get() - beforeStartSorts
        val beforeBinds = AppRepository.bindAppIconCallCount.get() - beforeStartBinds
        legacyOverlay.destroy()
        shadowOf(Looper.getMainLooper()).idle()

        // --- AFTER (coalesced frame + property-scoped live preview + deferred flush) ---
        val serviceController = Robolectric.buildService(KeyInterceptorService::class.java).create()
        val activityController = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            val activity = activityController.get()
            activity.findViewById<View>(R.id.tabSwitcherLook).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            // Open live preview once
            KeyInterceptorService.triggerLivePreview(activity, ConfigManager.getDockPreviewStyle(activity))
            shadowOf(Looper.getMainLooper()).idle()

            val seekBars = collectSeekBars(activity.findViewById(R.id.paneDockSizing))
            val marginBar = seekBars[2]
            val listener = getSeekBarListener(marginBar)

            val afterStartWrites = ConfigManager.dockStyleWriteCount
            val afterStartSorts = AppRepository.filteredAndSortedCallCount.get()
            val afterStartBinds = AppRepository.bindAppIconCallCount.get()
            val afterStartDispatches = activity.dockPreviewDispatchCount

            val afterNs =
                measureNanoTime {
                    for (tick in 1..20) {
                        val margin = (24 + tick * 2).coerceAtMost(72)
                        listener.onProgressChanged(marginBar, margin, true)
                    }
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                    listener.onStopTrackingTouch(marginBar)
                    shadowOf(Looper.getMainLooper()).idle()
                }

            val afterWrites = ConfigManager.dockStyleWriteCount - afterStartWrites
            val afterSorts = AppRepository.filteredAndSortedCallCount.get() - afterStartSorts
            val afterBinds = AppRepository.bindAppIconCallCount.get() - afterStartBinds
            val afterDispatches = activity.dockPreviewDispatchCount - afterStartDispatches

            println(
                "SLIDER_BENCHMARK (20 ticks): " +
                    "BEFORE=${beforeNs / 1_000_000.0}ms (writes=$beforeWrites, sorts=$beforeSorts, binds=$beforeBinds) | " +
                    "AFTER=${afterNs / 1_000_000.0}ms (dispatches=$afterDispatches, writes=$afterWrites, sorts=$afterSorts, binds=$afterBinds)",
            )

            assertEquals(20, beforeWrites)
            assertEquals(20, beforeSorts)
            assertEquals(400, beforeBinds)

            assertEquals(1, afterDispatches)
            assertEquals(1, afterWrites)
            assertEquals(0, afterSorts)
            assertEquals(0, afterBinds)
        } finally {
            activityController.pause().stop().destroy()
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
