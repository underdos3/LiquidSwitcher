package com.baris.tvappswitcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSwitcherOverlayDismissTest {
    private lateinit var context: Context
    private lateinit var overlay: AppSwitcherOverlay
    private val sampleApps =
        listOf(
            AppInfo("YouTube", "com.google.android.youtube.tv", ColorDrawable(Color.RED)),
            AppInfo("Netflix", "com.netflix.ninja", ColorDrawable(Color.BLACK)),
        )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(R.style.Theme_TVAppSwitcher)
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .putInt("switch_delay_seconds", 0)
            .commit()
        overlay = AppSwitcherOverlay(context)
    }

    @After
    fun tearDown() {
        overlay.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun getOverlayView(): View {
        val field = AppSwitcherOverlay::class.java.getDeclaredField("overlayView")
        field.isAccessible = true
        return checkNotNull(field.get(overlay) as? View)
    }

    private fun invokeAttachToWindow(view: View) {
        if (view.isAttachedToWindow) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // Robolectric's WindowManagerImpl tracks views without always traversing attachInfo;
        // attach explicitly if needed so ViewPropertyAnimator exit path runs as on real devices.
        val attachInfoClass = Class.forName("android.view.View\$AttachInfo")
        val ctor =
            attachInfoClass.declaredConstructors.firstOrNull { it.parameterCount == 4 }
        if (ctor == null) {
            val viewRootImplClass = Class.forName("android.view.ViewRootImpl")
            val rootCtor = viewRootImplClass.getConstructor(Context::class.java, android.view.Display::class.java)

            @Suppress("DEPRECATION")
            val display = wm.defaultDisplay
            val root = rootCtor.newInstance(context, display)
            val attachInfoField = viewRootImplClass.getDeclaredField("mAttachInfo")
            attachInfoField.isAccessible = true
            val attachInfo = attachInfoField.get(root)
            val dispatchAttached = View::class.java.getDeclaredMethod("dispatchAttachedToWindow", attachInfoClass, Int::class.javaPrimitiveType)
            dispatchAttached.isAccessible = true
            dispatchAttached.invoke(view, attachInfo, View.VISIBLE)
        }
    }

    @Test
    fun dismissCleansUpWhenAnimationIsCancelled() {
        var launchedCount = 0
        overlay.show(sampleApps, 0) { launchedCount++ }
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlay.isVisible())
        val view = getOverlayView()
        invokeAttachToWindow(view)
        assertTrue(view.isAttachedToWindow)

        overlay.confirmAndLaunch()
        // Drain immediate posted mainHandler message so dismissInternal starts the animation.
        shadowOf(Looper.getMainLooper()).runOneTask()
        assertTrue(overlay.isDismissing())

        // Simulate Android cancelling the ViewPropertyAnimator before natural completion.
        view.animate().cancel()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(overlay.isVisible())
        assertFalse(overlay.isDismissing())
        assertEquals(1, launchedCount)
    }

    @Test
    fun fallbackTimeoutCleansUpStuckDismissWithoutAnimationEnd() {
        var launchedCount = 0
        overlay.show(sampleApps, 0) { launchedCount++ }
        shadowOf(Looper.getMainLooper()).idle()

        val view = getOverlayView()
        invokeAttachToWindow(view)

        // Drive dismissInternal, then strip the animation listener to simulate an Android platform
        // animation whose end callback never arrives.
        overlay.confirmAndLaunch()
        shadowOf(Looper.getMainLooper()).runOneTask()
        assertTrue(overlay.isDismissing())

        view.animate().setListener(null)

        // Advance past DISMISS_TIMEOUT_MS (280ms); fallback runnable must complete cleanup.
        shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)

        assertFalse(overlay.isVisible())
        assertFalse(overlay.isDismissing())
        assertEquals(1, launchedCount)
    }

    @Test
    fun showInterruptingDismissCancelsStaleTimeoutAndCallback() {
        var firstCallbackCount = 0
        var secondCallbackCount = 0

        overlay.show(sampleApps, 0) { firstCallbackCount++ }
        shadowOf(Looper.getMainLooper()).idle()

        val view = getOverlayView()
        invokeAttachToWindow(view)

        overlay.confirmAndLaunch()
        shadowOf(Looper.getMainLooper()).runOneTask()
        assertTrue(overlay.isDismissing())

        // Interrupt mid-dismiss with a fresh show().
        overlay.show(sampleApps, 1) { secondCallbackCount++ }
        shadowOf(Looper.getMainLooper()).runToEndOfTasks()

        // Advance well past DISMISS_TIMEOUT_MS and DISMISS_STUCK_GUARD_MS.
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)

        assertNotNull(getOverlayView())
        assertTrue(overlay.isVisible())
        assertFalse(overlay.isDismissing())
        assertEquals(0, firstCallbackCount)
        assertEquals(0, secondCallbackCount)
    }
}
