package com.baris.tvappswitcher.dialogs

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.baris.tvappswitcher.ConfigManager
import com.baris.tvappswitcher.R

class KeyCaptureDialog(
    private val context: Context,
    private val target: String,
    private val title: String,
    private val onKeyCaptured: (Int) -> Unit,
    private val onDismiss: () -> Unit,
) {

    private var dialog: AlertDialog? = null
    private var keyCaptured = false

    /** Stops listening and closes the dialog, e.g. once a key arrives via broadcast. */
    fun dismiss() {
        keyCaptured = true
        ConfigManager.setListening(context, false)
        dialog?.dismiss()
    }

    fun show() {
        keyCaptured = false
        ConfigManager.setListening(context, true, target)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.dpToPx(32), context.dpToPx(24), context.dpToPx(32), context.dpToPx(16))
        }

        val iconBadge = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dpToPx(56), context.dpToPx(56))
            setBackgroundResource(R.drawable.bg_keycap_badge)
            val icon = ImageView(context).apply {
                layoutParams = FrameLayout.LayoutParams(context.dpToPx(28), context.dpToPx(28), Gravity.CENTER)
                setImageResource(R.drawable.ic_remote)
                setColorFilter(ContextCompat.getColor(context, R.color.accent_primary))
            }
            addView(icon)
        }
        container.addView(iconBadge)

        val parts = context.getString(R.string.dialog_press_remote_key).split("\n\n")
        val tvPrompt = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = context.dpToPx(16)
            }
            gravity = Gravity.CENTER
            text = parts.firstOrNull().orEmpty()
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        container.addView(tvPrompt)

        if (parts.size > 1) {
            val tvHint = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = context.dpToPx(8)
                }
                gravity = Gravity.CENTER
                text = parts.drop(1).joinToString("\n\n")
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            container.addView(tvHint)
        }

        dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(container)
            .setCancelable(true)
            .setNegativeButton(R.string.cancel) { _, _ ->
                ConfigManager.setListening(context, false)
            }
            .setOnCancelListener {
                ConfigManager.setListening(context, false)
            }
            .setOnKeyListener { _, keyCode, event ->
                if (isStandardNavKey(keyCode)) {
                    false
                } else if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCaptured) {
                        return@setOnKeyListener true
                    }
                    keyCaptured = true
                    ConfigManager.setListening(context, false)
                    dialog?.dismiss()
                    onKeyCaptured(keyCode)
                    true
                } else {
                    false
                }
            }
            .show()

        dialog?.setupTvFocus(
            context = context,
            onBeforeRestoreFocus = { ConfigManager.setListening(context, false) },
            onAfterRestoreFocus = onDismiss,
        )
    }

    private fun isStandardNavKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_ESCAPE,
        KeyEvent.KEYCODE_HOME,
        -> true
        else -> false
    }
}
