package com.baris.tvappswitcher.dialogs

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.baris.tvappswitcher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DialogExtensionsTest {

    class TestHostActivity : AppCompatActivity() {
        lateinit var targetView: View
        lateinit var otherView: View

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_TVAppSwitcher)
            super.onCreate(savedInstanceState)
            val container = LinearLayout(this)
            targetView = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(100, 100)
                isFocusable = true
                isFocusableInTouchMode = true
            }
            otherView = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(100, 100)
                isFocusable = true
                isFocusableInTouchMode = true
            }
            container.addView(targetView)
            container.addView(otherView)
            setContentView(container)
        }

        override fun getCurrentFocus(): View? = window?.decorView?.findFocus()
    }

    @Test
    fun dpToPxScalesByDisplayDensityAndTruncatesToInt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val metrics = context.resources.displayMetrics
        val originalDensity = metrics.density
        try {
            metrics.density = 1.0f
            assertEquals(0, context.dpToPx(0))
            assertEquals(16, context.dpToPx(16))

            metrics.density = 2.0f
            assertEquals(32, context.dpToPx(16))
            assertEquals(112, context.dpToPx(56))

            metrics.density = 1.5f
            assertEquals(22, context.dpToPx(15))
            assertEquals(12, context.dpToPx(8))
        } finally {
            metrics.density = originalDensity
        }
    }

    @Test
    fun setupTvFocusClearsAndRestoresListViewSelectionOnFocusChange() {
        val activity = Robolectric.buildActivity(TestHostActivity::class.java).setup().get()
        val items = arrayOf("One", "Two", "Three")
        val adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_single_choice, items)

        val dialog = AlertDialog.Builder(activity)
            .setSingleChoiceItems(adapter, 1, null)
            .show()
            .setupTvFocus(activity)
        shadowOf(Looper.getMainLooper()).idle()

        val listView = dialog.listView
        assertNotNull(listView)
        listView.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        listView.layout(0, 0, 400, 600)
        listView.setSelection(1)

        assertTrue("Expected ListView children to be laid out", listView.childCount >= 3)
        val listener = listView.onFocusChangeListener
        assertNotNull(listener)

        // Pre-mark all children selected, then lose focus: every child must be cleared.
        for (i in 0 until listView.childCount) {
            listView.getChildAt(i).isSelected = true
        }
        listener.onFocusChange(listView, false)
        for (i in 0 until listView.childCount) {
            assertFalse("Child $i should not be selected on focus loss", listView.getChildAt(i).isSelected)
        }

        // Regain focus: only the child matching selectedItemPosition - firstVisiblePosition is selected.
        listener.onFocusChange(listView, true)
        val expectedIndex = listView.selectedItemPosition - listView.firstVisiblePosition
        for (i in 0 until listView.childCount) {
            assertEquals(
                "Unexpected selection state for child $i",
                i == expectedIndex,
                listView.getChildAt(i).isSelected,
            )
        }

        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun setupTvFocusRestoresDefaultActivityCurrentFocusOnDismiss() {
        val activity = Robolectric.buildActivity(TestHostActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val targetView = activity.targetView
        val otherView = activity.otherView

        assertTrue(targetView.requestFocus())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(targetView, activity.currentFocus)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Test")
            .show()
            .setupTvFocus(activity)
        shadowOf(Looper.getMainLooper()).idle()

        // Move focus away before dismiss so we can verify dismiss restores targetView.
        assertTrue(otherView.requestFocus())
        assertEquals(otherView, activity.currentFocus)

        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(targetView.hasFocus())
        assertEquals(targetView, activity.currentFocus)
    }

    @Test
    fun setupTvFocusRunsDismissCallbacksAndPreviousFocusRestoreInExactOrder() {
        val activity = Robolectric.buildActivity(TestHostActivity::class.java).setup().get()
        val events = mutableListOf<String>()

        val trackedPreviousFocus = object : View(activity) {
            override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean {
                events.add("restoreFocus")
                return true
            }
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Order Test")
            .show()
            .setupTvFocus(
                context = activity,
                previousFocus = trackedPreviousFocus,
                onBeforeRestoreFocus = { events.add("before") },
                onAfterRestoreFocus = { events.add("after") },
            )
        shadowOf(Looper.getMainLooper()).idle()

        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("before", "restoreFocus", "after"), events)
    }

    @Test
    fun setupTvFocusSkipsFocusRestoreWhenShouldRestoreFocusReturnsFalse() {
        val activity = Robolectric.buildActivity(TestHostActivity::class.java).setup().get()
        val events = mutableListOf<String>()

        val trackedPreviousFocus = object : View(activity) {
            override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean {
                events.add("restoreFocus")
                return true
            }
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Skip Restore Test")
            .show()
            .setupTvFocus(
                context = activity,
                previousFocus = trackedPreviousFocus,
                shouldRestoreFocus = { false },
                onBeforeRestoreFocus = { events.add("before") },
                onAfterRestoreFocus = { events.add("after") },
            )
        shadowOf(Looper.getMainLooper()).idle()

        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("before", "after"), events)
    }
}
