package com.baris.tvappswitcher.dialogs

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.baris.tvappswitcher.AppInfo
import com.baris.tvappswitcher.AppRepository
import java.util.WeakHashMap

private val pendingAppDialogContexts = WeakHashMap<Context, Boolean>()

internal fun Context.dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

internal fun Context.isActivityActive(): Boolean {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) {
            return !current.isFinishing && !current.isDestroyed
        }
        current = current.baseContext
    }
    return true
}

internal fun requestAppsForDialog(
    context: Context,
    onLoaded: (List<AppInfo>) -> Unit,
) {
    if (!context.isActivityActive()) {
        return
    }
    synchronized(pendingAppDialogContexts) {
        if (pendingAppDialogContexts[context] == true) {
            return
        }
        pendingAppDialogContexts[context] = true
    }

    AppRepository.getAllAppsAsync(context) { apps ->
        synchronized(pendingAppDialogContexts) {
            pendingAppDialogContexts.remove(context)
        }
        if (!context.isActivityActive()) {
            return@getAllAppsAsync
        }
        onLoaded(apps)
    }
}

@VisibleForTesting
internal fun clearPendingDialogRequestsForTesting() {
    synchronized(pendingAppDialogContexts) {
        pendingAppDialogContexts.clear()
    }
}

internal fun AlertDialog.setupTvFocus(
    context: Context,
    previousFocus: View? = (context as? AppCompatActivity)?.currentFocus,
    shouldRestoreFocus: () -> Boolean = { true },
    onBeforeRestoreFocus: (() -> Unit)? = null,
    onAfterRestoreFocus: (() -> Unit)? = null,
): AlertDialog {
    listView?.let { lv ->
        lv.setOnFocusChangeListener { _, hasFocus ->
            for (i in 0 until lv.childCount) {
                val child = lv.getChildAt(i)
                if (!hasFocus) {
                    child.isSelected = false
                } else if (i == lv.selectedItemPosition - lv.firstVisiblePosition) {
                    child.isSelected = true
                }
            }
        }
    }
    setOnDismissListener {
        onBeforeRestoreFocus?.invoke()
        if (shouldRestoreFocus()) {
            previousFocus?.requestFocus()
        }
        onAfterRestoreFocus?.invoke()
    }
    return this
}
