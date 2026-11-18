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
            setPadding(32.dp, 24.dp, 32.dp, 16.dp)
        }

        val iconBadge = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(56.dp, 56.dp)
            setBackgroundResource(R.drawable.bg_keycap_badge)
            val icon = ImageView(context).apply {
                layoutParams = FrameLayout.LayoutParams(28.dp, 28.dp, Gravity.CENTER)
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
                topMargin = 16.dp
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
            .setOnDismissListener {
                ConfigManager.setListening(context, false)
                onDismiss()
            }
            .setOnKeyListener { _, keyCode, event ->
                if (isStandardNavKey(keyCode)) {
                    false
                } else if (event.action == KeyEvent.ACTION_DOWN) {
                    testDialogTextView?.text = context.getString(
                        R.string.dialog_test_key_detected,
                        ConfigManager.getKeyLabel(keyCode),
                        keyCode,
                    )
                    true
                } else {
                    false
                }
            }
            .create()

        dialog?.show()
        dialog?.setupTvFocus()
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

    private fun AlertDialog.setupTvFocus(): AlertDialog {
        val previousFocus = (context as? androidx.appcompat.app.AppCompatActivity)?.currentFocus
        setOnDismissListener {
            ConfigManager.setListening(context, false)
            previousFocus?.requestFocus()
            onDismiss()
        }
        return this
    }

    private val Int.dp: Int
        get() = (this * context.resources.displayMetrics.density).toInt()
}
