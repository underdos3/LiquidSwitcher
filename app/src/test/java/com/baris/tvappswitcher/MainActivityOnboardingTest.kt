package com.baris.tvappswitcher

import android.content.Context
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.baris.tvappswitcher.dialogs.AdbSetupDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class MainActivityOnboardingTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .commit()
        setServiceEnabled(false)
    }

    private fun setServiceEnabled(enabled: Boolean) {
        val resolver = context.contentResolver
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, if (enabled) 1 else 0)
        Settings.Secure.putString(
            resolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            if (enabled) AdbSetupDialog.SERVICE_COMPONENT else "",
        )
    }

    @Test
    fun inactiveServiceShowsBannerAndFocusesEnableButton() {
        setServiceEnabled(false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        val banner = activity.findViewById<View>(R.id.setupBanner)
        val btnEnable = activity.findViewById<View>(R.id.btnEnableService)

        assertEquals(View.VISIBLE, banner.visibility)
        assertTrue("Expected Enable button to receive initial focus", btnEnable.hasFocus())
    }

    @Test
    fun activeServiceHidesBannerAndFocusesActiveTab() {
        setServiceEnabled(true)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        val banner = activity.findViewById<View>(R.id.setupBanner)
        val tabSwitching = activity.findViewById<View>(R.id.tabSwitching)

        assertEquals(View.GONE, banner.visibility)
        assertTrue("Expected active tab to receive initial focus", tabSwitching.hasFocus())
    }

    @Test
    fun dpadNavigationConnectsBannerStatusPillAndTabs() {
        setServiceEnabled(false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        val btnEnable = activity.findViewById<View>(R.id.btnEnableService)
        val statusPill = activity.findViewById<View>(R.id.tvServiceStatus)
        val tabSwitching = activity.findViewById<View>(R.id.tabSwitching)

        assertTrue(btnEnable.hasFocus())

        // Down from banner -> active tab
        btnEnable.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(tabSwitching.hasFocus())

        // Up from tabSwitching -> back to banner
        tabSwitching.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(btnEnable.hasFocus())

        // Up from banner -> status pill
        btnEnable.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(statusPill.hasFocus())

        // Down from status pill -> back to banner
        statusPill.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(btnEnable.hasFocus())
    }

    @Test
    fun tvSettingsIntentsPrioritizeAccessibilitySettingsFirst() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val intents = controller.get().buildTvSettingsIntents()

        assertEquals(4, intents.size)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, intents[0].action)
        assertEquals("com.android.tv.settings.MainSettings", intents[1].component?.className)
        assertEquals(Settings.ACTION_SETTINGS, intents[2].action)
        assertEquals("com.android.tv.settings.device.apps.AppsActivity", intents[3].component?.className)
    }

    @Test
    fun enableDialogFocusesOpenSettingsAndLaunchesAccessibilityIntent() {
        setServiceEnabled(false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        val dialog = activity.showEnableServiceDialog()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        assertTrue("Expected Open Settings button to have D-pad focus", positiveBtn.hasFocus())

        val message = dialog.findViewById<TextView>(android.R.id.message)?.text?.toString().orEmpty()
        assertTrue(message.contains("System → Accessibility"))
        assertTrue(message.contains("Device Preferences → Accessibility"))

        positiveBtn.performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull("Expected settings activity to be launched", startedIntent)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, startedIntent.action)
    }

    @Test
    fun bannerClickProgrammaticallyEnablesServiceWhenPermittedAndHidesBanner() {
        setServiceEnabled(false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        val btnEnable = activity.findViewById<View>(R.id.btnEnableService)
        assertTrue("Expected banner button focused before click", btnEnable.hasFocus())
        btnEnable.performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(View.GONE, activity.findViewById<View>(R.id.setupBanner).visibility)
        val tabSwitching = activity.findViewById<View>(R.id.tabSwitching)
        assertTrue(
            "Expected tabSwitching to be focused, actual currentFocus=${activity.currentFocus}",
            tabSwitching.hasFocus(),
        )
    }

    @Test
    fun activeServiceDialogAndAdbDialogFocusDefaultButton() {
        setServiceEnabled(true)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        activity.findViewById<View>(R.id.tvServiceStatus).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activeDialog = ShadowAlertDialog.getLatestDialog() as? AlertDialog
        assertNotNull(activeDialog)
        assertTrue(
            "Expected active service dialog Open Settings button to be focused",
            activeDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).hasFocus(),
        )
        activeDialog.dismiss()

        val adbDialog = AdbSetupDialog(activity) {}.show()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(
            "Expected AdbSetupDialog Close button to be focused",
            adbDialog.getButton(AlertDialog.BUTTON_POSITIVE).hasFocus(),
        )
        val adbMsg = adbDialog.findViewById<TextView>(android.R.id.message)?.text?.toString().orEmpty()
        assertTrue(adbMsg.contains("settings get secure enabled_accessibility_services"))
        assertTrue(adbMsg.contains(AdbSetupDialog.SERVICE_COMPONENT))
    }

    @Test
    fun inlineDockPreviewUpdatesOnSwitcherLookControlsWhenServiceInactive() {
        setServiceEnabled(false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val activity = controller.get()

        // Switch to Switcher Look tab
        activity.findViewById<View>(R.id.tabSwitcherLook).performClick()

        val previewCard = activity.findViewById<View>(R.id.inlineDockPreviewCard)
        val previewHint = activity.findViewById<TextView>(R.id.tvInlinePreviewHint)
        val previewDim = activity.findViewById<View>(R.id.vInlinePreviewDim)
        val previewDockContainer = activity.findViewById<LinearLayout>(R.id.llInlinePreviewDockContainer)
        val previewPill = activity.findViewById<LiquidDockView>(R.id.flInlinePreviewDockPill)
        val previewAppName = activity.findViewById<TextView>(R.id.tvInlinePreviewAppName)
        val previewCountdown = activity.findViewById<View>(R.id.vInlinePreviewCountdown)
        val previewTooltip = activity.findViewById<View>(R.id.llInlinePreviewTooltip)

        assertEquals(View.VISIBLE, previewCard.visibility)
        assertFalse(previewCard.isFocusable)
        assertTrue(previewHint.text.isNotEmpty())

        // Adjust sliders and toggles
        val rowDockSize = activity.findViewById<View>(R.id.rowDockSize)
        val rowDockMargin = activity.findViewById<View>(R.id.rowDockMargin)
        val rowDockDim = activity.findViewById<View>(R.id.rowDockDim)
        val rowAppName = activity.findViewById<View>(R.id.rowAppName)
        val rowCountdown = activity.findViewById<View>(R.id.rowCountdown)

        val sbSize = rowDockSize.findViewById<SeekBar>(R.id.rowSeekBar)
        // Note: configureSliderFocus replaces SeekBar IDs, so find SeekBar by class
        val paneDockSizing = activity.findViewById<ViewGroup>(R.id.paneDockSizing)
        val seekBars = collectSeekBars(paneDockSizing)
        assertEquals(4, seekBars.size)
        assertEquals(null, sbSize) // replaced with generated view ID

        // Scale -> step up with DPAD_RIGHT (default 100% -> 105%)
        val initialScale = previewPill.scaleX
        seekBars[0].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue("Expected preview scale to increase on DPAD_RIGHT", previewPill.scaleX > initialScale)
        assertEquals(previewPill.scaleX, previewPill.scaleY, 0.001f)

        // Transparency -> step up with DPAD_RIGHT (updates ConfigManager after idle flush and refreshes LiquidDockView)
        val initialTransparency = ConfigManager.getDockTransparencyPercent(activity)
        seekBars[1].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(
            "Expected transparency preference to increase on DPAD_RIGHT",
            ConfigManager.getDockTransparencyPercent(activity) > initialTransparency,
        )

        // Margin -> step up with DPAD_RIGHT
        val initialMargin = (previewDockContainer.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        repeat(3) {
            seekBars[2].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val updatedMargin = (previewDockContainer.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        assertTrue("Expected preview bottom margin to increase", updatedMargin > initialMargin)

        // Dim -> step up with DPAD_RIGHT (default 0% -> 5%)
        val initialDimAlpha = previewDim.alpha
        seekBars[3].dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue("Expected preview dim alpha to increase", previewDim.alpha > initialDimAlpha)

        // Toggle App Name OFF
        rowAppName.performClick()
        assertEquals(View.GONE, previewAppName.visibility)
        assertEquals(View.VISIBLE, previewTooltip.visibility)

        // Toggle Countdown OFF -> tooltip container hides
        rowCountdown.performClick()
        assertEquals(View.GONE, previewCountdown.visibility)
        assertEquals(View.GONE, previewTooltip.visibility)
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
}
