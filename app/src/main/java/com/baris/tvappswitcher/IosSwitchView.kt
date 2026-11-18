package com.baris.tvappswitcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Checkable

/**
 * An authentic iOS-style toggle switch designed for Android TV D-pad remote navigation.
 *
 * Features:
 * - Proportional pill geometry with smooth sliding thumb and drop shadow
 * - Authentic iOS palette (Active Green #34C759, Neutral Off #38394A, Thumb White #FFFFFF)
 * - TV Focus feedback: Cyan focus ring + subtle scale elevation
 * - Hardware key navigation (DPAD_CENTER, ENTER) and Checkable contract
 */
class IosSwitchView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr),
    Checkable {
    private val density = resources.displayMetrics.density

    private val trackRect = RectF()
    private val focusRingRect = RectF()

    private val trackPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
    private val trackBorderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1f, 1f * density)
        }
    private val thumbPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            setShadowLayer(2.5f * density, 0f, 1.5f * density, 0x4D000000)
        }
    private val focusRingPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            color = Color.parseColor("#00E5FF")
        }

    private val offTrackColor = Color.parseColor("#2A2E42")
    private val onTrackColor = Color.parseColor("#00B8D4")
    private val offBorderColor = Color.parseColor("#40FFFFFF")
    private val onBorderColor = Color.parseColor("#8000E5FF")
    private val offThumbColor = Color.parseColor("#A0A6BE")
    private val onThumbColor = Color.WHITE

    private var isCheckedState = false
    private var progress = 0f
    private var animator: ValueAnimator? = null

    private var onCheckedChangeListener: ((IosSwitchView, Boolean) -> Unit)? = null

    init {
        isFocusable = true
        isClickable = true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        setOnFocusChangeListener { _, hasFocus ->
            val targetScale = if (hasFocus) 1.08f else 1.0f
            val targetTransZ = if (hasFocus) 8f * density else 0f
            animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .translationZ(targetTransZ)
                .setDuration(140L)
                .setInterpolator(DecelerateInterpolator())
                .withLayer()
                .start()
            invalidate()
        }

        setOnClickListener {
            toggle()
        }
    }

    fun setOnCheckedChangeListener(listener: (IosSwitchView, Boolean) -> Unit) {
        onCheckedChangeListener = listener
    }

    override fun isChecked(): Boolean = isCheckedState

    override fun setChecked(checked: Boolean) {
        setChecked(checked, animate = isAttachedToWindow)
    }

    fun setChecked(
        checked: Boolean,
        animate: Boolean,
    ) {
        if (this.isCheckedState == checked) return
        this.isCheckedState = checked

        animator?.cancel()
        if (animate) {
            val target = if (checked) 1f else 0f
            animator =
                ValueAnimator.ofFloat(progress, target).apply {
                    duration = 180L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { va ->
                        progress = va.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
        } else {
            progress = if (checked) 1f else 0f
            invalidate()
        }
        onCheckedChangeListener?.invoke(this, checked)
    }

    override fun toggle() {
        if (!isEnabled) return
        playSoundEffect(SoundEffectConstants.CLICK)
        setChecked(!isCheckedState, animate = true)
    }

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent?,
    ): Boolean {
        if (!isEnabled) return super.onKeyDown(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            toggle()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val defW = (54f * density).toInt()
        val defH = (32f * density).toInt()
        val w = resolveSize(defW, widthMeasureSpec)
        val h = resolveSize(defH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padding = 2f * density
        trackRect.set(padding, padding, w - padding, h - padding)
        val trackRadius = trackRect.height() / 2f

        // Color interpolation for track, border, and thumb
        trackPaint.color = lerpColor(offTrackColor, onTrackColor, progress)
        trackBorderPaint.color = lerpColor(offBorderColor, onBorderColor, progress)
        thumbPaint.color = lerpColor(offThumbColor, onThumbColor, progress)

        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackPaint)
        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackBorderPaint)

        // Draw TV focus ring when focused and window has focus
        if (isFocused && hasWindowFocus()) {
            val ringPad = 1f * density
            focusRingRect.set(
                trackRect.left - ringPad,
                trackRect.top - ringPad,
                trackRect.right + ringPad,
                trackRect.bottom + ringPad,
            )
            canvas.drawRoundRect(focusRingRect, trackRadius + ringPad, trackRadius + ringPad, focusRingPaint)
        }

        // Draw smooth thumb
        val thumbRadius = (trackRect.height() - 4f * density) / 2f
        val minThumbX = trackRect.left + 2f * density + thumbRadius
        val maxThumbX = trackRect.right - 2f * density - thumbRadius
        val thumbX = minThumbX + (maxThumbX - minThumbX) * progress
        val thumbY = trackRect.centerY()

        canvas.drawCircle(thumbX, thumbY, thumbRadius, thumbPaint)
    }

    private fun lerpColor(
        startColor: Int,
        endColor: Int,
        fraction: Float,
    ): Int {
        val a = (Color.alpha(startColor) + (Color.alpha(endColor) - Color.alpha(startColor)) * fraction).toInt()
        val r = (Color.red(startColor) + (Color.red(endColor) - Color.red(startColor)) * fraction).toInt()
        val g = (Color.green(startColor) + (Color.green(endColor) - Color.green(startColor)) * fraction).toInt()
        val b = (Color.blue(startColor) + (Color.blue(endColor) - Color.blue(startColor)) * fraction).toInt()
        return Color.argb(a, r, g, b)
    }

    override fun onDetachedFromWindow() {
        animate()?.cancel()
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        invalidate()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = isCheckedState
    }

    override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
        super.onInitializeAccessibilityEvent(event)
        event.isChecked = isCheckedState
    }
}
