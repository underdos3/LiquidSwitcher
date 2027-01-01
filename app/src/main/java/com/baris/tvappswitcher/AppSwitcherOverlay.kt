package com.baris.tvappswitcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.Outline
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

class AppSwitcherOverlay(
    private val context: Context,
) {
    internal class IconSprings(
        private val targetView: View,
    ) {
        private fun createSpring(property: DynamicAnimation.ViewProperty) = SpringAnimation(targetView, property).apply {
            spring =
                SpringForce().apply {
                    dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY
                    stiffness = 900f
                }
        }

        private val scaleX = createSpring(DynamicAnimation.SCALE_X)
        private val scaleY = createSpring(DynamicAnimation.SCALE_Y)
        private val transX = createSpring(DynamicAnimation.TRANSLATION_X)
        private val transY = createSpring(DynamicAnimation.TRANSLATION_Y)

        @VisibleForTesting
        internal var animateCallCount: Int = 0
            private set

        @VisibleForTesting
        internal var springStartCount: Int = 0
            private set

        @VisibleForTesting
        internal var cancelCallCount: Int = 0
            private set

        @VisibleForTesting
        internal var lastTargetScale: Float = Float.NaN
            private set

        @VisibleForTesting
        internal var lastTargetX: Float = Float.NaN
            private set

        @VisibleForTesting
        internal var lastTargetY: Float = Float.NaN
            private set

        private fun animatePropertyIfNeeded(
            animation: SpringAnimation,
            currentValue: Float,
            targetValue: Float,
        ) {
            if (!animation.isRunning && kotlin.math.abs(currentValue - targetValue) <= TRANSFORM_REST_EPSILON) {
                return
            }
            springStartCount++
            animation.animateToFinalPosition(targetValue)
        }

        fun animateTo(
            targetScale: Float,
            targetX: Float,
            targetY: Float,
        ) {
            animateCallCount++
            lastTargetScale = targetScale
            lastTargetX = targetX
            lastTargetY = targetY
            animatePropertyIfNeeded(scaleX, targetView.scaleX, targetScale)
            animatePropertyIfNeeded(scaleY, targetView.scaleY, targetScale)
            animatePropertyIfNeeded(transX, targetView.translationX, targetX)
            animatePropertyIfNeeded(transY, targetView.translationY, targetY)
        }

        fun cancel() {
            cancelCallCount++
            scaleX.cancel()
            scaleY.cancel()
            transX.cancel()
            transY.cancel()
        }
    }

    internal class DockItemHolder(
        val rootView: View,
        val flIconContainer: View,
        val ivOverlayAppIcon: ImageView,
        val springs: IconSprings,
    ) {
        var packageName: String? = null
        var lastTargetScale: Float = Float.NaN
        var lastTargetShiftX: Float = Float.NaN
        var lastTargetLiftY: Float = Float.NaN
        var lastElevation: Float = Float.NaN
        var lastItemAlpha: Float = Float.NaN

        fun resetTargetState() {
            lastTargetScale = Float.NaN
            lastTargetShiftX = Float.NaN
            lastTargetLiftY = Float.NaN
            lastElevation = Float.NaN
            lastItemAlpha = Float.NaN
        }

        fun resetForPool() {
            springs.cancel()
            packageName = null
            rootView.tag = null
            rootView.elevation = 2f
            rootView.alpha = 1.0f
            flIconContainer.scaleX = 1.0f
            flIconContainer.scaleY = 1.0f
            flIconContainer.translationX = 0f
            flIconContainer.translationY = 0f
            flIconContainer.alpha = 1.0f
            ivOverlayAppIcon.alpha = 1.0f
            ivOverlayAppIcon.contentDescription = null
            resetTargetState()
        }
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var attachedWindowManager: WindowManager? = null
    private var isAddedToWindowManager = false
    private var overlayView: View? = null

    @Volatile
    private var isVisible = false

    @Volatile
    private var isDismissing = false

    @Volatile
    private var isPreviewMode = false

    @Volatile
    private var dismissStartedAtMs = 0L
    private var dismissGeneration = 0L
    private var dismissTimeoutRunnable: Runnable? = null

    private var currentApps: List<AppInfo> = emptyList()
    private var selectedIndex = 0
    private var onAppChosen: ((AppInfo) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable =
        Runnable {
            confirmAndLaunch()
        }
    private val previewDismissRunnable =
        Runnable {
            dismiss()
        }

    private var llDockTooltipContainer: LinearLayout? = null
    private var tvDockTooltip: TextView? = null
    private var vDockCountdown: View? = null
    private var hsvOverlay: HorizontalScrollView? = null
    private var llApps: LinearLayout? = null

    @VisibleForTesting
    internal val activeHolders = mutableListOf<DockItemHolder>()
    private val detachedHolders = ArrayDeque<DockItemHolder>()
    private var lastSelectedIndex = NO_SELECTION
    private var lastSelectionScalePercent = -1
    private var lastPopulatedScalePercent = -1
    private var needsFullSelectionSync = true
    private var isFirstTooltipPlacement = true

    private data class AppliedPreviewStyle(
        val scalePercent: Int,
        val transparencyPercent: Int,
        val bottomMarginDp: Int,
        val dimPercent: Int,
        val showAppName: Boolean,
        val showCountdown: Boolean,
        val countdownDelaySec: Int,
    )

    private var activePreviewStyle: ConfigManager.DockPreviewStyle? = null
    private var lastAppliedPreviewStyle: AppliedPreviewStyle? = null

    @VisibleForTesting
    internal var inflationCountForTesting: Int = 0
        private set

    @VisibleForTesting
    internal var springAllocationCountForTesting: Int = 0
        private set

    @VisibleForTesting
    internal var windowManagerUpdateLayoutCountForTesting: Int = 0
        private set

    @VisibleForTesting
    internal var populateAppsCallCountForTesting: Int = 0
        private set

    @VisibleForTesting
    internal var countdownAnimationStartCountForTesting: Int = 0
        private set

    @VisibleForTesting
    internal var onSelectionItemUpdatedForTesting: ((Int) -> Unit)? = null

    private fun checkStuckDismiss(): Boolean {
        if (isDismissing &&
            dismissStartedAtMs > 0L &&
            SystemClock.uptimeMillis() - dismissStartedAtMs > DISMISS_STUCK_GUARD_MS
        ) {
            mainHandler.post { cancelPendingDismiss() }
            return true
        }
        return false
    }

    fun isShowing(): Boolean = isVisible() && !isDismissing()

    fun isVisible(): Boolean {
        if (checkStuckDismiss()) return false
        return isVisible
    }

    fun isDismissing(): Boolean {
        if (checkStuckDismiss()) return false
        return isDismissing
    }

    fun isInPreviewMode(): Boolean = isShowing() && isPreviewMode

    fun show(
        apps: List<AppInfo>,
        initialIndex: Int,
        onSelected: (AppInfo) -> Unit,
    ) {
        // Handle empty state
        if (apps.isEmpty()) {
            showEmptyState()
            return
        }

        currentApps = apps
        selectedIndex = initialIndex.coerceIn(0, apps.size - 1)
        onAppChosen = onSelected

        mainHandler.post {
            mainHandler.removeCallbacks(previewDismissRunnable)
            isPreviewMode = false
            activePreviewStyle = null
            lastAppliedPreviewStyle = null
            cancelPendingDismiss()
            if (!isVisible || (!isAddedToWindowManager && overlayView?.isAttachedToWindow != true)) {
                createAndAddView()
            } else {
                overlayView?.let { applyOverlayMetrics(it) }
            }
            populateApps()
            updateSelection()
            resetAutoDismissTimer()
            hideEmptyState()
        }
    }

    /**
     * Shows or updates the actual switcher overlay on screen so visual setting adjustments in
     * Switcher Look reflect immediately in-place without intercepting remote navigation keys.
     */
    fun showOrUpdatePreview(
        apps: List<AppInfo>,
        style: ConfigManager.DockPreviewStyle? = null,
    ) {
        if (apps.isEmpty()) return

        mainHandler.post {
            mainHandler.removeCallbacks(autoDismissRunnable)
            mainHandler.removeCallbacks(previewDismissRunnable)
            val appsChanged = hasAppListChanged(apps)
            currentApps = apps

            if (!isVisible || isDismissing || (!isAddedToWindowManager && overlayView?.isAttachedToWindow != true)) {
                selectedIndex = (apps.size / 2).coerceIn(0, apps.size - 1)
                cancelPendingDismiss()
                isPreviewMode = true
                activePreviewStyle = style
                createAndAddView()
                populateApps()
                updateSelection()
                hideEmptyState()

                val appliedStyle = resolvePreviewStyle()
                lastAppliedPreviewStyle = appliedStyle
                if (appliedStyle.showCountdown) {
                    startCountdownAnimation(appliedStyle.countdownDelaySec)
                } else {
                    vDockCountdown?.animate()?.cancel()
                    vDockCountdown?.visibility = View.GONE
                }
            } else {
                isPreviewMode = true
                activePreviewStyle = style
                if (appsChanged) {
                    selectedIndex = selectedIndex.coerceIn(0, apps.size - 1)
                }
                overlayView?.let { applyLiveStyleUpdates(it, appsChanged = appsChanged) }
            }

            mainHandler.postDelayed(previewDismissRunnable, PREVIEW_AUTO_DISMISS_MS)
        }
    }

    /**
     * Updates visual properties of an already-visible preview overlay without re-fetching or
     * re-sorting the app list.
     */
    fun updateLivePreviewStyle(style: ConfigManager.DockPreviewStyle? = null) {
        mainHandler.post {
            if (!isVisible || isDismissing || !isPreviewMode || (!isAddedToWindowManager && overlayView?.isAttachedToWindow != true)) {
                if (currentApps.isNotEmpty()) {
                    showOrUpdatePreview(currentApps, style)
                }
                return@post
            }
            mainHandler.removeCallbacks(autoDismissRunnable)
            mainHandler.removeCallbacks(previewDismissRunnable)
            activePreviewStyle = style
            overlayView?.let { applyLiveStyleUpdates(it, appsChanged = false) }
            mainHandler.postDelayed(previewDismissRunnable, PREVIEW_AUTO_DISMISS_MS)
        }
    }

    private fun hasAppListChanged(apps: List<AppInfo>): Boolean {
        if (activeHolders.size != apps.size) return true
        for (i in apps.indices) {
            val holder = activeHolders[i]
            val app = apps[i]
            if (holder.packageName != app.packageName || holder.ivOverlayAppIcon.contentDescription != app.name) {
                return true
            }
        }
        return false
    }

    private fun effectiveScalePercent(): Int = (if (isPreviewMode) activePreviewStyle?.scalePercent else null) ?: ConfigManager.getDockScalePercent(context)

    private fun effectiveTransparencyPercent(): Int = (if (isPreviewMode) activePreviewStyle?.transparencyPercent else null) ?: ConfigManager.getDockTransparencyPercent(context)

    private fun effectiveBottomMarginDp(): Int = (if (isPreviewMode) activePreviewStyle?.bottomMarginDp else null) ?: ConfigManager.getDockBottomMarginDp(context)

    private fun effectiveDimPercent(): Int = (if (isPreviewMode) activePreviewStyle?.dimPercent else null) ?: ConfigManager.getDockBackgroundDimPercent(context)

    private fun effectiveShowAppName(): Boolean = (if (isPreviewMode) activePreviewStyle?.showAppName else null) ?: ConfigManager.isShowAppNameEnabled(context)

    private fun effectiveCountdownEnabled(): Boolean = (if (isPreviewMode) activePreviewStyle?.countdownEnabled else null) ?: ConfigManager.isCountdownBarEnabled(context)

    private fun effectiveSwitchDelaySeconds(): Int = (if (isPreviewMode) activePreviewStyle?.switchDelaySeconds else null) ?: ConfigManager.getSwitchDelaySeconds(context)

    private fun resolvePreviewStyle(): AppliedPreviewStyle = AppliedPreviewStyle(
        scalePercent = effectiveScalePercent(),
        transparencyPercent = effectiveTransparencyPercent(),
        bottomMarginDp = effectiveBottomMarginDp(),
        dimPercent = effectiveDimPercent(),
        showAppName = effectiveShowAppName(),
        showCountdown = effectiveCountdownEnabled(),
        countdownDelaySec = effectiveSwitchDelaySeconds().takeIf { it > 0 } ?: 2,
    )

    private fun removeOverlayFromWindowManager(view: View) {
        val shouldRemove = isAddedToWindowManager || view.isAttachedToWindow
        isAddedToWindowManager = false
        val targetWm = attachedWindowManager ?: windowManager
        attachedWindowManager = null
        if (!shouldRemove) return
        try {
            targetWm.removeViewImmediate(view)
        } catch (e: Exception) {
            Log.w("AppSwitcherOverlay", "Error detaching overlay view: ${e.message}")
        }
    }

    private fun cancelPendingDismiss() {
        if (!isDismissing) return
        dismissGeneration++
        dismissTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissTimeoutRunnable = null
        overlayView?.let { view ->
            view.animate().setListener(null)
            view.animate().cancel()
            removeOverlayFromWindowManager(view)
        }
        isVisible = false
        isDismissing = false
        isPreviewMode = false
        activePreviewStyle = null
        lastAppliedPreviewStyle = null
        dismissStartedAtMs = 0L
        isFirstTooltipPlacement = true
        cancelActiveSpringsAndResetTargets(resetTransforms = true)
    }

    private fun showEmptyState() {
        mainHandler.post {
            mainHandler.removeCallbacks(previewDismissRunnable)
            isPreviewMode = false
            activePreviewStyle = null
            lastAppliedPreviewStyle = null
            cancelPendingDismiss()
            if (!isVisible || (!isAddedToWindowManager && overlayView?.isAttachedToWindow != true)) {
                createAndAddView()
            }
            val emptyState = overlayView?.findViewById<LinearLayout>(R.id.llEmptyState)
            val dockPill = overlayView?.findViewById<View>(R.id.flDockPill)
            val tooltipContainer = overlayView?.findViewById<View>(R.id.llDockTooltipContainer)

            emptyState?.visibility = View.VISIBLE
            dockPill?.visibility = View.GONE
            tooltipContainer?.visibility = View.GONE
            isVisible = true
            isDismissing = false
            dismissStartedAtMs = 0L
        }
    }

    private fun hideEmptyState() {
        val emptyState = overlayView?.findViewById<LinearLayout>(R.id.llEmptyState)
        val dockPill = overlayView?.findViewById<View>(R.id.flDockPill)
        emptyState?.visibility = View.GONE
        dockPill?.visibility = View.VISIBLE
    }

    fun next() {
        if (!isVisible || isDismissing || currentApps.isEmpty()) return
        mainHandler.post {
            selectedIndex = (selectedIndex + 1) % currentApps.size
            updateSelection()
            resetAutoDismissTimer()
        }
    }

    fun prev() {
        if (!isVisible || isDismissing || currentApps.isEmpty()) return
        mainHandler.post {
            selectedIndex = if (selectedIndex - 1 < 0) currentApps.size - 1 else selectedIndex - 1
            updateSelection()
            resetAutoDismissTimer()
        }
    }

    fun confirmAndLaunch() {
        mainHandler.post {
            if (!isVisible || isDismissing) return@post
            val chosen = currentApps.getOrNull(selectedIndex)
            dismissInternal {
                chosen?.let { onAppChosen?.invoke(it) }
            }
        }
    }

    fun dismiss() {
        mainHandler.post {
            dismissInternal()
        }
    }

    fun destroy() {
        dismissGeneration++
        dismissTimeoutRunnable = null
        mainHandler.removeCallbacksAndMessages(null)
        overlayView?.let { view ->
            view.animate().setListener(null)
            view.animate().cancel()
            removeOverlayFromWindowManager(view)
        }
        vDockCountdown?.animate()?.cancel()
        llDockTooltipContainer?.animate()?.cancel()
        activeHolders.forEach { it.springs.cancel() }
        detachedHolders.forEach { it.springs.cancel() }
        activeHolders.clear()
        detachedHolders.clear()
        lastSelectedIndex = NO_SELECTION
        lastSelectionScalePercent = -1
        lastPopulatedScalePercent = -1
        needsFullSelectionSync = true
        overlayView = null
        llApps = null
        hsvOverlay = null
        tvDockTooltip = null
        llDockTooltipContainer = null
        vDockCountdown = null
        isVisible = false
        isDismissing = false
        isPreviewMode = false
        activePreviewStyle = null
        lastAppliedPreviewStyle = null
        dismissStartedAtMs = 0L
    }

    private fun dismissInternal(onComplete: (() -> Unit)? = null) {
        mainHandler.removeCallbacks(autoDismissRunnable)
        mainHandler.removeCallbacks(previewDismissRunnable)
        vDockCountdown?.animate()?.cancel()
        vDockCountdown?.visibility = View.GONE
        llDockTooltipContainer?.animate()?.cancel()
        cancelActiveSpringsAndResetTargets()
        val view = overlayView
        if (!isVisible || view == null) {
            isVisible = false
            isDismissing = false
            isPreviewMode = false
            dismissStartedAtMs = 0L
            onComplete?.invoke()
            return
        }
        if (isDismissing) {
            if (dismissStartedAtMs > 0L && SystemClock.uptimeMillis() - dismissStartedAtMs >= DISMISS_TIMEOUT_MS) {
                cancelPendingDismiss()
                onComplete?.invoke()
            }
            return
        }

        isDismissing = true
        dismissStartedAtMs = SystemClock.uptimeMillis()
        val gen = ++dismissGeneration
        dismissTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissTimeoutRunnable = null

        view.animate().setListener(null)
        view.animate().cancel()

        if (!view.isAttachedToWindow && !isAddedToWindowManager) {
            finishDismiss(gen, view, onComplete)
            return
        }
        if (!view.isAttachedToWindow) {
            finishDismiss(gen, view, onComplete)
            return
        }

        val density = context.resources.displayMetrics.density
        val fallback = Runnable { finishDismiss(gen, view, onComplete) }
        dismissTimeoutRunnable = fallback
        mainHandler.postDelayed(fallback, DISMISS_TIMEOUT_MS)

        view
            .animate()
            .translationY(42f * density)
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(DISMISS_DURATION_MS)
            .setInterpolator(AccelerateInterpolator())
            .setListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.animate().setListener(null)
                        finishDismiss(gen, view, onComplete)
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        view.animate().setListener(null)
                        finishDismiss(gen, view, onComplete)
                    }
                },
            ).start()
    }

    private fun finishDismiss(
        gen: Long,
        view: View,
        onComplete: (() -> Unit)? = null,
    ) {
        if (gen != dismissGeneration) return
        dismissGeneration++
        dismissTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissTimeoutRunnable = null
        view.animate().setListener(null)
        view.visibility = View.GONE
        removeOverlayFromWindowManager(view)
        isVisible = false
        isDismissing = false
        isPreviewMode = false
        activePreviewStyle = null
        lastAppliedPreviewStyle = null
        dismissStartedAtMs = 0L
        isFirstTooltipPlacement = true
        cancelActiveSpringsAndResetTargets(resetTransforms = true)
        onComplete?.invoke()
    }

    private fun shouldShowCountdownBar(): Boolean = effectiveCountdownEnabled() &&
        (isPreviewMode || effectiveSwitchDelaySeconds() > 0)

    private fun applyOverlayMetrics(view: View) {
        val density = context.resources.displayMetrics.density
        val scalePercent = effectiveScalePercent()
        val scale = scalePercent / 100f
        val bottomMarginDp = effectiveBottomMarginDp()

        val flDockPill = view.findViewById<LiquidDockView>(R.id.flDockPill)
        if (isPreviewMode) {
            flDockPill?.refreshCustomization(
                scalePercent = scalePercent,
                transparencyPercent = effectiveTransparencyPercent(),
            )
        } else {
            flDockPill?.refreshCustomization()
        }

        val cornerPad = (24f * density * scale).toInt()
        hsvOverlay?.setPadding(cornerPad, 0, cornerPad, 0)

        flDockPill?.setPadding(
            (26f * density * scale).toInt(),
            (12f * density * scale).toInt(),
            (26f * density * scale).toInt(),
            (12f * density * scale).toInt(),
        )

        val showAppName = effectiveShowAppName()
        val showCountdown = shouldShowCountdownBar()
        if (showAppName || showCountdown) {
            val tooltipParams = llDockTooltipContainer?.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            tooltipParams?.bottomMargin = (20f * density * scale).toInt()
            llDockTooltipContainer?.layoutParams = tooltipParams
        } else {
            llDockTooltipContainer?.visibility = View.GONE
        }

        view.setPadding(
            view.paddingLeft,
            (56f * density).toInt(),
            view.paddingRight,
            (bottomMarginDp * density).toInt(),
        )
    }

    private fun buildLayoutParams(
        dimPercent: Int,
        primaryDisplay: Display?,
    ): WindowManager.LayoutParams {
        val density = context.resources.displayMetrics.density
        val dimFlag = if (dimPercent > 0) WindowManager.LayoutParams.FLAG_DIM_BEHIND else 0
        val blurFlag =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            } else {
                0
            }

        val overlayType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

        return WindowManager
            .LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    dimFlag or
                    blurFlag,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                dimAmount = (dimPercent / 100f).coerceIn(0f, 0.8f)
                y = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    blurBehindRadius = (22f * density).toInt()
                }
                if (primaryDisplay != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    windowAnimations = 0
                }
            }
    }

    private fun getTargetWindowManager(primaryDisplay: Display?): WindowManager = primaryDisplay?.let { display ->
        context.createDisplayContext(display).getSystemService(Context.WINDOW_SERVICE) as WindowManager
    } ?: windowManager

    private fun applyLiveStyleUpdates(
        view: View,
        appsChanged: Boolean,
    ) {
        val nextStyle = resolvePreviewStyle()
        val prevStyle = lastAppliedPreviewStyle
        val scaleChanged = prevStyle == null || prevStyle.scalePercent != nextStyle.scalePercent
        val transparencyChanged = prevStyle == null || prevStyle.transparencyPercent != nextStyle.transparencyPercent
        val marginChanged = prevStyle == null || prevStyle.bottomMarginDp != nextStyle.bottomMarginDp
        val dimChanged = prevStyle == null || prevStyle.dimPercent != nextStyle.dimPercent
        val appNameChanged = prevStyle == null || prevStyle.showAppName != nextStyle.showAppName
        val countdownChanged =
            prevStyle == null ||
                prevStyle.showCountdown != nextStyle.showCountdown ||
                prevStyle.countdownDelaySec != nextStyle.countdownDelaySec

        val density = context.resources.displayMetrics.density
        val scale = nextStyle.scalePercent / 100f
        val flDockPill = view.findViewById<LiquidDockView>(R.id.flDockPill)

        if (scaleChanged || transparencyChanged) {
            flDockPill?.refreshCustomization(
                scalePercent = nextStyle.scalePercent,
                transparencyPercent = nextStyle.transparencyPercent,
            )
        }

        if (scaleChanged) {
            val cornerPad = (24f * density * scale).toInt()
            hsvOverlay?.setPadding(cornerPad, 0, cornerPad, 0)
            flDockPill?.setPadding(
                (26f * density * scale).toInt(),
                (12f * density * scale).toInt(),
                (26f * density * scale).toInt(),
                (12f * density * scale).toInt(),
            )
        }

        if (scaleChanged || appNameChanged || countdownChanged) {
            if (nextStyle.showAppName || nextStyle.showCountdown) {
                val tooltipParams = llDockTooltipContainer?.layoutParams as? android.view.ViewGroup.MarginLayoutParams
                tooltipParams?.bottomMargin = (20f * density * scale).toInt()
                llDockTooltipContainer?.layoutParams = tooltipParams
            } else {
                llDockTooltipContainer?.visibility = View.GONE
            }
        }

        if (marginChanged) {
            view.setPadding(
                view.paddingLeft,
                (56f * density).toInt(),
                view.paddingRight,
                (nextStyle.bottomMarginDp * density).toInt(),
            )
        }

        if (dimChanged) {
            val primaryDisplay = getPrimaryDisplay()
            try {
                if (view.isAttachedToWindow || isAddedToWindowManager) {
                    getTargetWindowManager(primaryDisplay).updateViewLayout(
                        view,
                        buildLayoutParams(nextStyle.dimPercent, primaryDisplay),
                    )
                    windowManagerUpdateLayoutCountForTesting++
                }
            } catch (e: Exception) {
                Log.w("AppSwitcherOverlay", "Failed to update live overlay layout params: ${e.message}")
            }
        }

        if (appsChanged || scaleChanged) {
            populateApps()
            updateSelection()
            activeHolders.getOrNull(selectedIndex)?.rootView?.post {
                syncTooltipPosition(animate = false)
            }
        } else if (appNameChanged || countdownChanged) {
            val currentApp = currentApps.getOrNull(selectedIndex)
            val tooltip = tvDockTooltip
            val tooltipContainer = llDockTooltipContainer
            if ((nextStyle.showAppName || nextStyle.showCountdown) && currentApp != null && tooltip != null && tooltipContainer != null) {
                tooltip.visibility = if (nextStyle.showAppName) View.VISIBLE else View.GONE
                tooltip.text = currentApp.name
                tooltipContainer.visibility = View.VISIBLE
                tooltipContainer.alpha = 1.0f
                activeHolders.getOrNull(selectedIndex)?.rootView?.post {
                    syncTooltipPosition(animate = false)
                }
            } else {
                tooltipContainer?.visibility = View.GONE
            }
        }

        if (countdownChanged || (nextStyle.showCountdown && appNameChanged)) {
            if (nextStyle.showCountdown) {
                startCountdownAnimation(nextStyle.countdownDelaySec)
            } else {
                vDockCountdown?.animate()?.cancel()
                vDockCountdown?.visibility = View.GONE
            }
        }

        lastAppliedPreviewStyle = nextStyle
    }

    private fun createAndAddView() {
        val density = context.resources.displayMetrics.density
        val dimPercent = effectiveDimPercent()

        val view =
            overlayView ?: LayoutInflater.from(context).inflate(R.layout.layout_switcher_overlay, null).also {
                overlayView = it
                llDockTooltipContainer = it.findViewById(R.id.llDockTooltipContainer)
                tvDockTooltip = it.findViewById(R.id.tvDockTooltip)
                vDockCountdown = it.findViewById(R.id.vDockCountdown)
                hsvOverlay = it.findViewById(R.id.hsvOverlay)
                llApps = it.findViewById(R.id.llOverlayApps)

                hsvOverlay?.setOnScrollChangeListener { _, _, _, _, _ ->
                    if (effectiveShowAppName() || shouldShowCountdownBar()) {
                        syncTooltipPosition(animate = false)
                    }
                }

                it.addOnAttachStateChangeListener(
                    object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(attachedView: View) {}

                        override fun onViewDetachedFromWindow(detachedView: View) {
                            if (isVisible && !isDismissing) {
                                isVisible = false
                                isPreviewMode = false
                                activePreviewStyle = null
                                lastAppliedPreviewStyle = null
                                isAddedToWindowManager = false
                                attachedWindowManager = null
                                mainHandler.removeCallbacks(autoDismissRunnable)
                                mainHandler.removeCallbacks(previewDismissRunnable)
                            }
                        }
                    },
                )
            }

        applyOverlayMetrics(view)

        val primaryDisplay = getPrimaryDisplay()
        val params = buildLayoutParams(dimPercent, primaryDisplay)

        view.visibility = View.VISIBLE
        view.translationY = 48f * density
        view.alpha = 0f
        view.scaleX = 0.96f
        view.scaleY = 0.96f

        try {
            val targetWindowManager = getTargetWindowManager(primaryDisplay)

            if (isAddedToWindowManager || view.isAttachedToWindow) {
                targetWindowManager.updateViewLayout(view, params)
            } else {
                targetWindowManager.addView(view, params)
            }
            attachedWindowManager = targetWindowManager
            isAddedToWindowManager = true
            isVisible = true
            isDismissing = false
            dismissStartedAtMs = 0L
            isFirstTooltipPlacement = true
            needsFullSelectionSync = true

            view.animate().setListener(null)
            view
                .animate()
                .translationY(0f)
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()

            Log.d("AppSwitcherOverlay", "Dock overlay view added successfully with entrance animation")
        } catch (e: Exception) {
            Log.e("AppSwitcherOverlay", "Failed to add dock overlay view", e)
            isAddedToWindowManager = false
            attachedWindowManager = null
            isVisible = false
            isDismissing = false
            dismissStartedAtMs = 0L
        }
    }

    private fun getPrimaryDisplay(): Display? {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        // DISPLAY_CATEGORY_PRIMARY ("primary") available from API 33
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val displays = displayManager.getDisplays("primary")
            return displays.firstOrNull()
        }
        // Fallback: return default display
        return displayManager.getDisplay(Display.DEFAULT_DISPLAY)
    }

    private fun cancelActiveSpringsAndResetTargets(resetTransforms: Boolean = false) {
        for (i in activeHolders.indices) {
            val holder = activeHolders[i]
            holder.springs.cancel()
            if (resetTransforms) {
                val iconView = holder.flIconContainer
                if (iconView.scaleX != 1.0f) iconView.scaleX = 1.0f
                if (iconView.scaleY != 1.0f) iconView.scaleY = 1.0f
                if (iconView.translationX != 0f) iconView.translationX = 0f
                if (iconView.translationY != 0f) iconView.translationY = 0f
            }
            holder.resetTargetState()
        }
        lastSelectedIndex = NO_SELECTION
        needsFullSelectionSync = true
    }

    private fun acquireHolder(
        container: LinearLayout,
        inflater: LayoutInflater,
    ): DockItemHolder {
        val recycled = detachedHolders.removeLastOrNull()
        if (recycled != null) {
            return recycled
        }
        val itemView = inflater.inflate(R.layout.item_overlay_app, container, false)
        inflationCountForTesting++
        itemView.alpha = 1.0f

        val flIcon = itemView.findViewById<View>(R.id.flIconContainer)
        flIcon.alpha = 1.0f
        flIcon.outlineProvider = ICON_OUTLINE_PROVIDER
        flIcon.clipToOutline = true

        val ivIcon = itemView.findViewById<ImageView>(R.id.ivOverlayAppIcon)
        ivIcon.alpha = 1.0f

        val springs = IconSprings(flIcon)
        springAllocationCountForTesting++
        return DockItemHolder(
            rootView = itemView,
            flIconContainer = flIcon,
            ivOverlayAppIcon = ivIcon,
            springs = springs,
        )
    }

    @VisibleForTesting
    internal fun populateAppsForTesting(apps: List<AppInfo>) {
        currentApps = apps
        populateApps()
    }

    @VisibleForTesting
    internal fun updateSelectionForTesting(index: Int) {
        selectedIndex = index.coerceIn(0, (currentApps.size - 1).coerceAtLeast(0))
        updateSelection()
    }

    private fun populateApps() {
        val container = llApps ?: return
        populateAppsCallCountForTesting++

        val scalePercent = effectiveScalePercent()
        val scale = scalePercent / 100f
        val density = context.resources.displayMetrics.density
        val iconSize = (66f * density * scale).toInt()
        val padH = (12f * density * scale).toInt()
        val padV = (8f * density * scale).toInt()

        var listOrScaleChanged =
            scalePercent != lastPopulatedScalePercent ||
                activeHolders.size != currentApps.size

        // Shrink excess views only when the list shrinks
        while (activeHolders.size > currentApps.size) {
            val lastIdx = activeHolders.lastIndex
            val removed = activeHolders.removeAt(lastIdx)
            if (lastIdx < container.childCount && container.getChildAt(lastIdx) === removed.rootView) {
                container.removeViewAt(lastIdx)
            } else {
                container.removeView(removed.rootView)
            }
            removed.resetForPool()
            detachedHolders.addLast(removed)
            listOrScaleChanged = true
        }

        // Grow only by the delta when the list exceeds activeHolders size
        if (activeHolders.size < currentApps.size) {
            val inflater = LayoutInflater.from(context)
            while (activeHolders.size < currentApps.size) {
                val holder = acquireHolder(container, inflater)
                container.addView(holder.rootView)
                activeHolders.add(holder)
                listOrScaleChanged = true
            }
        }

        for (i in currentApps.indices) {
            val app = currentApps[i]
            val holder = activeHolders[i]
            val itemView = holder.rootView

            if (itemView.paddingLeft != padH ||
                itemView.paddingTop != padV ||
                itemView.paddingRight != padH ||
                itemView.paddingBottom != padV
            ) {
                itemView.setPadding(padH, padV, padH, padV)
            }

            val flIcon = holder.flIconContainer
            val flParams = flIcon.layoutParams
            if (flParams.width != iconSize || flParams.height != iconSize) {
                flParams.width = iconSize
                flParams.height = iconSize
                flIcon.layoutParams = flParams
            }
            flIcon.pivotX = iconSize / 2f
            flIcon.pivotY = iconSize * 0.95f

            val packageChanged = holder.packageName != app.packageName
            if (packageChanged) {
                holder.packageName = app.packageName
                itemView.tag = app.packageName
                listOrScaleChanged = true
            }

            val ivIcon = holder.ivOverlayAppIcon
            if (ivIcon.contentDescription != app.name) {
                ivIcon.contentDescription = app.name
            }
            if (packageChanged || ivIcon.drawable == null) {
                AppRepository.bindAppIcon(ivIcon, app)
            }
        }

        lastPopulatedScalePercent = scalePercent
        if (listOrScaleChanged || lastSelectedIndex == NO_SELECTION) {
            needsFullSelectionSync = true
        }
    }

    private fun applyMagnificationToHolder(
        index: Int,
        holder: DockItemHolder,
        density: Float,
        scale: Float,
    ) {
        onSelectionItemUpdatedForTesting?.invoke(index)
        val dist = kotlin.math.abs(index - selectedIndex)

        val targetScale: Float
        val targetLiftY: Float
        val targetElevation: Float
        val targetShiftX: Float
        val itemAlpha: Float

        when (dist) {
            0 -> {
                targetScale = 1.32f
                targetLiftY = -15f * density * scale
                targetElevation = 20f
                targetShiftX = 0f
                itemAlpha = 1.0f
            }
            1 -> {
                targetScale = 1.12f
                targetLiftY = -6f * density * scale
                targetElevation = 14f
                val dir = if (index > selectedIndex) 1f else -1f
                targetShiftX = dir * 6f * density * scale
                itemAlpha = 0.90f
            }
            2 -> {
                targetScale = 1.04f
                targetLiftY = -2f * density * scale
                targetElevation = 8f
                val dir = if (index > selectedIndex) 1f else -1f
                targetShiftX = dir * 2f * density * scale
                itemAlpha = 0.78f
            }
            else -> {
                targetScale = 1.0f
                targetLiftY = 0f
                targetElevation = 2f
                targetShiftX = 0f
                itemAlpha = 0.72f
            }
        }

        val view = holder.rootView
        if (holder.lastElevation != targetElevation) {
            view.elevation = targetElevation
            holder.lastElevation = targetElevation
        }
        if (view.alpha != 1.0f) {
            view.alpha = 1.0f
        }

        if (holder.lastItemAlpha != itemAlpha) {
            holder.ivOverlayAppIcon.alpha = itemAlpha
            holder.lastItemAlpha = itemAlpha
        }

        val iconView = holder.flIconContainer
        if (iconView.alpha != 1.0f) {
            iconView.alpha = 1.0f
        }

        if (holder.lastTargetScale != targetScale ||
            holder.lastTargetShiftX != targetShiftX ||
            holder.lastTargetLiftY != targetLiftY
        ) {
            holder.lastTargetScale = targetScale
            holder.lastTargetShiftX = targetShiftX
            holder.lastTargetLiftY = targetLiftY
            holder.springs.animateTo(targetScale, targetShiftX, targetLiftY)
        }
    }

    private fun updateSelection() {
        val currentApp = currentApps.getOrNull(selectedIndex)
        android.util.Log.i("AppSwitcherOverlay", "SELECTED: index=$selectedIndex name=${currentApp?.name} pkg=${currentApp?.packageName}")
        val tooltip = tvDockTooltip
        val tooltipContainer = llDockTooltipContainer
        val selectedHolder = activeHolders.getOrNull(selectedIndex)
        val selectedView = selectedHolder?.rootView
        val density = context.resources.displayMetrics.density
        val scalePercent = effectiveScalePercent()
        val scale = scalePercent / 100f
        val showAppName = effectiveShowAppName()
        val showCountdown = shouldShowCountdownBar()

        // Update floating dock tooltip text & position
        if ((showAppName || showCountdown) && currentApp != null && tooltip != null && tooltipContainer != null) {
            tooltip.visibility = if (showAppName) View.VISIBLE else View.GONE
            tooltip.text = currentApp.name
            tooltipContainer.visibility = View.VISIBLE
            tooltipContainer.alpha = 1.0f

            selectedView?.post {
                syncTooltipPosition(animate = !isFirstTooltipPlacement && !isPreviewMode)
                isFirstTooltipPlacement = false
            }
        } else {
            tooltipContainer?.visibility = View.GONE
        }

        // Animate dock items: fluid magnification bell-curve & lift effect
        if (activeHolders.isNotEmpty()) {
            val fullSync =
                needsFullSelectionSync ||
                    lastSelectedIndex !in activeHolders.indices ||
                    scalePercent != lastSelectionScalePercent

            if (fullSync) {
                for (i in activeHolders.indices) {
                    applyMagnificationToHolder(i, activeHolders[i], density, scale)
                }
            } else {
                val lastIdx = activeHolders.lastIndex
                val oldStart = (lastSelectedIndex - MAGNIFICATION_RADIUS).coerceIn(0, lastIdx)
                val oldEnd = (lastSelectedIndex + MAGNIFICATION_RADIUS).coerceIn(0, lastIdx)
                val newStart = (selectedIndex - MAGNIFICATION_RADIUS).coerceIn(0, lastIdx)
                val newEnd = (selectedIndex + MAGNIFICATION_RADIUS).coerceIn(0, lastIdx)

                if (oldEnd + 1 >= newStart && newEnd + 1 >= oldStart) {
                    val start = minOf(oldStart, newStart)
                    val end = maxOf(oldEnd, newEnd)
                    for (i in start..end) {
                        applyMagnificationToHolder(i, activeHolders[i], density, scale)
                    }
                } else {
                    for (i in oldStart..oldEnd) {
                        applyMagnificationToHolder(i, activeHolders[i], density, scale)
                    }
                    for (i in newStart..newEnd) {
                        applyMagnificationToHolder(i, activeHolders[i], density, scale)
                    }
                }
            }

            selectedView?.let { view ->
                hsvOverlay?.post {
                    val hsv = hsvOverlay ?: return@post
                    val scrollX = view.left - (hsv.width / 2) + (view.width / 2)
                    hsv.smoothScrollTo(scrollX.coerceAtLeast(0), 0)
                }
            }
        }

        lastSelectedIndex = selectedIndex
        lastSelectionScalePercent = scalePercent
        needsFullSelectionSync = false
    }

    private fun syncTooltipPosition(animate: Boolean) {
        val showAppName = effectiveShowAppName()
        val showCountdown = shouldShowCountdownBar()
        if (!showAppName && !showCountdown) return
        val container = llDockTooltipContainer ?: return
        val root = overlayView ?: return
        val selectedView = activeHolders.getOrNull(selectedIndex)?.rootView ?: return

        container.post {
            val itemLoc = IntArray(2)
            selectedView.getLocationInWindow(itemLoc)
            val rootLoc = IntArray(2)
            root.getLocationInWindow(rootLoc)

            val rootWidth =
                if (root.width > 0) {
                    root.width.toFloat()
                } else {
                    context.resources.displayMetrics.widthPixels
                        .toFloat()
                }
            val rootCenterX = rootWidth / 2f
            val itemCenterX = (itemLoc[0] - rootLoc[0]) + (selectedView.width / 2f)
            val targetTranslationX = itemCenterX - rootCenterX

            if (animate) {
                container
                    .animate()
                    .translationX(targetTranslationX)
                    .alpha(1f)
                    .setDuration(160)
                    .setInterpolator(DecelerateInterpolator())
                    .withLayer()
                    .start()
            } else {
                container.translationX = targetTranslationX
            }
        }
    }

    private fun startCountdownAnimation(delaySec: Int) {
        val countdownView = vDockCountdown ?: return
        countdownAnimationStartCountForTesting++
        val showAppName = effectiveShowAppName()
        val density = context.resources.displayMetrics.density

        countdownView.visibility = View.VISIBLE
        countdownView.animate()?.cancel()
        val lp = countdownView.layoutParams as? android.view.ViewGroup.MarginLayoutParams
        val targetWidth =
            if (showAppName) {
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            } else {
                (56f * density).toInt()
            }
        val targetTopMargin = if (showAppName) (5f * density).toInt() else 0
        if (lp != null && (lp.width != targetWidth || lp.topMargin != targetTopMargin)) {
            lp.width = targetWidth
            lp.topMargin = targetTopMargin
            countdownView.layoutParams = lp
        }
        countdownView.scaleX = 1f
        countdownView.post {
            if (countdownView.visibility != View.VISIBLE || !isVisible || isDismissing) return@post
            countdownView.pivotX = countdownView.width / 2f
            countdownView
                .animate()
                .scaleX(0f)
                .setDuration(delaySec * 1000L)
                .setInterpolator(android.view.animation.LinearInterpolator())
                .start()
        }
    }

    private fun resetAutoDismissTimer() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        val delaySec = ConfigManager.getSwitchDelaySeconds(context)
        val showCountdown = ConfigManager.isCountdownBarEnabled(context)

        if (delaySec > 0) {
            mainHandler.postDelayed(autoDismissRunnable, delaySec * 1000L)
            if (showCountdown) {
                startCountdownAnimation(delaySec)
            } else {
                vDockCountdown?.visibility = View.GONE
            }
        } else {
            vDockCountdown?.visibility = View.GONE
        }
    }

    private companion object {
        const val PREVIEW_AUTO_DISMISS_MS = 2500L
        const val DISMISS_DURATION_MS = 120L
        const val DISMISS_TIMEOUT_MS = 280L
        const val DISMISS_STUCK_GUARD_MS = 450L
        const val NO_SELECTION = -1
        const val MAGNIFICATION_RADIUS = 2
        const val TRANSFORM_REST_EPSILON = 0.001f

        val ICON_OUTLINE_PROVIDER: ViewOutlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(
                    view: View,
                    outline: Outline,
                ) {
                    val r = 0.22f * view.width
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
    }
}
