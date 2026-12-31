package com.baris.tvappswitcher

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ClassName
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager

@RunWith(RobolectricTestRunner::class)
class PackageManagerCompatTest {
    private lateinit var packageManager: PackageManager

    @Before
    fun setUp() {
        RecordingApplicationInfoPackageManagerShadow.reset()
        packageManager = ApplicationProvider.getApplicationContext<Context>().packageManager
    }

    @After
    fun tearDown() {
        RecordingApplicationInfoPackageManagerShadow.reset()
    }

    private fun installTestPackage(
        packageName: String,
        label: String,
    ) {
        val appInfo =
            ApplicationInfo().apply {
                this.packageName = packageName
                nonLocalizedLabel = label
                metaData = Bundle().apply { putString("key", "value") }
            }
        val packageInfo =
            PackageInfo().apply {
                this.packageName = packageName
                applicationInfo = appInfo
            }
        shadowOf(packageManager).installPackage(packageInfo)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2], shadows = [RecordingApplicationInfoPackageManagerShadow::class])
    fun compatGetApplicationInfo_preApi33_usesIntFlagsOverloadAndReturnsAppInfo() {
        installTestPackage("com.example.legacy", "Legacy App")

        val appInfo = packageManager.compatGetApplicationInfo("com.example.legacy", PackageManager.GET_META_DATA)

        assertEquals("com.example.legacy", appInfo.packageName)
        assertEquals("Legacy App", appInfo.nonLocalizedLabel)
        assertEquals(1, RecordingApplicationInfoPackageManagerShadow.intOverloadCalls)
        assertEquals(0, RecordingApplicationInfoPackageManagerShadow.flagsOverloadCalls)
        assertEquals(PackageManager.GET_META_DATA, RecordingApplicationInfoPackageManagerShadow.lastIntFlags)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2], shadows = [RecordingApplicationInfoPackageManagerShadow::class])
    fun compatGetApplicationInfo_preApi33_propagatesNameNotFoundException() {
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            packageManager.compatGetApplicationInfo("com.example.missing")
        }
        assertEquals(1, RecordingApplicationInfoPackageManagerShadow.intOverloadCalls)
        assertEquals(0, RecordingApplicationInfoPackageManagerShadow.flagsOverloadCalls)
        assertEquals(0, RecordingApplicationInfoPackageManagerShadow.lastIntFlags)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU], shadows = [RecordingApplicationInfoPackageManagerShadow::class])
    fun compatGetApplicationInfo_api33_usesApplicationInfoFlagsOverloadAndReturnsAppInfo() {
        installTestPackage("com.example.modern", "Modern App")

        val appInfo = packageManager.compatGetApplicationInfo("com.example.modern", PackageManager.GET_META_DATA)

        assertEquals("com.example.modern", appInfo.packageName)
        assertEquals("Modern App", appInfo.nonLocalizedLabel)
        assertEquals(1, RecordingApplicationInfoPackageManagerShadow.flagsOverloadCalls)
        assertEquals(0, RecordingApplicationInfoPackageManagerShadow.intOverloadCalls)
        assertEquals(
            PackageManager.GET_META_DATA.toLong(),
            RecordingApplicationInfoPackageManagerShadow.lastApplicationInfoFlags,
        )
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], shadows = [RecordingApplicationInfoPackageManagerShadow::class])
    fun compatGetApplicationInfo_api34_propagatesNameNotFoundException() {
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            packageManager.compatGetApplicationInfo("com.example.missing")
        }
        assertEquals(1, RecordingApplicationInfoPackageManagerShadow.flagsOverloadCalls)
        assertEquals(0, RecordingApplicationInfoPackageManagerShadow.intOverloadCalls)
        assertEquals(0L, RecordingApplicationInfoPackageManagerShadow.lastApplicationInfoFlags)
    }
}

@Implements(className = "android.app.ApplicationPackageManager")
class RecordingApplicationInfoPackageManagerShadow : ShadowApplicationPackageManager() {
    @Implementation
    override fun getApplicationInfo(
        packageName: String,
        flags: Int,
    ): ApplicationInfo {
        if (!inFlagsOverload) {
            intOverloadCalls++
            lastIntFlags = flags
        }
        return super.getApplicationInfo(packageName, flags)
    }

    @Implementation(minSdk = Build.VERSION_CODES.TIRAMISU)
    override fun getApplicationInfo(
        packageName: String,
        @ClassName("android.content.pm.PackageManager\$ApplicationInfoFlags") flags: Any,
    ): ApplicationInfo {
        flagsOverloadCalls++
        lastApplicationInfoFlags = (flags as PackageManager.ApplicationInfoFlags).value
        inFlagsOverload = true
        return try {
            super.getApplicationInfo(packageName, flags)
        } finally {
            inFlagsOverload = false
        }
    }

    companion object {
        private var inFlagsOverload: Boolean = false
        var intOverloadCalls: Int = 0
        var flagsOverloadCalls: Int = 0
        var lastIntFlags: Int? = null
        var lastApplicationInfoFlags: Long? = null

        fun reset() {
            inFlagsOverload = false
            intOverloadCalls = 0
            flagsOverloadCalls = 0
            lastIntFlags = null
            lastApplicationInfoFlags = null
        }
    }
}
