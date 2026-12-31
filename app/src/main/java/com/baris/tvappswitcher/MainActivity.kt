package com.baris.tvappswitcher

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Outline
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.baris.tvappswitcher.databinding.ActivityMainBinding
import com.baris.tvappswitcher.databinding.ViewSettingsRowActionBinding
import com.baris.tvappswitcher.databinding.ViewSettingsRowSliderBinding
import com.baris.tvappswitcher.databinding.ViewSettingsRowToggleBinding
import com.baris.tvappswitcher.dialogs.AdbSetupDialog
import com.baris.tvappswitcher.dialogs.AppSelectionDialog
import com.baris.tvappswitcher.dialogs.AppVisibilityDialog
import com.baris.tvappswitcher.dialogs.DelaySelectionDialog
import com.baris.tvappswitcher.dialogs.ExcludedAppsDialog
import com.baris.tvappswitcher.dialogs.KeyCaptureDialog
import com.baris.tvappswitcher.dialogs.KeyTesterDialog
import com.baris.tvappswitcher.dialogs.ReorderAppsDialog
import com.baris.tvappswitcher.dialogs.SortOrderDialog

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var waitingDialog: KeyCaptureDialog? = null
    private var testKeyDialog: AlertDialog? = null
    private var testDialogTextView: TextView? = null

    private var activeTab = 0
    private var isUpdatingUi = false
    internal var isServiceBoundProvider: () -> Boolean = { KeyInterceptorService.instance != null }
    private var lastRenderedPreviewSignature: List<Pair<String, String>>? = null
    private var lastInlineDockPreviewSignature: Pair<List<Pair<String, String>>, Int>? = null
    private var lastInlineDockPreviewScalePercent: Int? = null
    private var lastInlineDockPreviewTransparencyPercent: Int? = null

    private val sliderHandler = Handler(Looper.getMainLooper())
    private var pendingDockScalePercent: Int? = null
    private var pendingDockTransparencyPercent: Int? = null
    private var pendingDockBottomMarginDp: Int? = null
    private var pendingDockBackgroundDimPercent: Int? = null
    private var isPreviewFrameScheduled = false

    private val previewFrameCallback =
        Choreographer.FrameCallback {
            isPreviewFrameScheduled = false
            if (!isFinishing && !isDestroyed) {
                triggerDockPreview()
            }
        }

    private val pendingSliderFlushRunnable =
        Runnable {
            flushPendingSliderValues()
        }

    @VisibleForTesting
    internal var inlinePreviewRebuildCount: Int = 0
        private set

    @VisibleForTesting
    internal var dockPreviewDispatchCount: Int = 0
        private set

    @VisibleForTesting
    internal var inlineDockPreviewIconsRebuildCount: Int = 0
        private set

    private val appsLoadedListener: () -> Unit = {
        if (!isFinishing && !isDestroyed) {
            updateAppsPane()
            if (ConfigManager.getCustomMappings(this).isNotEmpty()) {
                updateShortcutsPane()
            }
            if (activeTab == TAB_SWITCHER_LOOK && binding.paneDockSizing.inlineDockPreviewCard.visibility == View.VISIBLE) {
                updateInlineDockPreview()
            }
        }
    }

    private val tabButtons: List<AppCompatButton>
        get() = listOf(
            binding.tabSwitching,
            binding.tabApps,
            binding.tabSwitcherLook,
            binding.tabShortcuts,
        )

    private val paneRoots: List<View>
        get() = listOf(
            binding.paneSwitching.root,
            binding.paneApps.root,
            binding.paneDockSizing.root,
            binding.paneShortcuts.root,
        )

    private val keyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "com.baris.tvappswitcher.KEY_CAPTURED") {
                val keyCode = intent.getIntExtra("keyCode", -1)
                val target = intent.getStringExtra("target") ?: ""

                if (target == "TEST") {
                    if (keyCode != -1) {
                        testDialogTextView?.text = getString(
                            R.string.dialog_test_key_detected,
                            ConfigManager.getKeyLabel(keyCode),
                            keyCode,
                        )
                    }
                    return
                }

                ConfigManager.setListening(this@MainActivity, false)
                waitingDialog?.dismiss()

                if (keyCode != -1) {
                    handleKeyCaptured(keyCode, target)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        AppRepository.init(this)
        AppRepository.addListener(appsLoadedListener)
        SoundCueHelper.init(this)

        initRows()
        setupListeners()
        setupTabRail()
        setupFocusEffects()
        wireSwitcherLookFocus()
        selectTab(savedInstanceState?.getInt(KEY_ACTIVE_TAB) ?: 0)
        updateUi()

        ConfigManager.setListening(this, false)
    }

    override fun onDestroy() {
        cancelPendingPreviewFrame()
        sliderHandler.removeCallbacks(pendingSliderFlushRunnable)
        AppRepository.removeListener(appsLoadedListener)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_ACTIVE_TAB, activeTab)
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ConfigManager.isListening(this)) {
            if (isStandardNavKey(event.keyCode)) {
                return super.dispatchKeyEvent(event)
            }

            if (event.action == KeyEvent.ACTION_DOWN) {
                val target = ConfigManager.getListeningTarget(this)
                if (target == "TEST") {
                    testDialogTextView?.text = getString(
                        R.string.dialog_test_key_detected,
                        ConfigManager.getKeyLabel(event.keyCode),
                        event.keyCode,
                    )
                    return true
                } else if (target.isNotEmpty()) {
                    ConfigManager.setListening(this, false)
                    waitingDialog?.dismiss()
                    handleKeyCaptured(event.keyCode, target)
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                return true
            }
        }

        if (event.action == KeyEvent.ACTION_DOWN && isInActivePane()) {
            // Up is the spine: it walks the pane and leaves through the top row
            val isTopRowItem =
                isOnFirstPaneItem() ||
                    currentFocus === binding.paneDockSizing.rowCountdown.root
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && isTopRowItem) {
                tabs(activeTab)?.requestFocus()
                return true
            }
            // Left only means "go back" for rows on the left edge without a value to adjust
            if (
                event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                !isOnHorizontalControl() &&
                currentFocus !== binding.paneDockSizing.rowCountdown.root
            ) {
                tabs(activeTab)?.requestFocus()
                return true
            }
        }

        return super.dispatchKeyEvent(event)
    }

    private fun initRows() {
        with(binding) {
            paneSwitching.rowNextKey.configure(R.drawable.ic_arrow_forward, R.string.label_switch_next)
            paneSwitching.rowPrevKey.configure(R.drawable.ic_arrow_back, R.string.label_switch_prev)
            paneSwitching.rowDelay.configure(R.drawable.ic_timer, R.string.label_countdown_delay)
            paneSwitching.rowSingleKey.configure(
                R.drawable.ic_remote,
                R.string.label_single_key_mode,
                R.string.single_key_subtitle,
            )
            paneSwitching.rowAudioCues.configure(
                R.drawable.ic_volume,
                R.string.label_audio_cues,
                R.string.audio_cues_subtitle,
            )

            paneApps.rowVisibleApps.configure(R.drawable.ic_apps_grid, R.string.label_visible_apps)
            paneApps.rowExcludedApps.configure(
                R.drawable.ic_block,
                R.string.label_excluded_apps,
                R.string.desc_excluded_apps,
            )
            paneApps.rowSortOrder.configure(R.drawable.ic_sort, R.string.label_app_sort_order)
            paneApps.rowCustomOrder.configure(
                R.drawable.ic_reorder,
                R.string.label_custom_order,
                R.string.desc_custom_order,
            )
            paneApps.rowCustomOrder.hideValue()

            paneDockSizing.rowAppName.configure(
                R.drawable.ic_text_badge,
                R.string.label_show_app_name,
                R.string.desc_show_app_name,
            )
            paneDockSizing.rowCountdown.configure(
                R.drawable.ic_bar_chart,
                R.string.label_show_countdown,
                R.string.desc_show_countdown,
            )
            paneDockSizing.rowDockSize.configure(R.drawable.ic_dock_size, R.string.label_dock_size)
            paneDockSizing.rowDockTransparency.configure(R.drawable.ic_layers, R.string.label_dock_transparency)
            paneDockSizing.rowDockMargin.configure(R.drawable.ic_ruler, R.string.label_dock_margin)
            paneDockSizing.rowDockDim.configure(R.drawable.ic_contrast, R.string.label_dock_dim)

            paneShortcuts.rowAddShortcut.configure(R.drawable.ic_bolt, R.string.btn_add_shortcut)
            paneShortcuts.rowAddShortcut.hideValue()
            paneShortcuts.rowTestKey.configure(R.drawable.ic_gamepad, R.string.btn_test_key)
            paneShortcuts.rowTestKey.hideValue()

            paneShortcuts.rvShortcuts.layoutManager = LinearLayoutManager(this@MainActivity)
        }
    }

    private fun setupListeners() {
        with(binding) {
            tvServiceStatus.setOnClickListener {
                showServiceStatusDialog()
            }

            tvServiceStatus.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (setupBanner.visibility == View.VISIBLE) {
                        btnEnableService.requestFocus()
                    } else {
                        tabs(activeTab)?.requestFocus()
                    }
                    true
                } else {
                    false
                }
            }

            btnEnableService.setOnClickListener {
                openAccessibilitySettings()
            }

            btnEnableService.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        tvServiceStatus.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        tabs(activeTab)?.requestFocus()
                        true
                    }
                    else -> false
                }
            }

            paneSwitching.rowNextKey.root.setOnClickListener {
                waitingDialog = KeyCaptureDialog(this@MainActivity, "NEXT", getString(R.string.dialog_title_next_key), { keyCode ->
                    ConfigManager.setNextKey(this@MainActivity, keyCode)
                    Toast.makeText(this@MainActivity, getString(R.string.key_next_set_toast, ConfigManager.getKeyLabel(keyCode)), Toast.LENGTH_SHORT).show()
                    updateUi()
                }) {}.also { it.show() }
            }

            paneSwitching.rowPrevKey.root.setOnClickListener {
                waitingDialog = KeyCaptureDialog(this@MainActivity, "PREV", getString(R.string.dialog_title_prev_key), { keyCode ->
                    ConfigManager.setPrevKey(this@MainActivity, keyCode)
                    Toast.makeText(this@MainActivity, getString(R.string.key_prev_set_toast, ConfigManager.getKeyLabel(keyCode)), Toast.LENGTH_SHORT).show()
                    updateUi()
                }) {}.also { it.show() }
            }

            paneSwitching.rowDelay.root.setOnClickListener {
                DelaySelectionDialog(this@MainActivity) { updateUi() }.show()
            }

            paneSwitching.rowSingleKey.rowSwitch.setOnCheckedChangeListener { _, isChecked ->
                ConfigManager.setSingleKeyMode(this@MainActivity, isChecked)
                updatePrevKeyAvailability(!isChecked)
            }
            paneSwitching.rowSingleKey.root.setOnClickListener {
                paneSwitching.rowSingleKey.rowSwitch.toggle()
            }

            paneSwitching.rowAudioCues.rowSwitch.setOnCheckedChangeListener { _, isChecked ->
                ConfigManager.setSoundEffectsEnabled(this@MainActivity, isChecked)
                if (isChecked) {
                    SoundCueHelper.playTick(this@MainActivity)
                }
            }
            paneSwitching.rowAudioCues.root.setOnClickListener {
                paneSwitching.rowAudioCues.rowSwitch.toggle()
            }

            paneApps.rowVisibleApps.root.setOnClickListener {
                AppVisibilityDialog(this@MainActivity) { updateUi() }.show()
            }

            paneApps.rowExcludedApps.root.setOnClickListener {
                ExcludedAppsDialog(this@MainActivity) { updateUi() }.show()
            }

            paneApps.rowSortOrder.root.setOnClickListener {
                SortOrderDialog(this@MainActivity, { updateUi() }, { ReorderAppsDialog(this@MainActivity) { updateUi() }.show() }).show()
            }

            paneApps.rowCustomOrder.root.setOnClickListener {
                ReorderAppsDialog(this@MainActivity) { updateUi() }.show()
            }

            paneDockSizing.rowDockSize.rowSeekBar.apply {
                max = 80
                keyProgressIncrement = 5
                setOnSeekBarChangeListener(
                    onProgress = { value, fromUser ->
                        val percent = (60 + value).coerceIn(60, 140)
                        binding.paneDockSizing.rowDockSize.rowValue.text = getDockSizeLabel(percent)
                        if (!isUpdatingUi) {
                            pendingDockScalePercent = percent
                            schedulePendingSliderFlush()
                            if (fromUser) {
                                scheduleCoalescedDockPreview()
                            }
                        }
                    },
                    onStopTracking = {
                        flushPendingSliderValues()
                    },
                )
            }

            paneDockSizing.rowDockTransparency.rowSeekBar.apply {
                max = 90
                keyProgressIncrement = 5
                setOnSeekBarChangeListener(
                    onProgress = { value, fromUser ->
                        val percent = value.coerceIn(0, 90)
                        binding.paneDockSizing.rowDockTransparency.rowValue.text = getDockTransparencyLabel(percent)
                        if (!isUpdatingUi) {
                            pendingDockTransparencyPercent = percent
                            schedulePendingSliderFlush()
                            if (fromUser) {
                                scheduleCoalescedDockPreview()
                            }
                        }
                    },
                    onStopTracking = {
                        flushPendingSliderValues()
                    },
                )
            }

            paneDockSizing.rowDockMargin.rowSeekBar.apply {
                max = 72
                keyProgressIncrement = 4
                setOnSeekBarChangeListener(
                    onProgress = { value, fromUser ->
                        val marginDp = value.coerceIn(0, 72)
                        binding.paneDockSizing.rowDockMargin.rowValue.text = getDockMarginLabel(marginDp)
                        if (!isUpdatingUi) {
                            pendingDockBottomMarginDp = marginDp
                            schedulePendingSliderFlush()
                            if (fromUser) {
                                scheduleCoalescedDockPreview()
                            }
                        }
                    },
                    onStopTracking = {
                        flushPendingSliderValues()
                    },
                )
            }

            paneDockSizing.rowDockDim.rowSeekBar.apply {
                max = 50
                keyProgressIncrement = 5
                setOnSeekBarChangeListener(
                    onProgress = { value, fromUser ->
                        val dimPercent = value.coerceIn(0, 80)
                        binding.paneDockSizing.rowDockDim.rowValue.text = getDockDimLabel(dimPercent)
                        if (!isUpdatingUi) {
                            pendingDockBackgroundDimPercent = dimPercent
                            schedulePendingSliderFlush()
                            if (fromUser) {
                                scheduleCoalescedDockPreview()
                            }
                        }
                    },
                    onStopTracking = {
                        flushPendingSliderValues()
                    },
                )
            }

            paneDockSizing.rowAppName.rowSwitch.setOnCheckedChangeListener { _, isChecked ->
                ConfigManager.setShowAppNameEnabled(this@MainActivity, isChecked)
                if (!isUpdatingUi) {
                    triggerDockPreview()
                }
            }
            paneDockSizing.rowAppName.root.setOnClickListener {
                paneDockSizing.rowAppName.rowSwitch.toggle()
            }

            paneDockSizing.rowCountdown.rowSwitch.setOnCheckedChangeListener { _, isChecked ->
                ConfigManager.setCountdownBarEnabled(this@MainActivity, isChecked)
                if (!isUpdatingUi) {
                    triggerDockPreview()
                }
            }
            paneDockSizing.rowCountdown.root.setOnClickListener {
                paneDockSizing.rowCountdown.rowSwitch.toggle()
            }

            paneShortcuts.rowAddShortcut.root.setOnClickListener {
                waitingDialog = KeyCaptureDialog(this@MainActivity, "CUSTOM", getString(R.string.dialog_title_custom_key), { keyCode ->
                    openAppPickerForShortcut(keyCode)
                }) {}.also { it.show() }
            }

            paneShortcuts.rowTestKey.root.setOnClickListener {
                testDialogTextView = KeyTesterDialog(this@MainActivity) {}
                    .also { it.show() }
                    .capturedKeyView
            }
        }
    }

    private fun setupTabRail() {
        val tabs = tabButtons

        tabs.forEachIndexed { index, button ->
            button.setOnClickListener { selectTab(index) }
            button.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    // Vertical rail: up/down walks the tabs
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        moveSelectionTo(index + 1)
                        true
                    }

                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (index == 0) {
                            if (binding.setupBanner.visibility == View.VISIBLE) {
                                binding.btnEnableService.requestFocus()
                            } else {
                                binding.tvServiceStatus.requestFocus()
                            }
                        } else {
                            moveSelectionTo(index - 1)
                        }
                        true
                    }

                    // Right leaves the rail and enters the active pane
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        focusFirstInPane()
                        true
                    }

                    else -> false
                }
            }
        }
    }

    private fun selectTab(index: Int) {
        activeTab = index.coerceIn(0, paneRoots.lastIndex)
        if (activeTab != TAB_SWITCHER_LOOK) {
            KeyInterceptorService.dismissLivePreview()
        }
        tabButtons.forEachIndexed { i, button -> button.isSelected = i == activeTab }
        paneRoots.forEachIndexed { i, pane ->
            pane.visibility = if (i == activeTab) View.VISIBLE else View.GONE
        }
        if (activeTab == TAB_SWITCHER_LOOK) {
            updateInlineDockPreviewVisibility()
        }
    }

    private fun moveSelectionTo(index: Int) {
        val target = ((index % tabButtons.size) + tabButtons.size) % tabButtons.size
        selectTab(target)
        tabs(target)?.requestFocus()
    }

    private fun tabs(index: Int): AppCompatButton? = tabButtons.getOrNull(index)

    private fun focusFirstInPane() {
        val first = paneRoots[activeTab].firstFocusableDescendant()
        if (first != null) {
            first.requestFocus()
        }
    }

    private fun isInActivePane(): Boolean {
        val focused = currentFocus ?: return false
        val pane = paneRoots[activeTab]
        return focused != pane && isDescendantOf(pane, focused)
    }

    /**
     * A focused slider owns DPAD_LEFT/RIGHT for its own value stepping, at any value.
     * Leaving the pane is done with DPAD_UP through the top of the pane instead.
     */
    private fun isOnHorizontalControl(): Boolean = currentFocus is SeekBar

    private fun isDescendantOf(
        ancestor: View,
        view: View,
    ): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun isOnFirstPaneItem(): Boolean {
        val focused = currentFocus ?: return false
        val first = paneRoots[activeTab].firstFocusableDescendant() ?: return false
        return focused === first
    }

    private fun View.firstFocusableDescendant(): View? {
        if (visibility != View.VISIBLE) return null
        if (isFocusable && isEnabled && isShown) return this
        if (this is ViewGroup) {
            for (i in 0 until childCount) {
                val found = getChildAt(i).firstFocusableDescendant()
                if (found != null) return found
            }
        }
        return null
    }

    private fun setupFocusEffects() {
        // Only chrome keeps the lift animation. Content rows deliberately do not:
        // their focus state is carried entirely by the card fill, so a focused row
        // never shifts or overlaps its neighbours.
        val chrome = mutableListOf<View>(binding.tvServiceStatus, binding.btnEnableService)
        chrome.addAll(tabButtons)

        for (view in chrome) {
            view.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.03f else 1.0f
                val transZ = if (hasFocus) 8f else 0f
                v.animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .translationZ(transZ)
                    .setDuration(140)
                    .withLayer()
                    .start()
            }
        }

        val seekBars = listOf(
            binding.paneDockSizing.rowDockSize.rowSeekBar,
            binding.paneDockSizing.rowDockTransparency.rowSeekBar,
            binding.paneDockSizing.rowDockMargin.rowSeekBar,
            binding.paneDockSizing.rowDockDim.rowSeekBar,
        )

        // The SeekBar owns focus on slider rows, so the card fill is swapped manually
        val sliderCards = listOf(
            binding.paneDockSizing.rowDockSize.root,
            binding.paneDockSizing.rowDockTransparency.root,
            binding.paneDockSizing.rowDockMargin.root,
            binding.paneDockSizing.rowDockDim.root,
        )

        seekBars.forEachIndexed { index, sb ->
            val card = sliderCards[index]
            sb.setOnFocusChangeListener { _, hasFocus ->
                card.isActivated = hasFocus
                card.setBackgroundResource(
                    if (hasFocus) R.drawable.bg_settings_row_focused else R.drawable.bg_settings_row,
                )
            }
        }
    }

    private fun wireSwitcherLookFocus() {
        with(binding.paneDockSizing) {
            val toggleAppName = rowAppName.root
            val toggleCountdown = rowCountdown.root
            val sbSize = rowDockSize.rowSeekBar
            val sbTrans = rowDockTransparency.rowSeekBar
            val sbMargin = rowDockMargin.rowSeekBar
            val sbDim = rowDockDim.rowSeekBar

            var lastFocusedToggle: View = toggleAppName
            toggleAppName.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) lastFocusedToggle = toggleAppName
            }
            toggleCountdown.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) lastFocusedToggle = toggleCountdown
            }

            toggleAppName.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (toggleCountdown.isEnabled) {
                            toggleCountdown.requestFocus()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        sbSize.requestFocus()
                        true
                    }
                    else -> false
                }
            }

            toggleCountdown.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        toggleAppName.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        sbSize.requestFocus()
                        true
                    }
                    else -> false
                }
            }

            configureSliderFocus(
                seekBar = sbSize,
                onUp = {
                    val target = if (lastFocusedToggle.isEnabled) lastFocusedToggle else toggleAppName
                    target.requestFocus()
                },
                onDown = { sbTrans.requestFocus() },
            )

            configureSliderFocus(
                seekBar = sbTrans,
                onUp = { sbSize.requestFocus() },
                onDown = { sbMargin.requestFocus() },
            )

            configureSliderFocus(
                seekBar = sbMargin,
                onUp = { sbTrans.requestFocus() },
                onDown = { sbDim.requestFocus() },
            )

            configureSliderFocus(
                seekBar = sbDim,
                onUp = { sbMargin.requestFocus() },
                onDown = {},
            )
        }
    }

    private fun configureSliderFocus(
        seekBar: SeekBar,
        onUp: () -> Unit,
        onDown: () -> Unit,
    ) {
        // Assign distinct IDs because each slider include shares R.id.rowSeekBar; otherwise
        // self-targeted horizontal focus locks would resolve to the first slider in the pane.
        val sliderId = View.generateViewId()
        seekBar.id = sliderId
        seekBar.nextFocusLeftId = sliderId
        seekBar.nextFocusRightId = sliderId
        seekBar.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    onUp()
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    onDown()
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> seekBar.progress <= 0
                KeyEvent.KEYCODE_DPAD_RIGHT -> seekBar.progress >= seekBar.max
                else -> false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateServiceStatus()
        updateUi()

        val filter = IntentFilter("com.baris.tvappswitcher.KEY_CAPTURED")
        ContextCompat.registerReceiver(
            this,
            keyReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        if (currentFocus == null || currentFocus?.isShown != true) {
            val initialFocusTarget: View? =
                if (!isServiceCurrentlyEnabled() && binding.setupBanner.visibility == View.VISIBLE) {
                    binding.btnEnableService
                } else {
                    tabs(activeTab)
                }
            initialFocusTarget?.post { initialFocusTarget.requestFocus() }
        }
    }

    override fun onPause() {
        super.onPause()
        flushPendingSliderValues()
        cancelPendingPreviewFrame()
        KeyInterceptorService.dismissLivePreview()
        try {
            unregisterReceiver(keyReceiver)
        } catch (e: Exception) {
        }
        ConfigManager.setListening(this, false)
        waitingDialog?.dismiss()
        testKeyDialog?.dismiss()
        testKeyDialog = null
        testDialogTextView = null
    }

    private fun getDockSizeLabel(percent: Int): String {
        val qualifier = when {
            percent < 80 -> getString(R.string.dock_size_small)
            percent < 95 -> getString(R.string.dock_size_compact)
            percent in 95..105 -> getString(R.string.dock_size_medium)
            percent in 106..120 -> getString(R.string.dock_size_large)
            else -> getString(R.string.dock_size_extra_large)
        }
        return getString(R.string.dock_size_fmt, percent, qualifier)
    }

    private fun getDockTransparencyLabel(percent: Int): String {
        val qualifier = when {
            percent == 0 -> getString(R.string.dock_trans_opaque)
            percent <= 25 -> getString(R.string.dock_trans_frosted)
            percent <= 50 -> getString(R.string.dock_trans_subtle)
            percent <= 75 -> getString(R.string.dock_trans_clear)
            else -> getString(R.string.dock_trans_ultra)
        }
        return getString(R.string.dock_trans_fmt, percent, qualifier)
    }

    private fun getDockMarginLabel(marginDp: Int): String {
        val qualifier = when {
            marginDp == 0 -> getString(R.string.dock_margin_flush)
            marginDp in 1..16 -> getString(R.string.dock_margin_low)
            marginDp in 17..32 -> getString(R.string.dock_margin_standard)
            marginDp in 33..48 -> getString(R.string.dock_margin_elevated)
            else -> getString(R.string.dock_margin_high)
        }
        return getString(R.string.dock_margin_fmt, marginDp, qualifier)
    }

    private fun getDockDimLabel(percent: Int): String {
        val qualifier = when {
            percent == 0 -> getString(R.string.dock_dim_none)
            percent <= 15 -> getString(R.string.dock_dim_subtle)
            percent <= 30 -> getString(R.string.dock_dim_medium)
            else -> getString(R.string.dock_dim_cinema)
        }
        return getString(R.string.dock_dim_fmt, percent, qualifier)
    }

    private fun getSortModeLabel(mode: ConfigManager.SortMode): String = when (mode) {
        ConfigManager.SortMode.NAME -> getString(R.string.sort_alphabetical)
        ConfigManager.SortMode.RECENCY -> getString(R.string.sort_recency)
        ConfigManager.SortMode.CUSTOM -> getString(R.string.sort_custom)
    }

    private fun updateUi() {
        updateSwitchingPane()
        updateAppsPane()
        updateDockSizingPane()
        updateShortcutsPane()
        updateServiceStatus()
    }

    private fun updateSwitchingPane() {
        with(binding.paneSwitching) {
            rowNextKey.rowValue.text = ConfigManager.getKeyLabel(ConfigManager.getNextKey(this@MainActivity))
            rowPrevKey.rowValue.text = ConfigManager.getKeyLabel(ConfigManager.getPrevKey(this@MainActivity))

            val delaySec = ConfigManager.getSwitchDelaySeconds(this@MainActivity)
            rowDelay.rowValue.text = ConfigManager.getSwitchDelayLabel(this@MainActivity, delaySec)

            val singleKey = ConfigManager.isSingleKeyMode(this@MainActivity)
            rowSingleKey.rowSwitch.setChecked(singleKey, false)
            updatePrevKeyAvailability(!singleKey)

            val soundEnabled = ConfigManager.isSoundEffectsEnabled(this@MainActivity)
            rowAudioCues.rowSwitch.setChecked(soundEnabled, false)
        }
    }

    private fun updatePrevKeyAvailability(enabled: Boolean) {
        with(binding.paneSwitching.rowPrevKey.root) {
            isEnabled = enabled
            isFocusable = enabled
            alpha = if (enabled) 1.0f else 0.4f
        }
    }

    private fun updateAppsPane() {
        with(binding.paneApps) {
            rowSortOrder.rowValue.text = getSortModeLabel(ConfigManager.getSortMode(this@MainActivity))

            val showCustomOrder = ConfigManager.getSortMode(this@MainActivity) == ConfigManager.SortMode.CUSTOM
            rowCustomOrder.root.visibility = if (showCustomOrder) View.VISIBLE else View.GONE

            val allApps = AppRepository.getCachedApps()
            val enabledFilter = ConfigManager.getEnabledPackages(this@MainActivity)
            val visibleCount = if (enabledFilter != null && enabledFilter.isNotEmpty()) {
                allApps.count { enabledFilter.contains(it.packageName) }
            } else {
                allApps.size
            }
            rowVisibleApps.rowValue.text = getString(R.string.visible_apps_count_fmt, visibleCount, allApps.size)

            val excludedPackages = ConfigManager.getExcludedKeyPackages(this@MainActivity)
            val excludedCount = allApps.count { excludedPackages.contains(it.packageName) }
            rowExcludedApps.rowValue.text =
                when (excludedCount) {
                    0 -> getString(R.string.excluded_apps_none)
                    1 -> getString(R.string.excluded_apps_count_one)
                    else -> getString(R.string.excluded_apps_count_fmt, excludedCount)
                }
            updateAppsInlinePreview()
        }
    }

    private fun updateAppsInlinePreview() {
        if (!AppRepository.hasCachedApps() && AppRepository.isScanInFlight()) {
            return
        }
        val apps = AppRepository.getCachedFilteredAndSortedApps(this)
        val signature = apps.map { it.packageName to it.name }
        if (signature == lastRenderedPreviewSignature) {
            return
        }
        lastRenderedPreviewSignature = signature
        inlinePreviewRebuildCount++

        val container = binding.paneApps.llAppsInlinePreview
        container.removeAllViews()
        if (apps.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = getString(R.string.no_apps_in_switcher)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                textSize = 14f
            }
            container.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        val iconSize = (52f * density).toInt()
        val tileWidth = (82f * density).toInt()
        val padEnd = (10f * density).toInt()

        apps.forEachIndexed { index, app ->
            val itemCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(tileWidth, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = padEnd
                }
            }

            val iconFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                setBackgroundResource(R.drawable.bg_dock_icon_plate)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, 0.22f * view.width)
                    }
                }
                clipToOutline = true
            }

            val ivIcon = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            iconFrame.addView(ivIcon)

            val tvLabel = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = (6f * density).toInt()
                }
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                text = "${index + 1}. ${app.name}"
            }

            itemCol.addView(iconFrame)
            itemCol.addView(tvLabel)
            container.addView(itemCol)
            AppRepository.bindAppIcon(ivIcon, app)
        }
    }

    private fun updateDockSizingPane() {
        isUpdatingUi = true
        try {
            with(binding.paneDockSizing) {
                val showAppName = ConfigManager.isShowAppNameEnabled(this@MainActivity)
                rowAppName.rowSwitch.setChecked(showAppName, false)

                val countdownEnabled = ConfigManager.isCountdownBarEnabled(this@MainActivity)
                rowCountdown.rowSwitch.setChecked(countdownEnabled, false)
                updateCountdownRowState(ConfigManager.getSwitchDelaySeconds(this@MainActivity) > 0)

                val dockScale = effectiveDockScalePercent()
                rowDockSize.rowSeekBar.progress = dockScale - 60
                rowDockSize.rowValue.text = getDockSizeLabel(dockScale)

                val dockTrans = effectiveDockTransparencyPercent()
                rowDockTransparency.rowSeekBar.progress = dockTrans
                rowDockTransparency.rowValue.text = getDockTransparencyLabel(dockTrans)

                val dockMargin = effectiveDockBottomMarginDp()
                rowDockMargin.rowSeekBar.progress = dockMargin
                rowDockMargin.rowValue.text = getDockMarginLabel(dockMargin)

                val dockDim = effectiveDockBackgroundDimPercent()
                rowDockDim.rowSeekBar.progress = dockDim
                rowDockDim.rowValue.text = getDockDimLabel(dockDim)
            }
        } finally {
            isUpdatingUi = false
        }
        updateInlineDockPreviewVisibility()
    }

    private fun effectiveDockScalePercent(): Int = pendingDockScalePercent ?: ConfigManager.getDockScalePercent(this)

    private fun effectiveDockTransparencyPercent(): Int = pendingDockTransparencyPercent ?: ConfigManager.getDockTransparencyPercent(this)

    private fun effectiveDockBottomMarginDp(): Int = pendingDockBottomMarginDp ?: ConfigManager.getDockBottomMarginDp(this)

    private fun effectiveDockBackgroundDimPercent(): Int = pendingDockBackgroundDimPercent ?: ConfigManager.getDockBackgroundDimPercent(this)

    private fun currentDockPreviewStyle(): ConfigManager.DockPreviewStyle = ConfigManager.DockPreviewStyle(
        scalePercent = effectiveDockScalePercent(),
        transparencyPercent = effectiveDockTransparencyPercent(),
        bottomMarginDp = effectiveDockBottomMarginDp(),
        dimPercent = effectiveDockBackgroundDimPercent(),
        showAppName = ConfigManager.isShowAppNameEnabled(this),
        countdownEnabled = ConfigManager.isCountdownBarEnabled(this),
        switchDelaySeconds = ConfigManager.getSwitchDelaySeconds(this),
    )

    private fun scheduleCoalescedDockPreview() {
        if (!isPreviewFrameScheduled) {
            isPreviewFrameScheduled = true
            Choreographer.getInstance().postFrameCallback(previewFrameCallback)
        }
    }

    private fun cancelPendingPreviewFrame() {
        if (isPreviewFrameScheduled) {
            isPreviewFrameScheduled = false
            Choreographer.getInstance().removeFrameCallback(previewFrameCallback)
        }
    }

    private fun schedulePendingSliderFlush() {
        sliderHandler.removeCallbacks(pendingSliderFlushRunnable)
        sliderHandler.postDelayed(pendingSliderFlushRunnable, SLIDER_IDLE_FLUSH_DELAY_MS)
    }

    internal fun flushPendingSliderValues() {
        sliderHandler.removeCallbacks(pendingSliderFlushRunnable)
        val scale = pendingDockScalePercent
        val trans = pendingDockTransparencyPercent
        val margin = pendingDockBottomMarginDp
        val dim = pendingDockBackgroundDimPercent
        if (scale == null && trans == null && margin == null && dim == null) return

        pendingDockScalePercent = null
        pendingDockTransparencyPercent = null
        pendingDockBottomMarginDp = null
        pendingDockBackgroundDimPercent = null
        ConfigManager.setDockStyle(
            context = this,
            scalePercent = scale,
            transparencyPercent = trans,
            bottomMarginDp = margin,
            dimPercent = dim,
        )
    }

    private fun triggerDockPreview() {
        dockPreviewDispatchCount++
        if (KeyInterceptorService.instance != null) {
            binding.paneDockSizing.inlineDockPreviewCard.visibility = View.GONE
            KeyInterceptorService.triggerLivePreview(this, currentDockPreviewStyle())
        } else {
            updateInlineDockPreview()
        }
    }

    private fun updateInlineDockPreviewVisibility() {
        if (KeyInterceptorService.instance == null) {
            if (activeTab == TAB_SWITCHER_LOOK) {
                updateInlineDockPreview()
            }
        } else {
            binding.paneDockSizing.inlineDockPreviewCard.visibility = View.GONE
        }
    }

    private fun updateInlineDockPreview() {
        val density = resources.displayMetrics.density
        val scalePercent = effectiveDockScalePercent()
        val transparencyPercent = effectiveDockTransparencyPercent()
        val scaleFactor = (scalePercent / 100f).coerceIn(0.6f, 1.4f)
        val marginDp = effectiveDockBottomMarginDp()
        val dimPercent = effectiveDockBackgroundDimPercent()
        val showAppName = ConfigManager.isShowAppNameEnabled(this)
        val showCountdown = ConfigManager.isCountdownBarEnabled(this)

        with(binding.paneDockSizing) {
            inlineDockPreviewCard.visibility = View.VISIBLE

            // Dim layer inside preview stage
            vInlinePreviewDim.alpha = (dimPercent / 100f).coerceIn(0f, 0.8f)

            // Bottom margin scaled proportionally for the inline preview stage
            val dockParams = llInlinePreviewDockContainer.layoutParams as? ViewGroup.MarginLayoutParams
            val targetBottomMargin = (marginDp * 0.35f * density).toInt()
            if (dockParams != null && dockParams.bottomMargin != targetBottomMargin) {
                dockParams.bottomMargin = targetBottomMargin
                llInlinePreviewDockContainer.layoutParams = dockParams
            }

            // Tooltip (app name + countdown bar)
            val apps = AppRepository.getCachedFilteredAndSortedApps(this@MainActivity)
            val previewApps = apps.take(5)
            val selectedIndex = if (previewApps.isNotEmpty()) previewApps.size / 2 else 1
            tvInlinePreviewAppName.text =
                previewApps.getOrNull(selectedIndex)?.name ?: getString(R.string.inline_preview_sample_app)
            tvInlinePreviewAppName.visibility = if (showAppName) View.VISIBLE else View.GONE
            vInlinePreviewCountdown.visibility = if (showCountdown) View.VISIBLE else View.GONE
            llInlinePreviewTooltip.visibility = if (showAppName || showCountdown) View.VISIBLE else View.GONE

            // Scale & LiquidDockView glass transparency
            flInlinePreviewDockPill.scaleX = scaleFactor
            flInlinePreviewDockPill.scaleY = scaleFactor
            if (scalePercent != lastInlineDockPreviewScalePercent ||
                transparencyPercent != lastInlineDockPreviewTransparencyPercent
            ) {
                lastInlineDockPreviewScalePercent = scalePercent
                lastInlineDockPreviewTransparencyPercent = transparencyPercent
                flInlinePreviewDockPill.refreshCustomization(
                    scalePercent = scalePercent,
                    transparencyPercent = transparencyPercent,
                )
                flInlinePreviewDockPill.invalidate()
            }

            // Populate compact icon row only when preview apps or selected index changed
            val signature = previewApps.map { it.packageName to it.name } to selectedIndex
            if (signature != lastInlineDockPreviewSignature || llInlinePreviewIcons.childCount == 0) {
                lastInlineDockPreviewSignature = signature
                populateInlinePreviewIcons(previewApps, selectedIndex, density)
            }
        }
    }

    private fun populateInlinePreviewIcons(
        previewApps: List<AppInfo>,
        selectedIndex: Int,
        density: Float,
    ) {
        inlineDockPreviewIconsRebuildCount++
        val container = binding.paneDockSizing.llInlinePreviewIcons
        container.removeAllViews()

        val count = if (previewApps.isNotEmpty()) previewApps.size else 3
        val baseSize = (22f * density).toInt()
        val selectedSize = (28f * density).toInt()
        val spacing = (6f * density).toInt()

        for (i in 0 until count) {
            val isSelected = i == selectedIndex
            val size = if (isSelected) selectedSize else baseSize
            val iconFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    if (i > 0) marginStart = spacing
                }
                setBackgroundResource(R.drawable.bg_dock_icon_plate)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, 0.22f * view.width)
                    }
                }
                clipToOutline = true
            }

            val ivIcon = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
                val app = previewApps.getOrNull(i)
                if (app != null) {
                    AppRepository.bindAppIcon(this, app)
                } else {
                    setImageResource(R.drawable.ic_launcher)
                }
            }
            iconFrame.addView(ivIcon)
            container.addView(iconFrame)
        }
    }

    private fun updateCountdownRowState(hasAutoDelay: Boolean) {
        with(binding.paneDockSizing.rowCountdown.root) {
            isEnabled = hasAutoDelay
            isFocusable = hasAutoDelay
            alpha = if (hasAutoDelay) 1.0f else 0.4f
        }
    }

    private fun updateShortcutsPane() {
        with(binding.paneShortcuts) {
            val mappings = ConfigManager.getCustomMappings(this@MainActivity)
            if (mappings.isEmpty()) {
                tvNoShortcutsHint.visibility = View.VISIBLE
                rvShortcuts.visibility = View.GONE
            } else {
                tvNoShortcutsHint.visibility = View.GONE
                rvShortcuts.visibility = View.VISIBLE
                rvShortcuts.adapter = MappingAdapter(this@MainActivity, mappings) { keyCode ->
                    showRemoveShortcutDialog(keyCode)
                }
            }
        }
    }

    private fun showRemoveShortcutDialog(keyCode: Int) {
        val dialog = AlertDialog.Builder(this@MainActivity)
            .setTitle(R.string.dialog_remove_shortcut_title)
            .setMessage(getString(R.string.dialog_remove_shortcut_msg, ConfigManager.getKeyLabel(keyCode)))
            .setPositiveButton(R.string.delete) { _, _ ->
                ConfigManager.removeCustomMapping(this@MainActivity, keyCode)
                updateShortcutsPane()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()

        // AlertDialog leaves focus on the dialog window rather than a button here,
        // which makes it unusable with a D-pad, so target CANCEL explicitly.
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }

    private fun isServiceCurrentlyEnabled(): Boolean {
        // The service being listed in enabled_accessibility_services is not enough: when the
        // master accessibility switch is off the entry survives but nothing is bound, so no key
        // events are intercepted. Both conditions must hold for switching to actually work.
        if (Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
            return false
        }

        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false

        // Entries are stored in either flattened ("pkg/.Class") or fully qualified form,
        // so compare normalised ComponentNames rather than matching substrings.
        val expected = ComponentName(this, KeyInterceptorService::class.java)
        return enabledServices.split(':').any { entry ->
            ComponentName.unflattenFromString(entry.trim()) == expected
        }
    }

    internal fun isIgnoringBatteryOptimizations(): Boolean {
        val powerManager = getSystemService(PowerManager::class.java)
        return powerManager?.isIgnoringBatteryOptimizations(packageName) ?: false
    }

    internal fun getServiceHealthState(): ServiceHealthState = resolveServiceHealthState(
        isEnabledInSettings = isServiceCurrentlyEnabled(),
        isServiceBound = isServiceBoundProvider(),
        isBatteryOptimizationIgnored = isIgnoringBatteryOptimizations(),
    )

    internal fun updateServiceStatus() {
        val healthState = getServiceHealthState()
        val labelRes: Int
        val labelColorRes: Int
        val dotDrawableRes: Int

        when (healthState) {
            ServiceHealthState.ACTIVE -> {
                labelRes = R.string.service_status_active
                labelColorRes = R.color.text_primary
                dotDrawableRes = R.drawable.bg_status_dot_on
            }
            ServiceHealthState.ACTIVE_BATTERY_RESTRICTED -> {
                labelRes = R.string.service_status_battery_restricted
                labelColorRes = R.color.status_warning
                dotDrawableRes = R.drawable.bg_status_dot_warning
            }
            ServiceHealthState.ENABLED_UNBOUND -> {
                labelRes = R.string.service_status_unbound
                labelColorRes = R.color.status_warning
                dotDrawableRes = R.drawable.bg_status_dot_warning
            }
            ServiceHealthState.INACTIVE -> {
                labelRes = R.string.service_status_inactive
                labelColorRes = R.color.text_secondary
                dotDrawableRes = R.drawable.bg_status_dot_off
            }
        }

        with(binding) {
            tvServiceStatusLabel.setText(labelRes)
            tvServiceStatusLabel.setTextColor(
                ContextCompat.getColorStateList(this@MainActivity, labelColorRes),
            )
            serviceStatusDot.setBackgroundResource(dotDrawableRes)
            val isEnabled = healthState != ServiceHealthState.INACTIVE
            val wasBannerVisible = setupBanner.visibility == View.VISIBLE
            val bannerHadFocus = btnEnableService.hasFocus() || currentFocus === btnEnableService
            setupBanner.visibility = if (isEnabled) View.GONE else View.VISIBLE
            if (isEnabled && (bannerHadFocus || (wasBannerVisible && currentFocus == null))) {
                tabs(activeTab)?.let { tab ->
                    tab.requestFocus()
                    tab.post { tab.requestFocus() }
                }
            }
        }
        updateInlineDockPreviewVisibility()
    }

    private fun batteryStatusLabel(isExempt: Boolean): String = getString(
        if (isExempt) R.string.service_battery_exempt else R.string.service_battery_restricted,
    )

    private fun focusDialogPositiveButton(dialog: AlertDialog) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.let { button ->
            button.requestFocus()
            button.post { button.requestFocus() }
        }
    }

    private fun showServiceStatusDialog() {
        val healthState = getServiceHealthState()
        val isBatteryExempt = isIgnoringBatteryOptimizations()
        val batteryLabel = batteryStatusLabel(isBatteryExempt)

        when (healthState) {
            ServiceHealthState.ACTIVE -> {
                val message = getString(
                    R.string.service_active_message,
                    getString(R.string.service_binding_active),
                    batteryLabel,
                )
                val dialog = AlertDialog.Builder(this)
                    .setTitle(R.string.service_active_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.open_settings) { _, _ ->
                        launchTvSettings()
                    }
                    .setNeutralButton(R.string.btn_show_adb_command) { _, _ ->
                        AdbSetupDialog(this) {}.show()
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()

                dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                focusDialogPositiveButton(dialog)
            }
            ServiceHealthState.ACTIVE_BATTERY_RESTRICTED -> {
                val message = getString(
                    R.string.service_battery_restricted_message,
                    getString(R.string.service_binding_active),
                    batteryLabel,
                )
                val dialog = AlertDialog.Builder(this)
                    .setTitle(R.string.service_battery_restricted_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.open_battery_settings) { _, _ ->
                        launchBatteryOptimizationSettings()
                    }
                    .setNeutralButton(R.string.btn_show_adb_command) { _, _ ->
                        AdbSetupDialog(this) {}.show()
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()

                dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                focusDialogPositiveButton(dialog)
            }
            ServiceHealthState.ENABLED_UNBOUND -> {
                val message = getString(
                    R.string.service_unbound_message,
                    getString(R.string.service_binding_unbound),
                    batteryLabel,
                )
                val builder = AlertDialog.Builder(this)
                    .setTitle(R.string.service_unbound_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.open_settings) { _, _ ->
                        launchTvSettings()
                    }
                    .setNegativeButton(R.string.close, null)

                if (!isBatteryExempt) {
                    builder.setNeutralButton(R.string.open_battery_settings) { _, _ ->
                        launchBatteryOptimizationSettings()
                    }
                } else {
                    builder.setNeutralButton(R.string.btn_show_adb_command) { _, _ ->
                        AdbSetupDialog(this) {}.show()
                    }
                }

                val dialog = builder.show()
                dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                focusDialogPositiveButton(dialog)
            }
            ServiceHealthState.INACTIVE -> {
                openAccessibilitySettings()
            }
        }
    }

    private fun handleKeyCaptured(keyCode: Int, target: String) {
        when (target) {
            "NEXT" -> {
                ConfigManager.setNextKey(this, keyCode)
                Toast.makeText(this, getString(R.string.key_next_set_toast, ConfigManager.getKeyLabel(keyCode)), Toast.LENGTH_SHORT).show()
                updateUi()
            }
            "PREV" -> {
                ConfigManager.setPrevKey(this, keyCode)
                Toast.makeText(this, getString(R.string.key_prev_set_toast, ConfigManager.getKeyLabel(keyCode)), Toast.LENGTH_SHORT).show()
                updateUi()
            }
            "CUSTOM" -> openAppPickerForShortcut(keyCode)
        }
    }

    private fun openAppPickerForShortcut(keyCode: Int) {
        AppSelectionDialog(
            this,
            { chosen ->
                val label =
                    when (chosen) {
                        is ShortcutTarget.Action -> getString(chosen.action.labelRes)
                        is ShortcutTarget.App -> chosen.app.name
                    }
                ConfigManager.saveCustomMapping(this, keyCode, chosen.targetId)
                Toast.makeText(this, getString(R.string.key_mapped_toast, ConfigManager.getKeyLabel(keyCode), label), Toast.LENGTH_SHORT).show()
                updateUi()
            },
            {},
        ).show()
    }

    private fun openAccessibilitySettings() {
        if (tryEnableServiceProgrammatically()) {
            Toast.makeText(this, getString(R.string.accessibility_service_enabled_toast), Toast.LENGTH_SHORT).show()
            updateServiceStatus()
            return
        }

        showEnableServiceDialog()
    }

    internal fun showEnableServiceDialog(): AlertDialog {
        val message = getString(
            R.string.dialog_enable_service_msg,
            getString(R.string.service_binding_inactive),
            batteryStatusLabel(isIgnoringBatteryOptimizations()),
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.dialog_enable_service_title)
            .setMessage(message)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                launchTvSettings()
            }
            .setNeutralButton(R.string.btn_show_adb_command) { _, _ ->
                AdbSetupDialog(this) {}.show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()

        dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.let { button ->
            button.requestFocus()
            button.post { button.requestFocus() }
        }
        return dialog
    }

    private fun tryEnableServiceProgrammatically(): Boolean = try {
        val targetComponent = ComponentName(this, KeyInterceptorService::class.java)
        val currentServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
        val newServices = AdbSetupDialog.mergeEnabledAccessibilityServices(currentServices, targetComponent)

        val setServices = Settings.Secure.putString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            newServices,
        )
        val setEnabled = Settings.Secure.putInt(
            contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            1,
        )
        setServices && setEnabled
    } catch (e: Exception) {
        false
    }

    internal fun launchBatteryOptimizationSettings(
        startActivityFn: (Intent) -> Unit = { startActivity(it) },
    ): Boolean {
        val intentsToTry = listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ),
        )

        for (intent in intentsToTry) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivityFn(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Some Android TV firmwares omit battery or app-details intents; try next fallback.
            } catch (_: SecurityException) {
                // Fall through to the next settings entry point.
            }
        }

        launchTvSettings(startActivityFn)
        return false
    }

    internal fun buildTvSettingsIntents(): List<Intent> = listOf(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
        Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.MainSettings"),
        Intent(Settings.ACTION_SETTINGS),
        Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.device.apps.AppsActivity"),
    )

    internal fun launchTvSettings(
        startActivityFn: (Intent) -> Unit = { startActivity(it) },
    ) {
        val intentsToTry = buildTvSettingsIntents()

        for (intent in intentsToTry) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivityFn(intent)
                return
            } catch (e: Exception) {
            }
        }
        Toast.makeText(this, getString(R.string.open_accessibility_manual_toast), Toast.LENGTH_LONG).show()
    }

    private fun ViewSettingsRowActionBinding.configure(
        icon: Int,
        title: Int,
    ) {
        rowIcon.setImageResource(icon)
        rowTitle.setText(title)
    }

    private fun ViewSettingsRowActionBinding.configure(
        icon: Int,
        title: Int,
        subtitle: Int,
    ) {
        configure(icon, title)
        rowSubtitle.setText(subtitle)
        rowSubtitle.visibility = View.VISIBLE
    }

    private fun ViewSettingsRowActionBinding.hideValue() {
        rowValue.visibility = View.GONE
    }

    private fun ViewSettingsRowToggleBinding.configure(
        icon: Int,
        title: Int,
        subtitle: Int,
    ) {
        rowIcon.setImageResource(icon)
        rowTitle.setText(title)
        rowSubtitle.setText(subtitle)
        rowSubtitle.visibility = View.VISIBLE
        rowSwitch.isFocusable = false
    }

    private fun ViewSettingsRowSliderBinding.configure(
        icon: Int,
        title: Int,
    ) {
        rowIcon.setImageResource(icon)
        rowTitle.setText(title)
    }

    internal enum class ServiceHealthState {
        ACTIVE,
        ACTIVE_BATTERY_RESTRICTED,
        ENABLED_UNBOUND,
        INACTIVE,
    }

    companion object {
        private const val KEY_ACTIVE_TAB = "active_tab"
        private const val TAB_SWITCHER_LOOK = 2
        internal const val SLIDER_IDLE_FLUSH_DELAY_MS = 150L

        internal fun resolveServiceHealthState(
            isEnabledInSettings: Boolean,
            isServiceBound: Boolean,
            isBatteryOptimizationIgnored: Boolean,
        ): ServiceHealthState = when {
            !isEnabledInSettings -> ServiceHealthState.INACTIVE
            !isServiceBound -> ServiceHealthState.ENABLED_UNBOUND
            !isBatteryOptimizationIgnored -> ServiceHealthState.ACTIVE_BATTERY_RESTRICTED
            else -> ServiceHealthState.ACTIVE
        }
    }
}

private fun SeekBar.setOnSeekBarChangeListener(
    onProgress: (Int, Boolean) -> Unit,
    onStopTracking: () -> Unit = {},
) {
    setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(
                seekBar: SeekBar?,
                progress: Int,
                fromUser: Boolean,
            ) {
                onProgress(progress, fromUser)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                onStopTracking()
            }
        },
    )
}
