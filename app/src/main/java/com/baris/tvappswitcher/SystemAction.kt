package com.baris.tvappswitcher

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

enum class SystemAction(
    val id: String,
    @param:StringRes val labelRes: Int,
    @param:DrawableRes val iconRes: Int,
    val minSdk: Int = Build.VERSION_CODES.O,
) {
    LAST_APP(
        id = "action:last_app",
        labelRes = R.string.action_last_app,
        iconRes = R.drawable.ic_action_last_app,
    ),
    HOME(
        id = "action:home",
        labelRes = R.string.action_home,
        iconRes = R.drawable.ic_action_home,
    ),
    BACK(
        id = "action:back",
        labelRes = R.string.action_back,
        iconRes = R.drawable.ic_action_back,
    ),
    RECENTS(
        id = "action:recents",
        labelRes = R.string.action_recents,
        iconRes = R.drawable.ic_action_recents,
    ),
    POWER_DIALOG(
        id = "action:power_dialog",
        labelRes = R.string.action_power_dialog,
        iconRes = R.drawable.ic_action_power,
    ),
    SCREENSHOT(
        id = "action:screenshot",
        labelRes = R.string.action_screenshot,
        iconRes = R.drawable.ic_action_screenshot,
        minSdk = Build.VERSION_CODES.P,
    ),
    TV_SETTINGS(
        id = "action:tv_settings",
        labelRes = R.string.action_tv_settings,
        iconRes = R.drawable.ic_action_settings,
    ),
    MUTE(
        id = "action:mute",
        labelRes = R.string.action_mute,
        iconRes = R.drawable.ic_action_mute,
    ),
    ;

    fun isSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= minSdk

    companion object {
        const val PREFIX = "action:"

        fun isActionTarget(target: String?): Boolean = target != null && target.startsWith(PREFIX)

        fun fromId(id: String?): SystemAction? {
            if (!isActionTarget(id)) return null
            return entries.find { it.id == id }
        }

        fun availableActions(sdkInt: Int = Build.VERSION.SDK_INT): List<SystemAction> = entries.filter { it.isSupported(sdkInt) }
    }
}

sealed class ShortcutTarget {
    abstract val targetId: String

    data class Action(
        val action: SystemAction,
    ) : ShortcutTarget() {
        override val targetId: String
            get() = action.id
    }

    data class App(
        val app: AppInfo,
    ) : ShortcutTarget() {
        override val targetId: String
            get() = app.packageName
    }
}
