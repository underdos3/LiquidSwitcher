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

    @Test
    fun dismissDoesNotSnapTransformsMidExitAndResetsAfterFinish() {
        val apps =
            (0 until 10).map { i ->
                AppInfo("App $i", "com.example.tv.app$i", ColorDrawable(Color.BLUE))
            }
        overlay.show(apps, 5) {}
        shadowOf(Looper.getMainLooper()).idle()

        val view = getOverlayView()
        invokeAttachToWindow(view)

        val centerIcon = overlay.activeHolders[5].flIconContainer
        val neighborIcon = overlay.activeHolders[4].flIconContainer
        centerIcon.scaleX = 1.32f
        centerIcon.scaleY = 1.32f
        centerIcon.translationY = -15f
        neighborIcon.scaleX = 1.12f
        neighborIcon.scaleY = 1.12f
        neighborIcon.translationX = -6f
        neighborIcon.translationY = -6f

        overlay.confirmAndLaunch()
        shadowOf(Looper.getMainLooper()).runOneTask()
        assertTrue(overlay.isDismissing())

        // Transforms must NOT snap while the 120ms exit animation is still visible.
        assertEquals(1.32f, centerIcon.scaleX, 0.001f)
        assertEquals(1.32f, centerIcon.scaleY, 0.001f)
        assertEquals(-15f, centerIcon.translationY, 0.001f)
        assertEquals(1.12f, neighborIcon.scaleX, 0.001f)
        assertEquals(-6f, neighborIcon.translationX, 0.001f)

        // Complete dismiss via cancel/end -> finishDismiss must reset all transforms to rest.
        view.animate().cancel()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(overlay.isVisible())
        assertFalse(overlay.isDismissing())
        overlay.activeHolders.forEachIndexed { idx, holder ->
            assertEquals("scaleX not reset at $idx", 1.0f, holder.flIconContainer.scaleX, 0.001f)
            assertEquals("scaleY not reset at $idx", 1.0f, holder.flIconContainer.scaleY, 0.001f)
            assertEquals("translationX not reset at $idx", 0f, holder.flIconContainer.translationX, 0.001f)
            assertEquals("translationY not reset at $idx", 0f, holder.flIconContainer.translationY, 0.001f)
        }
    }

    @Test
    fun midDismissReopenWith50AppsResetsStaleTransformsAndBoundsSpringStarts() {
        val apps =
            (0 until 50).map { i ->
                AppInfo("App $i", "com.example.tv.app$i", ColorDrawable(Color.GREEN))
            }
        overlay.show(apps, 25) {}
        shadowOf(Looper.getMainLooper()).idle()

        val view = getOverlayView()
        invokeAttachToWindow(view)

        // Simulate magnified transforms around index 25 before dismiss begins.
        for (i in 23..27) {
            val icon = overlay.activeHolders[i].flIconContainer
            icon.scaleX = if (i == 25) 1.32f else 1.12f
            icon.scaleY = if (i == 25) 1.32f else 1.12f
            icon.translationX = if (i == 25) 0f else (i - 25) * 4f
            icon.translationY = -10f
        }
        shadowOf(Looper.getMainLooper()).idle()

        overlay.confirmAndLaunch()
        shadowOf(Looper.getMainLooper()).runOneTask()
        assertTrue(overlay.isDismissing())

        val startsBeforeReopen = overlay.activeHolders.map { it.springs.springStartCount }

        // Interrupt dismiss mid-flight with a fresh show() at a new index.
        overlay.show(apps, 10) {}
        shadowOf(Looper.getMainLooper()).runToEndOfTasks()

        assertTrue(overlay.isVisible())
        assertFalse(overlay.isDismissing())

        // Old magnified window [23..27] must have zero stale transforms left behind.
        for (i in 23..27) {
            val icon = overlay.activeHolders[i].flIconContainer
            assertEquals("Stale scaleX at $i", 1.0f, icon.scaleX, 0.001f)
            assertEquals("Stale scaleY at $i", 1.0f, icon.scaleY, 0.001f)
            assertEquals("Stale translationX at $i", 0f, icon.translationX, 0.001f)
            assertEquals("Stale translationY at $i", 0f, icon.translationY, 0.001f)
        }

        var reopenSpringStarts = 0
        for (i in apps.indices) {
            val delta = overlay.activeHolders[i].springs.springStartCount - startsBeforeReopen[i]
            reopenSpringStarts += delta
            if (i !in 8..12) {
                assertEquals("Resting icon at index $i must not start springs on mid-dismiss reopen", 0, delta)
            }
        }
        assertTrue("Expected <= 19 spring starts on mid-dismiss reopen, got $reopenSpringStarts", reopenSpringStarts <= 19)
    }
}
