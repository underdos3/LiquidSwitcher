package com.baris.tvappswitcher.dialogs

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.baris.tvappswitcher.AppRepository
import com.baris.tvappswitcher.ConfigManager
import com.baris.tvappswitcher.R

class AppVisibilityDialog(
    private val context: Context,
    private val onDismiss: () -> Unit,
) {
    private var dialog: AlertDialog? = null

    fun show() {
        dialog =
            showAppMultiSelectDialog(
                context = context,
                titleRes = R.string.dialog_manage_visibility_title,
                initialSelectedPackages = { allApps ->
                    ConfigManager.getEnabledPackages(context)?.toMutableSet()
                        ?: allApps.map { it.packageName }.toMutableSet()
                },
                checkedStatusRes = R.string.visibility_status_visible,
                uncheckedStatusRes = R.string.visibility_status_hidden,
                formatSummary = { selectedCount, totalCount ->
                    if (selectedCount > 0) {
                        context.getString(R.string.apps_selected_count_fmt, selectedCount, totalCount)
                    } else {
                        context.getString(R.string.select_at_least_one_app)
                    }
                },
                requireNonEmptySelection = true,
                onSave = { selected ->
                    ConfigManager.setEnabledPackages(context, selected)
                    AppRepository.refreshAppsAsync(context)
                    Toast
                        .makeText(
                            context,
                            context.getString(R.string.apps_saved_visible_toast, selected.size),
                            Toast.LENGTH_SHORT,
                        ).show()
                },
                onDismiss = onDismiss,
            )
    }
}
