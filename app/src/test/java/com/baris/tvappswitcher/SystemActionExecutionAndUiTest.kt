package com.baris.tvappswitcher

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.baris.tvappswitcher.dialogs.AppSelectionDialog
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemActionExecutionAndUiTest {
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
        ShadowDialog.reset()
        ShadowToast.reset()
        clearPendingDialogRequestsForTesting()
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
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
    }

    @After
    fun tearDown() {
        service.onDestroy()
        clearPendingDialogRequestsForTesting()
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
        ShadowDialog.reset()
        ShadowToast.reset()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun seedAppRepositoryCache(apps: List<AppInfo>) {
        val field = AppRepository::class.java.getDeclaredField("cachedAllApps")
        field.isAccessible = true
        field.set(AppRepository, apps)
        val byPkgField = AppRepository::class.java.getDeclaredField("cachedAppsByPackage")
        byPkgField.isAccessible = true
        byPkgField.set(AppRepository, apps.associateBy { it.packageName })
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

    private fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val method = KeyInterceptorService::class.java.getDeclaredMethod("onKeyEvent", KeyEvent::class.java)
        method.isAccessible = true
        return method.invoke(service, event) as Boolean
    }

    private fun getFieldString(name: String): String? {
        val field = KeyInterceptorService::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(service) as? String
    }

    @Test
    fun lastAppActionTogglesBetweenPreviousAndCurrentPackages() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, SystemAction.LAST_APP.id)

        // Before any previous app is recorded, pressing Last App shows a toast
        sendWindowStateChanged("com.netflix.ninja")
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_RED)))
        assertEquals(context.getString(R.string.action_no_previous_app_toast), ShadowToast.getTextOfLatestToast())
        assertEquals("com.netflix.ninja", getFieldString("currentForegroundPackage"))

        // Switch to YouTube -> previous = Netflix, current = YouTube
        sendWindowStateChanged("com.google.android.youtube.tv")
        assertEquals("com.netflix.ninja", getFieldString("previousForegroundPackage"))
        assertEquals("com.google.android.youtube.tv", getFieldString("currentForegroundPackage"))

        // First press switches back to Netflix and swaps previous -> YouTube
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_RED)))
        assertEquals("com.netflix.ninja", getFieldString("currentForegroundPackage"))
        assertEquals("com.google.android.youtube.tv", getFieldString("previousForegroundPackage"))

        // Window event for Netflix arrives -> previous remains YouTube
        sendWindowStateChanged("com.netflix.ninja")
        assertEquals("com.netflix.ninja", getFieldString("currentForegroundPackage"))
        assertEquals("com.google.android.youtube.tv", getFieldString("previousForegroundPackage"))

        // Second press toggles back to YouTube and swaps previous -> Netflix
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_RED)))
        assertEquals("com.google.android.youtube.tv", getFieldString("currentForegroundPackage"))
        assertEquals("com.netflix.ninja", getFieldString("previousForegroundPackage"))
    }

    @Test
    fun globalActionsInvokePerformGlobalActionAndShowToastOnFailure() {
        val performed = mutableListOf<Int>()
        service.globalActionPerformer = { action ->
            performed.add(action)
            true
        }

        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_1, SystemAction.HOME.id)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_2, SystemAction.BACK.id)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_3, SystemAction.RECENTS.id)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_4, SystemAction.POWER_DIALOG.id)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_5, SystemAction.SCREENSHOT.id)

        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_1)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_2)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_3)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_4)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_5)))

        assertEquals(
            listOf(
                AccessibilityService.GLOBAL_ACTION_HOME,
                AccessibilityService.GLOBAL_ACTION_BACK,
                AccessibilityService.GLOBAL_ACTION_RECENTS,
                AccessibilityService.GLOBAL_ACTION_POWER_DIALOG,
                AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT,
            ),
            performed,
        )

        // When OEM firmware returns false, show a brief toast
        ShadowToast.reset()
        service.globalActionPerformer = { false }
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_4)))
        assertEquals(context.getString(R.string.action_failed_toast), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun screenshotActionOnApi27ShowsUnavailableToastWithoutCallingGlobalAction() {
        val performed = mutableListOf<Int>()
        service.globalActionPerformer = { action ->
            performed.add(action)
            true
        }

        service.executeShortcutTarget(SystemAction.SCREENSHOT.id, sdkInt = Build.VERSION_CODES.O_MR1)

        assertTrue(performed.isEmpty())
        assertEquals(context.getString(R.string.action_unavailable_toast), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun tvSettingsActionTriesStandardSettingsThenFallsBackToMainSettings() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_GREEN, SystemAction.TV_SETTINGS.id)
        val attemptedIntents = mutableListOf<Intent>()
        service.shortcutActivityStarter = { intent ->
            attemptedIntents.add(intent)
            if (intent.action == Settings.ACTION_SETTINGS) {
                throw ActivityNotFoundException("No standard settings")
            }
        }

        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_GREEN)))

        assertEquals(2, attemptedIntents.size)
        assertEquals(Settings.ACTION_SETTINGS, attemptedIntents[0].action)
        assertEquals("com.android.tv.settings", attemptedIntents[1].component?.packageName)
        assertEquals("com.android.tv.settings.MainSettings", attemptedIntents[1].component?.className)
    }

    @Test
    fun muteActionTogglesMusicStreamMuteWithUiFlag() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_YELLOW, SystemAction.MUTE.id)
        val calls = mutableListOf<Triple<Int, Int, Int>>()
        service.volumeAdjuster = { streamType, direction, flags ->
            calls.add(Triple(streamType, direction, flags))
        }

        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_YELLOW)))

        assertEquals(
            listOf(Triple(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)),
            calls,
        )
    }

    @Test
    fun excludedForegroundAppBypassesCustomSystemActionShortcuts() {
        val performed = mutableListOf<Int>()
        service.globalActionPerformer = { action ->
            performed.add(action)
            true
        }
        ConfigManager.setExcludedKeyPackages(context, setOf("com.livetv.iptv"))
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_BLUE, SystemAction.HOME.id)

        sendWindowStateChanged("com.livetv.iptv")

        assertFalse(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PROG_BLUE)))
        assertTrue(performed.isEmpty())
    }

    @Test
    fun pruneUninstalledPackagesRemovesUninstalledAppsWhilePreservingSystemActions() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_1, SystemAction.LAST_APP.id)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_2, SystemAction.MUTE.id)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_3, "com.netflix.ninja")
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_4, "com.removed.app")

        AppRepository.pruneUninstalledPackages(
            context,
            installedPackages = setOf("com.netflix.ninja", "com.google.android.youtube.tv"),
        )

        val remaining = ConfigManager.getCustomMappings(context)
        assertEquals(SystemAction.LAST_APP.id, remaining[KeyEvent.KEYCODE_1])
        assertEquals(SystemAction.MUTE.id, remaining[KeyEvent.KEYCODE_2])
        assertEquals("com.netflix.ninja", remaining[KeyEvent.KEYCODE_3])
        assertFalse(remaining.containsKey(KeyEvent.KEYCODE_4))
    }

    @Test
    fun mappingAdapterRendersSystemActionLabelAndIconWithoutUninstalledBadge() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_TVAppSwitcher)
        val parent = FrameLayout(activity)

        val mappings =
            linkedMapOf(
                KeyEvent.KEYCODE_PROG_RED to SystemAction.LAST_APP.id,
                KeyEvent.KEYCODE_PROG_GREEN to "com.netflix.ninja",
            )
        val adapter = MappingAdapter(activity, mappings) {}

        val actionHolder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(actionHolder, 0)
        assertEquals(activity.getString(R.string.action_last_app), actionHolder.tvName.text.toString())
        assertNotNull(actionHolder.ivIcon.drawable)
        assertFalse(actionHolder.tvName.text.toString().contains("Uninstalled"))

        val appHolder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(appHolder, 1)
        assertEquals("Netflix", appHolder.tvName.text.toString())
    }

    @Test
    fun appSelectionDialogShowsSystemActionsAndAppsAndGatesScreenshotByApiLevel() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_TVAppSwitcher)

        var chosenTarget: ShortcutTarget? = null
        AppSelectionDialog(
            context = activity,
            onChosen = { chosenTarget = it },
            onDismiss = {},
            sdkInt = Build.VERSION_CODES.O_MR1,
        ).show()
        ShadowLooper.idleMainLooper()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        val rv = findRecyclerView(dialog.window!!.decorView)
        assertNotNull(rv)
        val adapter = rv!!.adapter as ShortcutTargetAdapter

        val actionItems = adapter.items.filterIsInstance<ShortcutTargetAdapter.Item.ActionItem>()
        val appItems = adapter.items.filterIsInstance<ShortcutTargetAdapter.Item.AppItem>()
        val headerItems = adapter.items.filterIsInstance<ShortcutTargetAdapter.Item.Header>()

        assertEquals(2, headerItems.size)
        assertEquals(R.string.section_system_actions, headerItems[0].titleRes)
        assertEquals(R.string.section_apps, headerItems[1].titleRes)
        assertEquals(7, actionItems.size)
        assertFalse(actionItems.any { it.action == SystemAction.SCREENSHOT })
        assertEquals(3, appItems.size)

        // Bind and click first system action (Last App)
        val actionPosition = adapter.items.indexOfFirst { it is ShortcutTargetAdapter.Item.ActionItem }
        val holder = adapter.onCreateViewHolder(rv, ShortcutTargetAdapter.VIEW_TYPE_ACTION)
        adapter.onBindViewHolder(holder, actionPosition)
        holder.itemView.performClick()
        ShadowLooper.idleMainLooper()

        // Binding via RecyclerView adapterPosition requires layout; verify via direct ShortcutTargetAdapter click callback
        // Layout the RecyclerView so bindingAdapterPosition is populated
        val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY)
        val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY)
        rv.measure(widthSpec, heightSpec)
        rv.layout(0, 0, 800, 600)
        val laidOutHolder = rv.findViewHolderForAdapterPosition(actionPosition)
        assertNotNull(laidOutHolder)
        laidOutHolder!!.itemView.performClick()
        ShadowLooper.idleMainLooper()

        assertEquals(ShortcutTarget.Action(SystemAction.LAST_APP), chosenTarget)
        assertFalse(dialog.isShowing)
    }

    private fun findRecyclerView(view: android.view.View): RecyclerView? {
        if (view is RecyclerView) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findRecyclerView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
}
