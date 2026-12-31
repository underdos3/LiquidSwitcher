package com.baris.tvappswitcher.dialogs

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.baris.tvappswitcher.AppInfo
import com.baris.tvappswitcher.AppVisibilityAdapter
import com.baris.tvappswitcher.R

internal fun showAppMultiSelectDialog(
    context: Context,
    @StringRes titleRes: Int,
    initialSelectedPackages: (List<AppInfo>) -> MutableSet<String>,
    @StringRes checkedStatusRes: Int,
    @StringRes uncheckedStatusRes: Int,
    formatSummary: (selectedCount: Int, totalCount: Int) -> String,
    requireNonEmptySelection: Boolean,
    onSave: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    requestAppsForDialog(context) { loadedApps ->
        val allApps = loadedApps.sortedBy { it.name.lowercase() }
        if (allApps.isEmpty()) {
            Toast.makeText(context, R.string.no_apps_found, Toast.LENGTH_SHORT).show()
            return@requestAppsForDialog
        }

        val previousFocus = (context as? AppCompatActivity)?.currentFocus
        val selectedPackages = initialSelectedPackages(allApps)

        val container =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(context.getColor(R.color.surface_card))
                setPadding(context.dpToPx(16), context.dpToPx(12), context.dpToPx(16), context.dpToPx(8))
            }

        val headerLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dpToPx(8), context.dpToPx(4), context.dpToPx(8), context.dpToPx(12))
            }

        val tvSummary =
            TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
                textSize = 14f
                setTextColor(context.getColor(R.color.accent_primary))
                text = formatSummary(selectedPackages.size, allApps.size)
            }

        val btnSelectAll =
            AppCompatButton(context).apply {
                text = context.getString(R.string.select_all)
                textSize = 13f
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.selector_tv_btn_bg)
                setPadding(context.dpToPx(20), context.dpToPx(8), context.dpToPx(20), context.dpToPx(8))
                isFocusable = true
                isClickable = true
            }

        val btnDeselectAll =
            AppCompatButton(context).apply {
                text = context.getString(R.string.deselect_all)
                textSize = 13f
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.selector_tv_btn_bg)
                setPadding(context.dpToPx(20), context.dpToPx(8), context.dpToPx(20), context.dpToPx(8))
                isFocusable = true
                isClickable = true
                val lp =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                lp.marginStart = context.dpToPx(12)
                layoutParams = lp
            }

        headerLayout.addView(tvSummary)
        headerLayout.addView(btnSelectAll)
        headerLayout.addView(btnDeselectAll)
        container.addView(headerLayout)

        val rv =
            RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                setPadding(context.dpToPx(4), context.dpToPx(4), context.dpToPx(4), context.dpToPx(4))
                val lp =
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (context.resources.displayMetrics.heightPixels * 0.55).toInt(),
                    )
                layoutParams = lp
            }

        var dialog: AlertDialog? = null

        fun updateSummary() {
            tvSummary.text = formatSummary(selectedPackages.size, allApps.size)
            if (requireNonEmptySelection) {
                dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = selectedPackages.isNotEmpty()
            }
        }

        val adapter =
            AppVisibilityAdapter(
                apps = allApps,
                enabledPackages = selectedPackages,
                checkedStatusRes = checkedStatusRes,
                uncheckedStatusRes = uncheckedStatusRes,
                onCountChanged = { updateSummary() },
            )
        rv.adapter = adapter
        container.addView(rv)

        btnSelectAll.setOnClickListener { adapter.selectAll() }
        btnDeselectAll.setOnClickListener { adapter.deselectAll() }

        dialog =
            AlertDialog
                .Builder(context)
                .setTitle(titleRes)
                .setView(container)
                .setPositiveButton(R.string.save) { _, _ ->
                    if (requireNonEmptySelection && selectedPackages.isEmpty()) return@setPositiveButton
                    onSave(selectedPackages)
                }.setNegativeButton(R.string.cancel, null)
                .show()

        updateSummary()
        dialog.setupTvFocus(
            context = context,
            previousFocus = previousFocus,
            onAfterRestoreFocus = onDismiss,
        )
    }
}
