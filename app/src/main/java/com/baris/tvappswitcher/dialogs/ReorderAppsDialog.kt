package com.baris.tvappswitcher.dialogs

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.baris.tvappswitcher.AppInfo
import com.baris.tvappswitcher.ConfigManager
import com.baris.tvappswitcher.R
import com.baris.tvappswitcher.ReorderAppAdapter
import kotlin.comparisons.compareBy

class ReorderAppsDialog(
    private val context: Context,
    private val onDismiss: () -> Unit,
) {

    private var appsList: MutableList<AppInfo> = mutableListOf()

    fun show() {
        requestAppsForDialog(context) { loadedApps ->
            appsList = sortInstalledApps(loadedApps).toMutableList()
            if (appsList.isEmpty()) {
                Toast.makeText(context, R.string.no_apps_to_reorder, Toast.LENGTH_SHORT).show()
                return@requestAppsForDialog
            }

            val container =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(ContextCompat.getColor(context, R.color.surface_card))
                    setPadding(context.dpToPx(20), context.dpToPx(8), context.dpToPx(20), context.dpToPx(8))
                }

            val tvInstructions =
                TextView(context).apply {
                    text = context.getString(R.string.reorder_instructions)
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(context.dpToPx(4), context.dpToPx(4), context.dpToPx(4), context.dpToPx(12))
                }
            container.addView(tvInstructions)

            val rv =
                RecyclerView(context).apply {
                    layoutManager = LinearLayoutManager(context)
                    clipChildren = false
                    clipToPadding = false
                    setPadding(context.dpToPx(4), context.dpToPx(4), context.dpToPx(4), context.dpToPx(4))
                    layoutParams =
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (context.resources.displayMetrics.heightPixels * 0.52).toInt(),
                        )
                }

            val adapter =
                ReorderAppAdapter(
                    apps = appsList,
                    onOrderChanged = { updatedList ->
                        val packageOrder = updatedList.map { it.packageName }
                        ConfigManager.setCustomAppOrder(context, packageOrder)
                        ConfigManager.setSortMode(context, ConfigManager.SortMode.CUSTOM)
                    },
                )
            rv.adapter = adapter
            container.addView(rv)

            val previousFocus = (context as? AppCompatActivity)?.currentFocus

            AlertDialog
                .Builder(context)
                .setTitle(R.string.dialog_customize_order_title)
                .setView(container)
                .setPositiveButton(R.string.done) { _, _ ->
                    ConfigManager.setCustomAppOrder(context, appsList.map { it.packageName })
                    ConfigManager.setSortMode(context, ConfigManager.SortMode.CUSTOM)
                    onDismiss()
                }.setNeutralButton(R.string.reset_to_az) { _, _ ->
                    val aToZ = appsList.sortedBy { it.name.lowercase() }
                    appsList.clear()
                    appsList.addAll(aToZ)
                    adapter.grabbedPosition = RecyclerView.NO_POSITION
                    adapter.notifyDataSetChanged()
                    ConfigManager.setCustomAppOrder(context, aToZ.map { it.packageName })
                    ConfigManager.setSortMode(context, ConfigManager.SortMode.CUSTOM)
                    onDismiss()
                }.show()
                .setupTvFocus(
                    context = context,
                    previousFocus = previousFocus,
                    onAfterRestoreFocus = onDismiss,
                )
        }
    }

    private fun sortInstalledApps(all: List<AppInfo>): List<AppInfo> {
        val customOrder = ConfigManager.getCustomAppOrder(context)
        val orderIndex = HashMap<String, Int>(customOrder.size)
        for (i in customOrder.indices) {
            orderIndex.putIfAbsent(customOrder[i], i)
        }
        return all.sortedWith(
            compareBy<AppInfo> {
                orderIndex[it.packageName] ?: Int.MAX_VALUE
            }.thenBy { it.name.lowercase() },
        )
    }
}
