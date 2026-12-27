package com.baris.tvappswitcher.dialogs

import android.content.Context
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

internal fun Context.dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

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
