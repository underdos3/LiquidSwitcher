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

class KeyTesterDialog(
    private val context: Context,
    private val onDismiss: () -> Unit,
) {

    private var dialog: AlertDialog? = null
    private var testDialogTextView: TextView? = null

    /**
     * The accessibility service swallows every non-navigation key while listening and
     * re-delivers it as a KEY_CAPTURED broadcast, so the dialog's own key listener never
     * sees it. The host activity needs this view to render that broadcast.
     */
    val capturedKeyView: TextView?
        get() = testDialogTextView

    fun show() {
        ConfigManager.setListening(context, true, "TEST")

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
                setImageResource(R.drawable.ic_gamepad)
                setColorFilter(ContextCompat.getColor(context, R.color.accent_primary))
            }
            addView(icon)
        }
        container.addView(iconBadge)

        val tv = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = context.dpToPx(16)
            }
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 15f
            text = context.getString(R.string.dialog_test_key_msg)
            setLineSpacing(0f, 1.35f)
        }
        testDialogTextView = tv
        container.addView(tv)

        dialog = AlertDialog.Builder(context)
            .setTitle(R.string.dialog_test_key_title)
            .setView(container)
            .setCancelable(true)
            .setPositiveButton(R.string.done) { _, _ ->
                ConfigManager.setListening(context, false)
            }
            .setOnKeyListener { _, keyCode, event ->
                if (isStandardNavKey(keyCode)) {
                    false
                } else if (event.action == KeyEvent.ACTION_DOWN) {
                    testDialogTextView?.text = formatDetectedKey(context, keyCode)
                    true
                } else {
                    false
                }
            }
            .create()

        dialog?.show()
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

    companion object {
        fun formatCurrentBinding(
            context: Context,
            keyCode: Int,
        ): String {
            val conflict = ConfigManager.findKeyBindingConflict(context, keyCode)
            val shadowedShortcut = ConfigManager.getCustomMappings(context)[keyCode]
            return when (conflict) {
                ConfigManager.KeyBindingConflict.SwitchNext -> {
                    val primary = context.getString(R.string.key_binding_switch_next)
                    if (shadowedShortcut != null) {
                        context.getString(
                            R.string.key_binding_shadowed_fmt,
                            primary,
                            ConfigManager.resolveShortcutTargetLabel(context, shadowedShortcut),
                        )
                    } else {
                        primary
                    }
                }
                ConfigManager.KeyBindingConflict.SwitchPrev -> {
                    val primary = context.getString(R.string.key_binding_switch_prev)
                    if (shadowedShortcut != null) {
                        context.getString(
                            R.string.key_binding_shadowed_fmt,
                            primary,
                            ConfigManager.resolveShortcutTargetLabel(context, shadowedShortcut),
                        )
                    } else {
                        primary
                    }
                }
                is ConfigManager.KeyBindingConflict.CustomShortcut -> {
                    ConfigManager.resolveShortcutTargetLabel(context, conflict.target)
                }
                null -> context.getString(R.string.key_binding_unassigned)
            }
        }

        fun formatDetectedKey(
            context: Context,
            keyCode: Int,
        ): String = context.getString(
            R.string.dialog_test_key_detected,
            ConfigManager.getKeyLabel(keyCode),
            keyCode,
            formatCurrentBinding(context, keyCode),
        )
    }
}
