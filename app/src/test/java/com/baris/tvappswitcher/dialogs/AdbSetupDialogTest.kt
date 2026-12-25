package com.baris.tvappswitcher.dialogs

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.baris.tvappswitcher.KeyInterceptorService
import com.baris.tvappswitcher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
class AdbSetupDialogTest {
    private lateinit var context: Context
    private lateinit var targetComponent: ComponentName

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        targetComponent = ComponentName(context, KeyInterceptorService::class.java)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            null,
        )
    }

    @Test
    fun mergeEnabledAccessibilityServicesWhenEmptyOrNull() {
        val expected = "com.baris.tvappswitcher/com.baris.tvappswitcher.KeyInterceptorService"
        assertEquals(expected, AdbSetupDialog.mergeEnabledAccessibilityServices(null, targetComponent))
        assertEquals(expected, AdbSetupDialog.mergeEnabledAccessibilityServices("", targetComponent))
        assertEquals(expected, AdbSetupDialog.mergeEnabledAccessibilityServices("   ", targetComponent))
    }

    @Test
    fun mergeEnabledAccessibilityServicesPreservesExistingServices() {
        val existing = "com.spocky.projengmenu/.services.ProjectivyAccessibilityService:com.google.android.marvin.talkback/.TalkBackService"
        val merged = AdbSetupDialog.mergeEnabledAccessibilityServices(existing, targetComponent)

        assertEquals(
            "$existing:com.baris.tvappswitcher/com.baris.tvappswitcher.KeyInterceptorService",
            merged,
        )
    }

    @Test
    fun mergeEnabledAccessibilityServicesAvoidsDuplicateForFullClassName() {
        val existing = "com.spocky.projengmenu/.services.ProjectivyAccessibilityService:com.baris.tvappswitcher/com.baris.tvappswitcher.KeyInterceptorService"
        val merged = AdbSetupDialog.mergeEnabledAccessibilityServices(existing, targetComponent)

        assertEquals(existing, merged)
    }

    @Test
    fun mergeEnabledAccessibilityServicesAvoidsDuplicateForShortClassName() {
        val existing = "com.baris.tvappswitcher/.KeyInterceptorService:com.spocky.projengmenu/.services.ProjectivyAccessibilityService"
        val merged = AdbSetupDialog.mergeEnabledAccessibilityServices(existing, targetComponent)

        assertEquals(existing, merged)
    }

    @Test
    fun mergeEnabledAccessibilityServicesCleansExtraColonsAndWhitespace() {
        val existing = " : com.spocky.projengmenu/.services.ProjectivyAccessibilityService : "
        val merged = AdbSetupDialog.mergeEnabledAccessibilityServices(existing, targetComponent)

        assertEquals(
            "com.spocky.projengmenu/.services.ProjectivyAccessibilityService:com.baris.tvappswitcher/com.baris.tvappswitcher.KeyInterceptorService",
            merged,
        )
    }

    @Test
    fun buildAdbCommandsMergesServicesAndIncludesBatteryWhitelist() {
        val otherService = "com.spocky.projengmenu/.services.ProjectivyAccessibilityService"
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            otherService,
        )

        val (cmd1, cmd2, cmd3) = AdbSetupDialog.buildAdbCommands(context)

        assertEquals(
            "adb shell settings put secure enabled_accessibility_services $otherService:com.baris.tvappswitcher/com.baris.tvappswitcher.KeyInterceptorService",
            cmd1,
        )
        assertEquals("adb shell settings put secure accessibility_enabled 1", cmd2)
        assertEquals("adb shell dumpsys deviceidle whitelist +com.baris.tvappswitcher", cmd3)
    }

    @Test
    fun showDisplaysMergedCommandsAndBatteryWhitelistInDialog() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val otherService = "com.spocky.projengmenu/.services.ProjectivyAccessibilityService"
        Settings.Secure.putString(
            activity.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            otherService,
        )

        AdbSetupDialog(activity) {}.show()

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertNotNull(dialog)
        val message = dialog.findViewById<TextView>(android.R.id.message)?.text?.toString().orEmpty()
        assertTrue(
            message.contains(
                "adb shell settings put secure enabled_accessibility_services $otherService:com.baris.tvappswitcher/com.baris.tvappswitcher.KeyInterceptorService",
            ),
        )
        assertTrue(message.contains("adb shell settings put secure accessibility_enabled 1"))
        assertTrue(message.contains("adb shell dumpsys deviceidle whitelist +com.baris.tvappswitcher"))
    }
}
