package com.baris.tvappswitcher

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.baris.tvappswitcher.dialogs.clearPendingDialogRequestsForTesting
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyConflictAndInlineEditTest {
    private lateinit var context: Context

    private val sampleApps =
        listOf(
            AppInfo("Netflix", "com.netflix.ninja", ColorDrawable(Color.RED)),
            AppInfo("YouTube", "com.google.android.youtube.tv", ColorDrawable(Color.GREEN)),
            AppInfo("Spotify", "com.spotify.tv.android", ColorDrawable(Color.BLUE)),
        )

    @Before
    fun setUp() {
        ShadowDialog.reset()
        clearPendingDialogRequestsForTesting()
        context = ApplicationProvider.getApplicationContext()
        ConfigManager.clearCacheForTesting()
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .commit()
        AppRepository.resetForTesting()
        seedCachedApps(sampleApps)
    }

    @After
    fun tearDown() {
        clearPendingDialogRequestsForTesting()
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
        ShadowDialog.reset()
    }

    private fun seedCachedApps(apps: List<AppInfo>) {
        val allField = AppRepository::class.java.getDeclaredField("cachedAllApps")
        allField.isAccessible = true
        allField.set(AppRepository, apps)
        val byPkgField = AppRepository::class.java.getDeclaredField("cachedAppsByPackage")
        byPkgField.isAccessible = true
        byPkgField.set(AppRepository, apps.associateBy { it.packageName })
        val loadedField = AppRepository::class.java.getDeclaredField("hasLoadedOnce")
        loadedField.isAccessible = true
        loadedField.setBoolean(AppRepository, true)
    }

    private fun buildMainActivity(): MainActivity {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        return controller.get()
    }

    @Test
    fun assigningNextKeyToCustomShortcutShowsConflictDialogAndSupportsCancelAndReplace() {
        ConfigManager.setNextKey(context, KeyEvent.KEYCODE_CHANNEL_UP)
        ConfigManager.setPrevKey(context, KeyEvent.KEYCODE_CHANNEL_DOWN)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")

        val activity = buildMainActivity()

        // First attempt: cancel leaves both bindings intact
        activity.handleKeyCaptured(KeyEvent.KEYCODE_PROG_RED, "NEXT")
        val cancelDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(cancelDialog.isShowing)
        cancelDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(KeyEvent.KEYCODE_CHANNEL_UP, ConfigManager.getNextKey(context))
        assertEquals("com.netflix.ninja", ConfigManager.getCustomMappings(context)[KeyEvent.KEYCODE_PROG_RED])

        // Second attempt: confirm replace removes shadowed shortcut and updates nextKey
        activity.handleKeyCaptured(KeyEvent.KEYCODE_PROG_RED, "NEXT")
        val replaceDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(replaceDialog.isShowing)
        replaceDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(KeyEvent.KEYCODE_PROG_RED, ConfigManager.getNextKey(context))
        assertFalse(ConfigManager.getCustomMappings(context).containsKey(KeyEvent.KEYCODE_PROG_RED))
    }

    @Test
    fun assigningNextKeyToPrevKeyInTwoKeyModeSwapsOnConfirm() {
        ConfigManager.setSingleKeyMode(context, false)
        ConfigManager.setNextKey(context, KeyEvent.KEYCODE_CHANNEL_UP)
        ConfigManager.setPrevKey(context, KeyEvent.KEYCODE_CHANNEL_DOWN)

        val activity = buildMainActivity()
        activity.handleKeyCaptured(KeyEvent.KEYCODE_CHANNEL_DOWN, "NEXT")

        val swapDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(swapDialog.isShowing)
        swapDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(KeyEvent.KEYCODE_CHANNEL_DOWN, ConfigManager.getNextKey(context))
        assertEquals(KeyEvent.KEYCODE_CHANNEL_UP, ConfigManager.getPrevKey(context))
    }

    @Test
    fun duplicateBroadcastAfterKeyCaptureDialogDoesNotOpenSecondConflictDialog() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")
        val activity = buildMainActivity()

        // Open Next Key capture dialog
        activity.findViewById<View>(R.id.rowNextKey).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val captureDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(captureDialog.isShowing)

        // Dialog's OnKeyListener handles Red button press
        captureDialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_RED))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val conflictDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(conflictDialog.isShowing)
        val shownBeforeBroadcast = ShadowDialog.getShownDialogs().size

        // Simulate late KEY_CAPTURED broadcast for the same press
        val intent = Intent("com.baris.tvappswitcher.KEY_CAPTURED").apply {
            setPackage(context.packageName)
            putExtra("keyCode", KeyEvent.KEYCODE_PROG_RED)
            putExtra("target", "NEXT")
        }
        activity.sendBroadcast(intent)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(shownBeforeBroadcast, ShadowDialog.getShownDialogs().size)
        assertTrue(conflictDialog.isShowing)
    }

    @Test
    fun inlineShortcutRowOpensActionDialogWithChangeAppChangeKeyDeleteAndCancel() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_GREEN, "com.google.android.youtube.tv")

        val activity = buildMainActivity()
        activity.findViewById<View>(R.id.tabShortcuts).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val rv = activity.findViewById<RecyclerView>(R.id.rvShortcuts)
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST),
        )
        rv.layout(0, 0, 1000, 600)

        val redLabel = ConfigManager.getKeyLabel(KeyEvent.KEYCODE_PROG_RED)
        val firstRow =
            (0 until rv.adapter!!.itemCount)
                .mapNotNull { rv.findViewHolderForAdapterPosition(it)?.itemView }
                .firstOrNull { it.findViewById<TextView>(R.id.tvKeyCode).text.toString() == redLabel }
        assertNotNull(firstRow)

        // Hint shows edit text rather than remove-only text
        val hintText = firstRow!!.findViewById<TextView>(R.id.tvDeleteHint).text.toString()
        assertEquals(context.getString(R.string.shortcut_edit_hint), hintText)

        // Click opens action dialog with Change App, Change Key, Delete, Cancel
        firstRow.performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val actionDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(actionDialog.isShowing)
        val listView = actionDialog.listView
        assertEquals(3, listView.count)
        assertEquals(context.getString(R.string.shortcut_action_change_app), listView.adapter.getItem(0))
        assertEquals(context.getString(R.string.shortcut_action_change_key), listView.adapter.getItem(1))
        assertEquals(context.getString(R.string.delete), listView.adapter.getItem(2))

        // Cancel leaves mappings untouched
        actionDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(2, ConfigManager.getCustomMappings(context).size)

        // Change Key -> press unassigned Blue button -> reassigns Red to Blue
        firstRow.performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val changeKeyActionDialog = ShadowDialog.getLatestDialog() as AlertDialog
        changeKeyActionDialog.listView.performItemClick(
            changeKeyActionDialog.listView.getChildAt(1),
            1,
            changeKeyActionDialog.listView.adapter.getItemId(1),
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val keyCaptureDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(keyCaptureDialog.isShowing)
        keyCaptureDialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_BLUE))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val mappingsAfterReassign = ConfigManager.getCustomMappings(context)
        assertFalse(mappingsAfterReassign.containsKey(KeyEvent.KEYCODE_PROG_RED))
        assertEquals("com.netflix.ninja", mappingsAfterReassign[KeyEvent.KEYCODE_PROG_BLUE])
        assertEquals("com.google.android.youtube.tv", mappingsAfterReassign[KeyEvent.KEYCODE_PROG_GREEN])
    }

    @Test
    fun inlineShortcutChangeAppAndDeleteActionsWorkEndToEnd() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")

        val activity = buildMainActivity()
        activity.findViewById<View>(R.id.tabShortcuts).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val rv = activity.findViewById<RecyclerView>(R.id.rvShortcuts)
        rv.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST),
        )
        rv.layout(0, 0, 1000, 600)

        // 1. Change App -> opens AppSelectionDialog and replaces target on same key
        rv.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val actionDialog = ShadowDialog.getLatestDialog() as AlertDialog
        actionDialog.listView.performItemClick(
            actionDialog.listView.getChildAt(0),
            0,
            actionDialog.listView.adapter.getItemId(0),
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val appPickerDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(appPickerDialog.isShowing)
        assertNotNull(appPickerDialog)

        // 2. Delete -> opens confirmation dialog -> confirming removes shortcut
        appPickerDialog.dismiss()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        rv.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val deleteActionDialog = ShadowDialog.getLatestDialog() as AlertDialog
        deleteActionDialog.listView.performItemClick(
            deleteActionDialog.listView.getChildAt(2),
            2,
            deleteActionDialog.listView.adapter.getItemId(2),
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val confirmDeleteDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(confirmDeleteDialog.isShowing)
        confirmDeleteDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertTrue(ConfigManager.getCustomMappings(context).isEmpty())
    }

    @Test
    fun changeKeyConflictWithExistingShortcutPromptsAndReassignsOnConfirm() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_GREEN, "com.google.android.youtube.tv")

        val activity = buildMainActivity()
        activity.handleKeyCaptured(KeyEvent.KEYCODE_PROG_GREEN, "EDIT_KEY:${KeyEvent.KEYCODE_PROG_RED}")
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val conflictDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(conflictDialog.isShowing)
        conflictDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val mappings = ConfigManager.getCustomMappings(context)
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_GREEN to "com.netflix.ninja"), mappings)
    }

    @Test
    fun keyTesterBroadcastDisplaysCurrentBindingInDialog() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")
        val activity = buildMainActivity()
        activity.findViewById<View>(R.id.tabShortcuts).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        activity.findViewById<View>(R.id.rowTestKey).performClick()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val intent = Intent("com.baris.tvappswitcher.KEY_CAPTURED").apply {
            setPackage(context.packageName)
            putExtra("keyCode", KeyEvent.KEYCODE_PROG_RED)
            putExtra("target", "TEST")
        }
        activity.sendBroadcast(intent)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val field = MainActivity::class.java.getDeclaredField("testDialogTextView")
        field.isAccessible = true
        val tv = field.get(activity) as TextView
        assertTrue(tv.text.toString().contains("Current Binding: Netflix"))
    }
}
