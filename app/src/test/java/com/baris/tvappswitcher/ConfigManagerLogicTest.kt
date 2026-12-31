package com.baris.tvappswitcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.baris.tvappswitcher.dialogs.KeyTesterDialog
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfigManagerLogicTest {
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConfigManager.clearCacheForTesting()
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .commit()
        AppRepository.resetForTesting()
        seedCachedApps(
            listOf(
                AppInfo("Netflix", "com.netflix.ninja", ColorDrawable(Color.RED)),
                AppInfo("YouTube", "com.google.android.youtube.tv", ColorDrawable(Color.GREEN)),
            ),
        )
    }

    @After
    fun tearDown() {
        AppRepository.resetForTesting()
        ConfigManager.clearCacheForTesting()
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

    @Test
    fun testSerializationRoundTrip() {
        // Custom Mappings
        val originalMappings =
            mapOf(
                183 to "com.netflix.ninja",
                184 to "com.google.android.youtube.tv",
            )
        val mappingsJson = json.encodeToString(originalMappings)
        val decodedMappings: Map<Int, String> = json.decodeFromString(mappingsJson)

        assertEquals(originalMappings, decodedMappings)

        // Custom App Order
        val originalOrder = listOf("com.netflix.ninja", "com.amazon", "com.youtube")
        val orderJson = json.encodeToString(originalOrder)
        val decodedOrder: List<String> = json.decodeFromString(orderJson)

        assertEquals(originalOrder, decodedOrder)

        // Recency map
        val originalRecency = mapOf("com.amazon" to 123456L, "com.youtube" to 98765L)
        val recencyJson = json.encodeToString(originalRecency)
        val decodedRecency: Map<String, Long> = json.decodeFromString(recencyJson)

        assertEquals(originalRecency, decodedRecency)
    }

    @Test
    fun testBoundaryCoercionLogic() {
        // Dock Scale: coerceIn(60, 140)
        assertEquals(60, 10.coerceIn(60, 140))
        assertEquals(140, 200.coerceIn(60, 140))
        assertEquals(100, 100.coerceIn(60, 140))

        // Dock Transparency: coerceIn(0, 90)
        assertEquals(0, (-10).coerceIn(0, 90))
        assertEquals(90, 100.coerceIn(0, 90))
        assertEquals(45, 45.coerceIn(0, 90))

        // Dock Bottom Margin: coerceIn(0, 72)
        assertEquals(0, (-5).coerceIn(0, 72))
        assertEquals(72, 100.coerceIn(0, 72))
        assertEquals(36, 36.coerceIn(0, 72))

        // Dock Dim: coerceIn(0, 80)
        assertEquals(0, (-20).coerceIn(0, 80))
        assertEquals(80, 100.coerceIn(0, 80))
        assertEquals(50, 50.coerceIn(0, 80))
    }

    @Test
    fun testFindKeyBindingConflictTwoKeyAndSingleKeyModes() {
        ConfigManager.setSingleKeyMode(context, false)
        ConfigManager.setNextKey(context, KeyEvent.KEYCODE_CHANNEL_UP)
        ConfigManager.setPrevKey(context, KeyEvent.KEYCODE_CHANNEL_DOWN)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")

        // Two-key mode detects SwitchNext, SwitchPrev, CustomShortcut, and null
        assertEquals(
            ConfigManager.KeyBindingConflict.SwitchNext,
            ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_CHANNEL_UP),
        )
        assertEquals(
            ConfigManager.KeyBindingConflict.SwitchPrev,
            ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_CHANNEL_DOWN),
        )
        assertEquals(
            ConfigManager.KeyBindingConflict.CustomShortcut(KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja"),
            ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_PROG_RED),
        )
        assertNull(ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_PROG_BLUE))

        // Excluding the same target suppresses self-conflict
        assertNull(
            ConfigManager.findKeyBindingConflict(
                context,
                KeyEvent.KEYCODE_CHANNEL_UP,
                excludeTarget = ConfigManager.KeyBindingTarget.SwitchNext,
            ),
        )
        assertNull(
            ConfigManager.findKeyBindingConflict(
                context,
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                excludeTarget = ConfigManager.KeyBindingTarget.SwitchPrev,
            ),
        )
        assertNull(
            ConfigManager.findKeyBindingConflict(
                context,
                KeyEvent.KEYCODE_PROG_RED,
                excludeTarget = ConfigManager.KeyBindingTarget.CustomShortcut(KeyEvent.KEYCODE_PROG_RED),
            ),
        )

        // Single-key mode ignores prevKey
        ConfigManager.setSingleKeyMode(context, true)
        assertNull(ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_CHANNEL_DOWN))
        assertEquals(
            ConfigManager.KeyBindingConflict.SwitchNext,
            ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_CHANNEL_UP),
        )

        // In single-key mode, a custom shortcut on prevKey is reported as CustomShortcut
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_CHANNEL_DOWN, "com.google.android.youtube.tv")
        assertEquals(
            ConfigManager.KeyBindingConflict.CustomShortcut(KeyEvent.KEYCODE_CHANNEL_DOWN, "com.google.android.youtube.tv"),
            ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_CHANNEL_DOWN),
        )

        // Disabling single-key mode restores SwitchPrev precedence over the shadowed shortcut
        ConfigManager.setSingleKeyMode(context, false)
        assertEquals(
            ConfigManager.KeyBindingConflict.SwitchPrev,
            ConfigManager.findKeyBindingConflict(context, KeyEvent.KEYCODE_CHANNEL_DOWN),
        )
    }

    @Test
    fun testReassignCustomMappingAtomicallyUpdatesCacheAndPrefs() {
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_GREEN, "com.google.android.youtube.tv")

        // Move Red -> Blue
        ConfigManager.reassignCustomMapping(
            context,
            oldKeyCode = KeyEvent.KEYCODE_PROG_RED,
            newKeyCode = KeyEvent.KEYCODE_PROG_BLUE,
            packageName = "com.netflix.ninja",
        )

        val afterMove = ConfigManager.getCustomMappings(context)
        assertFalse(afterMove.containsKey(KeyEvent.KEYCODE_PROG_RED))
        assertEquals("com.netflix.ninja", afterMove[KeyEvent.KEYCODE_PROG_BLUE])
        assertEquals("com.google.android.youtube.tv", afterMove[KeyEvent.KEYCODE_PROG_GREEN])

        // Reassigning onto an existing key overwrites target and removes old key
        ConfigManager.reassignCustomMapping(
            context,
            oldKeyCode = KeyEvent.KEYCODE_PROG_BLUE,
            newKeyCode = KeyEvent.KEYCODE_PROG_GREEN,
            packageName = "com.netflix.ninja",
        )
        val afterOverwrite = ConfigManager.getCustomMappings(context)
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_GREEN to "com.netflix.ninja"), afterOverwrite)

        // Same-key reassignment keeps the entry intact with updated target
        ConfigManager.reassignCustomMapping(
            context,
            oldKeyCode = KeyEvent.KEYCODE_PROG_GREEN,
            newKeyCode = KeyEvent.KEYCODE_PROG_GREEN,
            packageName = "com.google.android.youtube.tv",
        )
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_GREEN to "com.google.android.youtube.tv"), ConfigManager.getCustomMappings(context))

        // Verify persistence after cache clear
        ConfigManager.clearCacheForTesting()
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_GREEN to "com.google.android.youtube.tv"), ConfigManager.getCustomMappings(context))
    }

    @Test
    fun testKeyTesterDialogFormattingForAllBindingStates() {
        ConfigManager.setSingleKeyMode(context, false)
        ConfigManager.setNextKey(context, KeyEvent.KEYCODE_CHANNEL_UP)
        ConfigManager.setPrevKey(context, KeyEvent.KEYCODE_CHANNEL_DOWN)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_RED, "com.netflix.ninja")
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_GREEN, SystemAction.HOME.id)
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_PROG_YELLOW, "com.removed.uninstalled.app")

        val nextText = KeyTesterDialog.formatDetectedKey(context, KeyEvent.KEYCODE_CHANNEL_UP)
        assertTrue(nextText.contains("Current Binding: Switch Next"))

        val prevText = KeyTesterDialog.formatDetectedKey(context, KeyEvent.KEYCODE_CHANNEL_DOWN)
        assertTrue(prevText.contains("Current Binding: Switch Prev"))

        val appText = KeyTesterDialog.formatDetectedKey(context, KeyEvent.KEYCODE_PROG_RED)
        assertTrue(appText.contains("Current Binding: Netflix"))

        val actionText = KeyTesterDialog.formatDetectedKey(context, KeyEvent.KEYCODE_PROG_GREEN)
        assertTrue(actionText.contains("Current Binding: Home"))

        val uninstalledText = KeyTesterDialog.formatDetectedKey(context, KeyEvent.KEYCODE_PROG_YELLOW)
        assertTrue(uninstalledText.contains("Current Binding: com.removed.uninstalled.app"))

        val unassignedText = KeyTesterDialog.formatDetectedKey(context, KeyEvent.KEYCODE_PROG_BLUE)
        assertTrue(unassignedText.contains("Current Binding: Unassigned"))

        // When single-key mode is disabled while prevKey collides with an existing shortcut, surface the shadow
        ConfigManager.saveCustomMapping(context, KeyEvent.KEYCODE_CHANNEL_DOWN, "com.google.android.youtube.tv")
        val shadowedText = KeyTesterDialog.formatDetectedKey(context, KeyEvent.KEYCODE_CHANNEL_DOWN)
        assertTrue(shadowedText.contains("Current Binding: Switch Prev (shadows YouTube)"))
    }
}
