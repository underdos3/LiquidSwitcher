package com.baris.tvappswitcher.dialogs

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.baris.tvappswitcher.AppInfo
import com.baris.tvappswitcher.AppRepository
import com.baris.tvappswitcher.ConfigManager
import com.baris.tvappswitcher.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class SettingsDialogsTest {
    private lateinit var activity: AppCompatActivity
    private lateinit var previousFocusView: View
    private lateinit var otherFocusView: View

    @Before
    fun setUp() {
        ShadowDialog.reset()
        ShadowToast.reset()
        val hostActivity = Robolectric.buildActivity(TestHostActivity::class.java).setup().get()
        activity = hostActivity
        previousFocusView = hostActivity.previousFocusView
        otherFocusView = hostActivity.otherFocusView
        ConfigManager.clearCacheForTesting()
        ConfigManager
            .getPrefs(activity)
            .edit()
            .clear()
            .commit()

        previousFocusView.requestFocus()
        assertTrue(previousFocusView.hasFocus())
        assertEquals(previousFocusView, activity.currentFocus)

        setCachedApps(emptyList())
    }

    @After
    fun tearDown() {
        setCachedApps(emptyList())
        ShadowDialog.reset()
        ShadowToast.reset()
    }

    @Test
    fun delaySelectionDialog_selectingOptionSavesDismissesRestoresFocusAndCallsOnDismissOnce() {
        var dismissCount = 0
        DelaySelectionDialog(activity) { dismissCount++ }.show()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        otherFocusView.requestFocus()
        assertFalse(previousFocusView.hasFocus())

        val listView = dialog.listView
        listView.performItemClick(listView.getChildAt(2), 2, listView.getItemIdAtPosition(2))
        ShadowLooper.idleMainLooper()

        assertFalse(dialog.isShowing)
        assertEquals(3, ConfigManager.getSwitchDelaySeconds(activity))
        assertEquals(1, dismissCount)
        assertTrue(previousFocusView.hasFocus())
    }

    @Test
    fun delaySelectionDialog_cancelAndBackRestoreFocusAndCallOnDismissOnce() {
        var cancelDismissCount = 0
        DelaySelectionDialog(activity) { cancelDismissCount++ }.show()

        val cancelDialog = ShadowDialog.getLatestDialog() as AlertDialog
        otherFocusView.requestFocus()
        cancelDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertFalse(cancelDialog.isShowing)
        assertEquals(1, cancelDismissCount)
        assertTrue(previousFocusView.hasFocus())

        var backDismissCount = 0
        DelaySelectionDialog(activity) { backDismissCount++ }.show()

        val backDialog = ShadowDialog.getLatestDialog() as AlertDialog
        otherFocusView.requestFocus()
        backDialog.cancel()
        ShadowLooper.idleMainLooper()

        assertFalse(backDialog.isShowing)
        assertEquals(1, backDismissCount)
        assertTrue(previousFocusView.hasFocus())
    }

    @Test
    fun sortOrderDialog_selectingNonCustomModeSavesDismissesAndCallsOnDismissOnce() {
        var dismissCount = 0
        var reorderCount = 0
        SortOrderDialog(
            context = activity,
            onDismiss = { dismissCount++ },
            onReorderRequested = { reorderCount++ },
        ).show()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        otherFocusView.requestFocus()
        val recencyIndex = ConfigManager.SortMode.values().indexOf(ConfigManager.SortMode.RECENCY)
        val listView = dialog.listView
        listView.performItemClick(
            listView.getChildAt(recencyIndex),
            recencyIndex,
            listView.getItemIdAtPosition(recencyIndex),
        )
        ShadowLooper.idleMainLooper()

        assertFalse(dialog.isShowing)
        assertEquals(ConfigManager.SortMode.RECENCY, ConfigManager.getSortMode(activity))
        assertEquals(0, reorderCount)
        assertEquals(1, dismissCount)
        assertTrue(previousFocusView.hasFocus())
    }

    @Test
    fun sortOrderDialog_selectingCustomOrderDismissesBeforeReorderAndDoesNotStealFocus() {
        var dismissCount = 0
        var reorderCount = 0
        var sortDialogShowingWhenReorderOpened = true
        lateinit var sortDialog: AlertDialog

        SortOrderDialog(
            context = activity,
            onDismiss = { dismissCount++ },
            onReorderRequested = {
                reorderCount++
                sortDialogShowingWhenReorderOpened = sortDialog.isShowing
                otherFocusView.requestFocus()
            },
        ).show()

        sortDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(sortDialog.isShowing)

        val customIndex = ConfigManager.SortMode.values().indexOf(ConfigManager.SortMode.CUSTOM)
        val listView = sortDialog.listView
        listView.performItemClick(
            listView.getChildAt(customIndex),
            customIndex,
            listView.getItemIdAtPosition(customIndex),
        )
        ShadowLooper.idleMainLooper()

        assertFalse(sortDialogShowingWhenReorderOpened)
        assertFalse(sortDialog.isShowing)
        assertEquals(ConfigManager.SortMode.CUSTOM, ConfigManager.getSortMode(activity))
        assertEquals(1, reorderCount)
        assertEquals(1, dismissCount)
        assertTrue(otherFocusView.hasFocus())
        assertFalse(previousFocusView.hasFocus())
    }

    @Test
    fun sortOrderDialog_cancelRestoresFocusAndCallsOnDismissOnce() {
        var dismissCount = 0
        SortOrderDialog(
            context = activity,
            onDismiss = { dismissCount++ },
            onReorderRequested = {},
        ).show()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        otherFocusView.requestFocus()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertFalse(dialog.isShowing)
        assertEquals(1, dismissCount)
        assertTrue(previousFocusView.hasFocus())
    }

    @Test
    fun appVisibilityDialog_emptyAppListShowsToastAndDoesNotOpenDialog() {
        var dismissCount = 0
        AppVisibilityDialog(activity) { dismissCount++ }.show()

        assertNull(ShadowDialog.getLatestDialog())
        assertEquals(activity.getString(R.string.no_apps_found), ShadowToast.getTextOfLatestToast())
        assertEquals(0, dismissCount)
    }

    @Test
    fun reorderAppsDialog_emptyAppListShowsToastAndDoesNotOpenDialog() {
        var dismissCount = 0
        ReorderAppsDialog(activity) { dismissCount++ }.show()

        assertNull(ShadowDialog.getLatestDialog())
        assertEquals(activity.getString(R.string.no_apps_to_reorder), ShadowToast.getTextOfLatestToast())
        assertEquals(0, dismissCount)
    }

    @Test
    fun appVisibilityDialog_liveSummaryDeselectAllGuardAndSaveToast() {
        setCachedApps(
            listOf(
                AppInfo(packageName = "com.example.alpha", name = "Alpha"),
                AppInfo(packageName = "com.example.beta", name = "Beta"),
            ),
        )

        var dismissCount = 0
        AppVisibilityDialog(activity) { dismissCount++ }.show()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val decorView = dialog.window!!.decorView
        val summaryView = findTextViewByText(decorView, activity.getString(R.string.apps_selected_count_fmt, 2, 2))
        val selectAllButton = findButtonByText(decorView, activity.getString(R.string.select_all))
        val deselectAllButton = findButtonByText(decorView, activity.getString(R.string.deselect_all))

        assertTrue(saveButton.isEnabled)
        assertNull(ShadowToast.getLatestToast())

        deselectAllButton.performClick()
        assertFalse(saveButton.isEnabled)
        assertEquals(activity.getString(R.string.select_at_least_one_app), summaryView.text.toString())

        selectAllButton.performClick()
        assertTrue(saveButton.isEnabled)
        assertEquals(activity.getString(R.string.apps_selected_count_fmt, 2, 2), summaryView.text.toString())

        otherFocusView.requestFocus()
        saveButton.performClick()
        ShadowLooper.idleMainLooper()

        assertFalse(dialog.isShowing)
        assertEquals(setOf("com.example.alpha", "com.example.beta"), ConfigManager.getEnabledPackages(activity))
        assertEquals(activity.getString(R.string.apps_saved_visible_toast, 2), ShadowToast.getTextOfLatestToast())
        assertEquals(1, dismissCount)
        assertTrue(previousFocusView.hasFocus())
    }

    @Test
    fun appVisibilityDialog_cancelRestoresFocusAndCallsOnDismissOnceWithoutToast() {
        setCachedApps(
            listOf(
                AppInfo(packageName = "com.example.alpha", name = "Alpha"),
            ),
        )

        var dismissCount = 0
        AppVisibilityDialog(activity) { dismissCount++ }.show()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        otherFocusView.requestFocus()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertFalse(dialog.isShowing)
        assertEquals(1, dismissCount)
        assertTrue(previousFocusView.hasFocus())
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun excludedAppsDialog_emptyAppListShowsToastAndDoesNotOpenDialog() {
        var dismissCount = 0
        ExcludedAppsDialog(activity) { dismissCount++ }.show()

        assertNull(ShadowDialog.getLatestDialog())
        assertEquals(activity.getString(R.string.no_apps_found), ShadowToast.getTextOfLatestToast())
        assertEquals(0, dismissCount)
    }

    @Test
    fun excludedAppsDialog_summaryZeroSingularPluralAndAllowsSavingZeroItemsWithoutToast() {
        setCachedApps(
            listOf(
                AppInfo(packageName = "com.example.alpha", name = "Alpha"),
                AppInfo(packageName = "com.example.beta", name = "Beta"),
            ),
        )
        ConfigManager.setExcludedKeyPackages(activity, setOf("com.example.alpha"))

        var dismissCount = 0
        ExcludedAppsDialog(activity) { dismissCount++ }.show()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val decorView = dialog.window!!.decorView
        val summaryView = findTextViewByText(decorView, activity.getString(R.string.excluded_apps_summary_one))
        val selectAllButton = findButtonByText(decorView, activity.getString(R.string.select_all))
        val deselectAllButton = findButtonByText(decorView, activity.getString(R.string.deselect_all))

        assertTrue(saveButton.isEnabled)
        assertNull(ShadowToast.getLatestToast())

        val recyclerView = findRecyclerView(decorView)
        val adapter = recyclerView.adapter!!
        val holder0 = adapter.onCreateViewHolder(recyclerView, 0)
        adapter.onBindViewHolder(holder0, 0)
        val holder1 = adapter.onCreateViewHolder(recyclerView, 0)
        adapter.onBindViewHolder(holder1, 1)
        assertEquals(
            activity.getString(R.string.exclusion_status_excluded),
            holder0.itemView.findViewById<TextView>(R.id.tvVisStatus).text.toString(),
        )
        assertEquals(
            activity.getString(R.string.exclusion_status_active),
            holder1.itemView.findViewById<TextView>(R.id.tvVisStatus).text.toString(),
        )

        selectAllButton.performClick()
        assertTrue(saveButton.isEnabled)
        assertEquals(activity.getString(R.string.excluded_apps_summary_fmt, 2), summaryView.text.toString())

        deselectAllButton.performClick()
        assertTrue(saveButton.isEnabled)
        assertEquals(activity.getString(R.string.excluded_apps_summary_none), summaryView.text.toString())

        otherFocusView.requestFocus()
        saveButton.performClick()
        ShadowLooper.idleMainLooper()

        assertFalse(dialog.isShowing)
        assertEquals(emptySet<String>(), ConfigManager.getExcludedKeyPackages(activity))
        assertNull(ShadowToast.getLatestToast())
        assertEquals(1, dismissCount)
        assertTrue(previousFocusView.hasFocus())
    }

    @Test
    fun excludedAppsDialog_cancelRestoresFocusAndCallsOnDismissOnceWithoutSaving() {
        setCachedApps(
            listOf(
                AppInfo(packageName = "com.example.alpha", name = "Alpha"),
            ),
        )
        ConfigManager.setExcludedKeyPackages(activity, setOf("com.example.alpha"))

        var dismissCount = 0
        ExcludedAppsDialog(activity) { dismissCount++ }.show()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val decorView = dialog.window!!.decorView
        val deselectAllButton = findButtonByText(decorView, activity.getString(R.string.deselect_all))
        deselectAllButton.performClick()

        otherFocusView.requestFocus()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertFalse(dialog.isShowing)
        assertEquals(setOf("com.example.alpha"), ConfigManager.getExcludedKeyPackages(activity))
        assertEquals(1, dismissCount)
        assertTrue(previousFocusView.hasFocus())
        assertNull(ShadowToast.getLatestToast())
    }

    private fun findRecyclerView(root: View): androidx.recyclerview.widget.RecyclerView {
        val matches = mutableListOf<androidx.recyclerview.widget.RecyclerView>()
        collectViews(root) { view ->
            if (view is androidx.recyclerview.widget.RecyclerView) {
                matches.add(view)
            }
        }
        assertEquals("Expected single RecyclerView", 1, matches.size)
        return matches.first()
    }

    private fun setCachedApps(apps: List<AppInfo>) {
        val cachedField = AppRepository::class.java.getDeclaredField("cachedAllApps")
        cachedField.isAccessible = true
        cachedField.set(AppRepository, apps)
        val initializedField = AppRepository::class.java.getDeclaredField("isInitialized")
        initializedField.isAccessible = true
        (initializedField.get(AppRepository) as java.util.concurrent.atomic.AtomicBoolean).set(true)
    }

    private fun findTextViewByText(
        root: View,
        expectedText: String,
    ): TextView {
        val matches = mutableListOf<TextView>()
        collectViews(root) { view ->
            if (view is TextView && view !is Button && view.text?.toString() == expectedText) {
                matches.add(view)
            }
        }
        assertEquals("Expected TextView with text '$expectedText'", 1, matches.size)
        return matches.first()
    }

    private fun findButtonByText(
        root: View,
        expectedText: String,
    ): Button {
        val matches = mutableListOf<Button>()
        collectViews(root) { view ->
            if (view is Button && view.text?.toString() == expectedText) {
                matches.add(view)
            }
        }
        assertEquals("Expected Button with text '$expectedText'", 1, matches.size)
        return matches.first()
    }

    private fun collectViews(
        view: View,
        visitor: (View) -> Unit,
    ) {
        visitor(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectViews(view.getChildAt(i), visitor)
            }
        }
    }

    class TestHostActivity : AppCompatActivity() {
        lateinit var previousFocusView: View
        lateinit var otherFocusView: View

        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat)
            super.onCreate(savedInstanceState)
            val root = FrameLayout(this)
            previousFocusView =
                View(this).apply {
                    isFocusable = true
                    isFocusableInTouchMode = true
                }
            otherFocusView =
                View(this).apply {
                    isFocusable = true
                    isFocusableInTouchMode = true
                }
            root.addView(previousFocusView)
            root.addView(otherFocusView)
            setContentView(root)
        }

        override fun getCurrentFocus(): View? = window?.currentFocus
    }
}
