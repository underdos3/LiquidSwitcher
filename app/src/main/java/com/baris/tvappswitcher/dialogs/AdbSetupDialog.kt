package com.baris.tvappswitcher.dialogs

import android.content.ComponentName
import android.content.Context
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.baris.tvappswitcher.R

class AdbSetupDialog(
    private val context: Context,
    private val onDismiss: () -> Unit,
) {
    fun show(): AlertDialog {
        val (cmd1, cmd2, cmd3) = buildAdbCommands(context)
        val message = context.getString(R.string.adb_setup_msg, cmd1, cmd2, cmd3)

        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.adb_setup_title)
            .setMessage(message)
            .setPositiveButton(R.string.close, null)
            .setOnDismissListener { onDismiss() }
            .show()

        dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.let { button ->
            button.requestFocus()
            button.post { button.requestFocus() }
        }
        return dialog
    }

    companion object {
        internal const val SERVICE_COMPONENT =
            "com.baris.tvappswitcher/com.baris.tvappswitcher.KeyInterceptorService"
        internal const val SHORT_SERVICE_COMPONENT =
            "com.baris.tvappswitcher/.KeyInterceptorService"

        internal fun buildEnableServiceCommand(): String = "adb shell 'SVC=$SERVICE_COMPONENT; " +
            "CUR=\$(settings get secure enabled_accessibility_services); " +
            "case \":\$CUR:\" in " +
            "*\":\$SVC:\"*|*\":$SHORT_SERVICE_COMPONENT:\"*) ;; " +
            "\"\"|\":null:\"|\"::\") settings put secure enabled_accessibility_services \"\$SVC\" ;; " +
            "*) settings put secure enabled_accessibility_services \"\$CUR:\$SVC\" ;; " +
            "esac'"

        internal fun mergeEnabledAccessibilityServices(
            existingServices: String?,
            targetComponent: ComponentName,
        ): String {
            val entries = existingServices
                ?.split(':')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()

            val alreadyPresent = entries.any { entry ->
                ComponentName.unflattenFromString(entry) == targetComponent
            }

            val merged = if (alreadyPresent) {
                entries
            } else {
                entries + targetComponent.flattenToString()
            }

            return merged.joinToString(":")
        }

        internal fun buildAdbCommands(context: Context): Triple<String, String, String> {
            val cmd1 = buildEnableServiceCommand()
            val cmd2 = "adb shell settings put secure accessibility_enabled 1"
            val cmd3 = "adb shell dumpsys deviceidle whitelist +${context.packageName}"
            return Triple(cmd1, cmd2, cmd3)
        }
    }
}
