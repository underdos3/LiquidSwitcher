package com.baris.tvappswitcher.dialogs

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.baris.tvappswitcher.AppInfo
import com.baris.tvappswitcher.AppListAdapter
import com.baris.tvappswitcher.R

class AppSelectionDialog(
    private val context: Context,
    private val onChosen: (AppInfo) -> Unit,
    private val onDismiss: () -> Unit,
) {
    private var dialog: AlertDialog? = null

    fun show() {
        requestAppsForDialog(context) { loadedApps ->
            val apps = loadedApps.sortedBy { it.name.lowercase() }

            val rv =
                RecyclerView(context).apply {
                    layoutManager = LinearLayoutManager(context)
                    setPadding(context.dpToPx(16), context.dpToPx(16), context.dpToPx(16), context.dpToPx(16))
                    setBackgroundColor(context.getColor(R.color.surface_card))
                }

            val previousFocus = (context as? AppCompatActivity)?.currentFocus

            dialog =
                AlertDialog
                    .Builder(context)
                    .setTitle(R.string.dialog_select_app_title)
                    .setView(rv)
                    .show()
                    .setupTvFocus(
                        context = context,
                        previousFocus = previousFocus,
                        onAfterRestoreFocus = onDismiss,
                    )

            rv.adapter =
                AppListAdapter(apps) { app ->
                    dialog?.dismiss()
                    onChosen(app)
                }
        }
    }
}
