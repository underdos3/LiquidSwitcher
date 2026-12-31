package com.baris.tvappswitcher.dialogs

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.baris.tvappswitcher.ConfigManager
import com.baris.tvappswitcher.R

class ExcludedAppsDialog(
    private val context: Context,
    private val onDismiss: () -> Unit,
) {
    private var dialog: AlertDialog? = null

    fun show() {
        dialog =
            showAppMultiSelectDialog(
                context = context,
                titleRes = R.string.dialog_excluded_apps_title,
                initialSelectedPackages = {
                    ConfigManager.getExcludedKeyPackages(context).toMutableSet()
                },
                checkedStatusRes = R.string.exclusion_status_excluded,
                uncheckedStatusRes = R.string.exclusion_status_active,
                formatSummary = { selectedCount, _ -> formatSummary(selectedCount) },
                requireNonEmptySelection = false,
                onSave = { selected ->
                    ConfigManager.setExcludedKeyPackages(context, selected)
                },
                onDismiss = onDismiss,
            )
    }

    private fun formatSummary(count: Int): String = when (count) {
        0 -> context.getString(R.string.excluded_apps_summary_none)
        1 -> context.getString(R.string.excluded_apps_summary_one)
        else -> context.getString(R.string.excluded_apps_summary_fmt, count)
    }
}
