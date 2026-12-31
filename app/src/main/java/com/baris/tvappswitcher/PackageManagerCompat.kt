package com.baris.tvappswitcher

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build

/**
 * Backward-compatible extensions for PackageManager across Android 8.0 (API 26) through Android 15 (API 35).
 * Uses modern ResolveInfoFlags and ApplicationInfoFlags on Android 13+ (API 33) and legacy integer flags on earlier versions.
 */
fun PackageManager.compatQueryIntentActivities(
    intent: Intent,
    flags: Int = 0,
): List<ResolveInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
} else {
    @Suppress("DEPRECATION")
    queryIntentActivities(intent, flags)
}

fun PackageManager.compatResolveActivity(
    intent: Intent,
    flags: Int = 0,
): ResolveInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    resolveActivity(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
} else {
    @Suppress("DEPRECATION")
    resolveActivity(intent, flags)
}

fun PackageManager.compatGetApplicationInfo(
    packageName: String,
    flags: Int = 0,
): ApplicationInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(flags.toLong()))
} else {
    @Suppress("DEPRECATION")
    getApplicationInfo(packageName, flags)
}
