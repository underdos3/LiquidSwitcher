package com.baris.tvappswitcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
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
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

class AppSwitcherOverlay(
    private val context: Context,
) {
    private class IconSprings(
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

        fun animateTo(
            targetScale: Float,
            targetX: Float,
            targetY: Float,
        ) {
            scaleX.animateToFinalPosition(targetScale)
            scaleY.animateToFinalPosition(targetScale)
            transX.animateToFinalPosition(targetX)
            transY.animateToFinalPosition(targetY)
        }

        fun cancel() {
            scaleX.cancel()
            scaleY.cancel()
            transX.cancel()
            transY.cancel()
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
    private val itemViews = mutableListOf<View>()
    private val iconSprings = mutableListOf<IconSprings>()
    private var isFirstTooltipPlacement = true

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
    fun showOrUpdatePreview(apps: List<AppInfo>) {
        if (apps.isEmpty()) return

        mainHandler.post {
            mainHandler.removeCallbacks(autoDismissRunnable)
            mainHandler.removeCallbacks(previewDismissRunnable)
            isPreviewMode = true
            currentApps = apps

            if (!isVisible || isDismissing || (!isAddedToWindowManager && overlayView?.isAttachedToWindow != true)) {
                selectedIndex = (apps.size / 2).coerceIn(0, apps.size - 1)
                cancelPendingDismiss()
                createAndAddView()
                populateApps()
                updateSelection()
                hideEmptyState()
            } else {
                overlayView?.let { applyLiveStyleUpdates(it) }
            }

            if (ConfigManager.isCountdownBarEnabled(context)) {
                val previewSec = ConfigManager.getSwitchDelaySeconds(context).takeIf { it > 0 } ?: 2
                startCountdownAnimation(previewSec)
            } else {
                vDockCountdown?.animate()?.cancel()
                vDockCountdown?.visibility = View.GONE
            }

            mainHandler.postDelayed(previewDismissRunnable, PREVIEW_AUTO_DISMISS_MS)
        }
    }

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
        dismissStartedAtMs = 0L
        isFirstTooltipPlacement = true
        iconSprings.forEach { it.cancel() }
    }

    private fun showEmptyState() {
        mainHandler.post {
            mainHandler.removeCallbacks(previewDismissRunnable)
            isPreviewMode = false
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
        iconSprings.forEach { it.cancel() }
        iconSprings.clear()
        itemViews.clear()
        overlayView = null
        llApps = null
        hsvOverlay = null
        tvDockTooltip = null
        llDockTooltipContainer = null
        vDockCountdown = null
        isVisible = false
        isDismissing = false
        isPreviewMode = false
        dismissStartedAtMs = 0L
    }

    private fun dismissInternal(onComplete: (() -> Unit)? = null) {
        mainHandler.removeCallbacks(autoDismissRunnable)
        mainHandler.removeCallbacks(previewDismissRunnable)
        vDockCountdown?.animate()?.cancel()
        vDockCountdown?.visibility = View.GONE
        llDockTooltipContainer?.animate()?.cancel()
        iconSprings.forEach { it.cancel() }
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
        dismissStartedAtMs = 0L
        isFirstTooltipPlacement = true
        onComplete?.invoke()
    }

    private fun shouldShowCountdownBar(): Boolean = ConfigManager.isCountdownBarEnabled(context) &&
        (isPreviewMode || ConfigManager.getSwitchDelaySeconds(context) > 0)

    private fun applyOverlayMetrics(view: View) {
        val density = context.resources.displayMetrics.density
        val scale = ConfigManager.getDockScalePercent(context) / 100f
        val bottomMarginDp = ConfigManager.getDockBottomMarginDp(context)

        val flDockPill = view.findViewById<LiquidDockView>(R.id.flDockPill)
        flDockPill?.refreshCustomization()

        val cornerPad = (24f * density * scale).toInt()
        hsvOverlay?.setPadding(cornerPad, 0, cornerPad, 0)

        flDockPill?.setPadding(
            (26f * density * scale).toInt(),
            (12f * density * scale).toInt(),
            (26f * density * scale).toInt(),
            (12f * density * scale).toInt(),
        )

        val showAppName = ConfigManager.isShowAppNameEnabled(context)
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

    @Suppress("DEPRECATION")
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

        @Suppress("InlinedApi")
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

    private fun applyLiveStyleUpdates(view: View) {
        applyOverlayMetrics(view)
        val dimPercent = ConfigManager.getDockBackgroundDimPercent(context)
        val primaryDisplay = getPrimaryDisplay()
        try {
            if (view.isAttachedToWindow) {
                getTargetWindowManager(primaryDisplay).updateViewLayout(
                    view,
                    buildLayoutParams(dimPercent, primaryDisplay),
                )
            }
        } catch (e: Exception) {
            Log.w("AppSwitcherOverlay", "Failed to update live overlay layout params: ${e.message}")
        }
        populateApps()
        updateSelection()
        itemViews.getOrNull(selectedIndex)?.post {
            syncTooltipPosition(animate = false)
        }
    }

    private fun createAndAddView() {
        val density = context.resources.displayMetrics.density
        val dimPercent = ConfigManager.getDockBackgroundDimPercent(context)

        val view =
            overlayView ?: LayoutInflater.from(context).inflate(R.layout.layout_switcher_overlay, null).also {
                overlayView = it
                llDockTooltipContainer = it.findViewById(R.id.llDockTooltipContainer)
                tvDockTooltip = it.findViewById(R.id.tvDockTooltip)
                vDockCountdown = it.findViewById(R.id.vDockCountdown)
                hsvOverlay = it.findViewById(R.id.hsvOverlay)
                llApps = it.findViewById(R.id.llOverlayApps)

                hsvOverlay?.setOnScrollChangeListener { _, _, _, _, _ ->
                    if (ConfigManager.isShowAppNameEnabled(context) || shouldShowCountdownBar()) {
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

    private fun populateApps() {
        val container = llApps ?: return

        val scale = ConfigManager.getDockScalePercent(context) / 100f
        val density = context.resources.displayMetrics.density
        val iconSize = (66f * density * scale).toInt()
        val padH = (12f * density * scale).toInt()
        val padV = (8f * density * scale).toInt()

        val canReuse =
            itemViews.size == currentApps.size &&
                container.childCount == itemViews.size &&
                currentApps.indices.all { i ->
                    (itemViews[i].tag as? String) == currentApps[i].packageName
                }

        if (canReuse) {
            for (i in currentApps.indices) {
                val itemView = itemViews[i]
                itemView.setPadding(padH, padV, padH, padV)
                val flIcon = itemView.findViewById<View>(R.id.flIconContainer)
                val flParams = flIcon.layoutParams
                if (flParams.width != iconSize || flParams.height != iconSize) {
                    flParams.width = iconSize
                    flParams.height = iconSize
                    flIcon.layoutParams = flParams
                }
                flIcon.pivotX = iconSize / 2f
                flIcon.pivotY = iconSize * 0.95f
                val ivIcon = itemView.findViewById<ImageView>(R.id.ivOverlayAppIcon)
                AppRepository.bindAppIcon(ivIcon, currentApps[i])
            }
            return
        }

        container.removeAllViews()
        itemViews.clear()
        iconSprings.forEach { it.cancel() }
        iconSprings.clear()

        val inflater = LayoutInflater.from(context)
        for (i in currentApps.indices) {
            val app = currentApps[i]
            val itemView = inflater.inflate(R.layout.item_overlay_app, container, false)
            itemView.tag = app.packageName
            itemView.setPadding(padH, padV, padH, padV)
            itemView.alpha = 1.0f

            val flIcon = itemView.findViewById<View>(R.id.flIconContainer)
            val flParams = flIcon.layoutParams
            flParams.width = iconSize
            flParams.height = iconSize
            flIcon.layoutParams = flParams
            flIcon.alpha = 1.0f
            flIcon.outlineProvider =
                object : android.view.ViewOutlineProvider() {
                    override fun getOutline(
                        view: View,
                        outline: android.graphics.Outline,
                    ) {
                        val r = 0.22f * view.width
                        outline.setRoundRect(0, 0, view.width, view.height, r)
                    }
                }
            flIcon.clipToOutline = true

            flIcon.post {
                flIcon.pivotX = flIcon.width / 2f
                flIcon.pivotY = flIcon.height * 0.95f
            }

            val ivIcon = itemView.findViewById<ImageView>(R.id.ivOverlayAppIcon)
            ivIcon.contentDescription = app.name
            ivIcon.alpha = 1.0f

            container.addView(itemView)
            itemViews.add(itemView)
            iconSprings.add(IconSprings(flIcon))

            AppRepository.bindAppIcon(ivIcon, app)
        }
    }

    private fun updateSelection() {
        val currentApp = currentApps.getOrNull(selectedIndex)
        android.util.Log.i("AppSwitcherOverlay", "SELECTED: index=$selectedIndex name=${currentApp?.name} pkg=${currentApp?.packageName}")
        val tooltip = tvDockTooltip
        val tooltipContainer = llDockTooltipContainer
        val selectedView = itemViews.getOrNull(selectedIndex)
        val density = context.resources.displayMetrics.density
        val scale = ConfigManager.getDockScalePercent(context) / 100f
        val showAppName = ConfigManager.isShowAppNameEnabled(context)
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
        for (i in itemViews.indices) {
            val view = itemViews[i]
            val dist = kotlin.math.abs(i - selectedIndex)
            val flIcon = view.findViewById<View>(R.id.flIconContainer)
            val ivIcon = view.findViewById<ImageView>(R.id.ivOverlayAppIcon)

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
                    val dir = if (i > selectedIndex) 1f else -1f
                    targetShiftX = dir * 6f * density * scale
                    itemAlpha = 0.90f
                }
                2 -> {
                    targetScale = 1.04f
                    targetLiftY = -2f * density * scale
                    targetElevation = 8f
                    val dir = if (i > selectedIndex) 1f else -1f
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

            view.elevation = targetElevation
            view.alpha = 1.0f

            ivIcon?.alpha = itemAlpha

            flIcon?.let { iconView ->
                iconView.alpha = 1.0f
                iconView.setBackgroundResource(R.drawable.bg_dock_icon_plate)

                val lpWidth = iconView.layoutParams?.width?.takeIf { it > 0 } ?: iconView.width
                val lpHeight = iconView.layoutParams?.height?.takeIf { it > 0 } ?: iconView.height
                if (lpWidth > 0 && lpHeight > 0) {
                    iconView.pivotX = lpWidth / 2f
                    iconView.pivotY = lpHeight * 0.95f
                }

                iconSprings.getOrNull(i)?.animateTo(targetScale, targetShiftX, targetLiftY)
            }

            if (dist == 0) {
                hsvOverlay?.post {
                    val hsv = hsvOverlay ?: return@post
                    val scrollX = view.left - (hsv.width / 2) + (view.width / 2)
                    hsv.smoothScrollTo(scrollX.coerceAtLeast(0), 0)
                }
            }
        }
    }

    private fun syncTooltipPosition(animate: Boolean) {
        val showAppName = ConfigManager.isShowAppNameEnabled(context)
        val showCountdown = shouldShowCountdownBar()
        if (!showAppName && !showCountdown) return
        val container = llDockTooltipContainer ?: return
        val root = overlayView ?: return
        val selectedView = itemViews.getOrNull(selectedIndex) ?: return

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
        val showAppName = ConfigManager.isShowAppNameEnabled(context)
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
    }
}
