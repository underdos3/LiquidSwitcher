package com.baris.tvappswitcher

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
class ServiceHealthAndBatteryTest {
    @Test
    fun resolveServiceHealthStateCoversAllFourStates() {
        assertEquals(
            MainActivity.ServiceHealthState.ACTIVE,
            MainActivity.resolveServiceHealthState(
                isEnabledInSettings = true,
                isServiceBound = true,
                isBatteryOptimizationIgnored = true,
            ),
        )
        assertEquals(
            MainActivity.ServiceHealthState.ACTIVE_BATTERY_RESTRICTED,
            MainActivity.resolveServiceHealthState(
                isEnabledInSettings = true,
                isServiceBound = true,
                isBatteryOptimizationIgnored = false,
            ),
        )
        assertEquals(
            MainActivity.ServiceHealthState.ENABLED_UNBOUND,
            MainActivity.resolveServiceHealthState(
                isEnabledInSettings = true,
                isServiceBound = false,
                isBatteryOptimizationIgnored = true,
            ),
        )
        assertEquals(
            MainActivity.ServiceHealthState.ENABLED_UNBOUND,
            MainActivity.resolveServiceHealthState(
                isEnabledInSettings = true,
                isServiceBound = false,
                isBatteryOptimizationIgnored = false,
            ),
        )
        assertEquals(
            MainActivity.ServiceHealthState.INACTIVE,
            MainActivity.resolveServiceHealthState(
                isEnabledInSettings = false,
                isServiceBound = false,
                isBatteryOptimizationIgnored = false,
            ),
        )
        assertEquals(
            MainActivity.ServiceHealthState.INACTIVE,
            MainActivity.resolveServiceHealthState(
                isEnabledInSettings = false,
                isServiceBound = true,
                isBatteryOptimizationIgnored = true,
            ),
        )
    }

    @Test
    fun updateServiceStatusReflectsAllFourStatesInStatusPill() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val powerManager = activity.getSystemService(PowerManager::class.java)
        val shadowPowerManager = Shadows.shadowOf(powerManager)
        val label = activity.findViewById<TextView>(R.id.tvServiceStatusLabel)
        val dot = activity.findViewById<View>(R.id.serviceStatusDot)
        val serviceName = "${activity.packageName}/${KeyInterceptorService::class.java.name}"

        // 1. INACTIVE
        Settings.Secure.putInt(activity.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        Settings.Secure.putString(activity.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        activity.isServiceBoundProvider = { false }
        shadowPowerManager.setIgnoringBatteryOptimizations(activity.packageName, false)
        activity.updateServiceStatus()

        assertEquals(MainActivity.ServiceHealthState.INACTIVE, activity.getServiceHealthState())
        assertEquals(activity.getString(R.string.service_status_inactive), label.text.toString())
        assertEquals(ContextCompat.getColor(activity, R.color.text_secondary), label.currentTextColor)
        assertEquals(R.drawable.bg_status_dot_off, Shadows.shadowOf(dot.background).createdFromResId)

        // 2. ENABLED_UNBOUND (enabled in Settings.Secure, including short class name, but instance is null)
        Settings.Secure.putInt(activity.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Settings.Secure.putString(
            activity.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${activity.packageName}/.KeyInterceptorService",
        )
        activity.isServiceBoundProvider = { false }
        shadowPowerManager.setIgnoringBatteryOptimizations(activity.packageName, true)
        activity.updateServiceStatus()

        assertEquals(MainActivity.ServiceHealthState.ENABLED_UNBOUND, activity.getServiceHealthState())
        assertEquals(activity.getString(R.string.service_status_unbound), label.text.toString())
        assertEquals(ContextCompat.getColor(activity, R.color.status_warning), label.currentTextColor)
        assertEquals(R.drawable.bg_status_dot_warning, Shadows.shadowOf(dot.background).createdFromResId)

        // 3. ACTIVE_BATTERY_RESTRICTED
        Settings.Secure.putString(activity.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, serviceName)
        activity.isServiceBoundProvider = { true }
        shadowPowerManager.setIgnoringBatteryOptimizations(activity.packageName, false)
        activity.updateServiceStatus()

        assertEquals(MainActivity.ServiceHealthState.ACTIVE_BATTERY_RESTRICTED, activity.getServiceHealthState())
        assertEquals(activity.getString(R.string.service_status_battery_restricted), label.text.toString())
        assertEquals(ContextCompat.getColor(activity, R.color.status_warning), label.currentTextColor)
        assertEquals(R.drawable.bg_status_dot_warning, Shadows.shadowOf(dot.background).createdFromResId)

        // 4. ACTIVE
        shadowPowerManager.setIgnoringBatteryOptimizations(activity.packageName, true)
        activity.updateServiceStatus()

        assertEquals(MainActivity.ServiceHealthState.ACTIVE, activity.getServiceHealthState())
        assertEquals(activity.getString(R.string.service_status_active), label.text.toString())
        assertEquals(ContextCompat.getColor(activity, R.color.text_primary), label.currentTextColor)
        assertEquals(R.drawable.bg_status_dot_on, Shadows.shadowOf(dot.background).createdFromResId)
    }

    @Test
    fun statusPillClickShowsBatteryRestrictedDialogWithBatterySettingsAction() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val powerManager = activity.getSystemService(PowerManager::class.java)
        Settings.Secure.putInt(activity.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Settings.Secure.putString(
            activity.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${activity.packageName}/${KeyInterceptorService::class.java.name}",
        )
        activity.isServiceBoundProvider = { true }
        Shadows.shadowOf(powerManager).setIgnoringBatteryOptimizations(activity.packageName, false)

        activity.findViewById<View>(R.id.tvServiceStatus).performClick()

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertNotNull(dialog)
        assertEquals(
            activity.getString(R.string.open_battery_settings),
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString(),
        )
        val message = dialog.findViewById<TextView>(android.R.id.message)?.text?.toString().orEmpty()
        assertTrue(message.contains(activity.getString(R.string.service_binding_active)))
        assertTrue(message.contains(activity.getString(R.string.service_battery_restricted)))
    }

    @Test
    fun statusPillClickShowsUnboundRecoveryDialog() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val powerManager = activity.getSystemService(PowerManager::class.java)
        Settings.Secure.putInt(activity.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Settings.Secure.putString(
            activity.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${activity.packageName}/${KeyInterceptorService::class.java.name}",
        )
        activity.isServiceBoundProvider = { false }
        Shadows.shadowOf(powerManager).setIgnoringBatteryOptimizations(activity.packageName, false)

        activity.findViewById<View>(R.id.tvServiceStatus).performClick()

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertNotNull(dialog)
        assertEquals(
            activity.getString(R.string.open_settings),
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString(),
        )
        assertEquals(
            activity.getString(R.string.open_battery_settings),
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString(),
        )
        val message = dialog.findViewById<TextView>(android.R.id.message)?.text?.toString().orEmpty()
        assertTrue(message.contains(activity.getString(R.string.service_binding_unbound)))
        assertTrue(message.contains("Recovery steps:"))
    }

    @Test
    fun launchBatteryOptimizationSettingsUsesPrimaryIntentWhenAvailable() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val launched = mutableListOf<Intent>()

        val result = activity.launchBatteryOptimizationSettings { intent ->
            launched.add(intent)
        }

        assertTrue(result)
        assertEquals(1, launched.size)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, launched[0].action)
        assertTrue(launched[0].flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun launchBatteryOptimizationSettingsFallsBackToAppDetailsOnActivityNotFound() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val attempted = mutableListOf<Intent>()

        val result = activity.launchBatteryOptimizationSettings { intent ->
            attempted.add(intent)
            if (intent.action == Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) {
                throw ActivityNotFoundException("Battery settings unavailable")
            }
        }

        assertTrue(result)
        assertEquals(2, attempted.size)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, attempted[0].action)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, attempted[1].action)
        assertEquals(Uri.fromParts("package", activity.packageName, null), attempted[1].data)
    }

    @Test
    fun launchBatteryOptimizationSettingsFallsBackToTvSettingsWhenBothFail() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val attempted = mutableListOf<Intent>()

        val result = activity.launchBatteryOptimizationSettings { intent ->
            attempted.add(intent)
            if (intent.action == Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS ||
                intent.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            ) {
                throw ActivityNotFoundException("Not supported on TV firmware")
            }
        }

        assertFalse(result)
        assertEquals(3, attempted.size)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, attempted[0].action)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, attempted[1].action)
        assertEquals("com.android.tv.settings", attempted[2].component?.packageName)
        assertEquals("com.android.tv.settings.MainSettings", attempted[2].component?.className)
    }
}
