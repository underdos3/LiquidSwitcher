package com.baris.tvappswitcher.dialogs

import android.content.Context
import android.os.Build
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.baris.tvappswitcher.R
import com.baris.tvappswitcher.ShortcutTarget
import com.baris.tvappswitcher.ShortcutTargetAdapter
import com.baris.tvappswitcher.SystemAction

class AppSelectionDialog(
    private val context: Context,
    private val onChosen: (ShortcutTarget) -> Unit,
    private val onDismiss: () -> Unit,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {
    private var dialog: AlertDialog? = null

    fun show() {
        requestAppsForDialog(context) { loadedApps ->
            val actions = SystemAction.availableActions(sdkInt)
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
                    .setTitle(R.string.dialog_select_shortcut_target_title)
                    .setView(rv)
                    .show()
                    .setupTvFocus(
                        context = context,
                        previousFocus = previousFocus,
                        onAfterRestoreFocus = onDismiss,
                    )

            val adapter =
                ShortcutTargetAdapter(actions, apps) { target ->
                    dialog?.dismiss()
                    onChosen(target)
                }
            rv.adapter = adapter

            val firstSelectablePos =
                adapter.items.indexOfFirst { it !is ShortcutTargetAdapter.Item.Header }
            if (firstSelectablePos >= 0) {
                rv.post {
                    rv.findViewHolderForAdapterPosition(firstSelectablePos)?.itemView?.requestFocus()
                }
            }
        }
    }
}
