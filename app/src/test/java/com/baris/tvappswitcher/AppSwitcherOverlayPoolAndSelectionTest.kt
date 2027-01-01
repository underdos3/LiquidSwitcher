package com.baris.tvappswitcher

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSwitcherOverlayPoolAndSelectionTest {
    private lateinit var context: Context
    private lateinit var overlay: AppSwitcherOverlay

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(R.style.Theme_TVAppSwitcher)
        ConfigManager.clearCacheForTesting()
        ConfigManager
            .getPrefs(context)
            .edit()
            .clear()
            .putInt("switch_delay_seconds", 0)
            .putInt("dock_scale_percent", 100)
            .commit()
        overlay = AppSwitcherOverlay(context)
    }

    @After
    fun tearDown() {
        overlay.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun makeApps(count: Int): List<AppInfo> = (0 until count).map { i ->
        AppInfo(
            name = "App $i",
            packageName = "com.example.tv.app$i",
            icon = ColorDrawable(Color.rgb((i * 37) % 255, (i * 73) % 255, (i * 113) % 255)),
        )
    }

    private fun getAppsContainer(): LinearLayout {
        val field = AppSwitcherOverlay::class.java.getDeclaredField("llApps")
        field.isAccessible = true
        return checkNotNull(field.get(overlay) as? LinearLayout)
    }

    private fun getOverlayView(): View {
        val field = AppSwitcherOverlay::class.java.getDeclaredField("overlayView")
        field.isAccessible = true
        return checkNotNull(field.get(overlay) as? View)
    }

    private fun assertMagnificationMatchesReference(
        selectedIndex: Int,
        scalePercent: Int = ConfigManager.getDockScalePercent(context),
    ) {
        val density = context.resources.displayMetrics.density
        val scale = scalePercent / 100f
        val holders = overlay.activeHolders
        for (i in holders.indices) {
            val holder = holders[i]
            val dist = abs(i - selectedIndex)
            val expectedScale: Float
            val expectedLiftY: Float
            val expectedElevation: Float
            val expectedShiftX: Float
            val expectedAlpha: Float
            when (dist) {
                0 -> {
                    expectedScale = 1.32f
                    expectedLiftY = -15f * density * scale
                    expectedElevation = 20f
                    expectedShiftX = 0f
                    expectedAlpha = 1.0f
                }
                1 -> {
                    expectedScale = 1.12f
                    expectedLiftY = -6f * density * scale
                    expectedElevation = 14f
                    val dir = if (i > selectedIndex) 1f else -1f
                    expectedShiftX = dir * 6f * density * scale
                    expectedAlpha = 0.90f
                }
                2 -> {
                    expectedScale = 1.04f
                    expectedLiftY = -2f * density * scale
                    expectedElevation = 8f
                    val dir = if (i > selectedIndex) 1f else -1f
                    expectedShiftX = dir * 2f * density * scale
                    expectedAlpha = 0.78f
                }
                else -> {
                    expectedScale = 1.0f
                    expectedLiftY = 0f
                    expectedElevation = 2f
                    expectedShiftX = 0f
                    expectedAlpha = 0.72f
                }
            }
            assertEquals("elevation mismatch at index $i", expectedElevation, holder.rootView.elevation, 0.001f)
            assertEquals("alpha mismatch at index $i", expectedAlpha, holder.ivOverlayAppIcon.alpha, 0.001f)
            assertEquals("root alpha mismatch at index $i", 1.0f, holder.rootView.alpha, 0.001f)
            assertEquals("flIcon alpha mismatch at index $i", 1.0f, holder.flIconContainer.alpha, 0.001f)
            assertEquals("spring targetScale mismatch at index $i", expectedScale, holder.springs.lastTargetScale, 0.001f)
            assertEquals("spring targetX mismatch at index $i", expectedShiftX, holder.springs.lastTargetX, 0.001f)
            assertEquals("spring targetY mismatch at index $i", expectedLiftY, holder.springs.lastTargetY, 0.001f)
        }
    }

    @Test
    fun recencyReorderReusesAllHoldersAndSpringsWithZeroReinflations() {
        val apps = makeApps(25)
        overlay.show(apps, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(25, overlay.inflationCountForTesting)
        assertEquals(25, overlay.springAllocationCountForTesting)
        assertEquals(25, overlay.activeHolders.size)

        val initialRootViews = overlay.activeHolders.map { it.rootView }
        val initialSprings = overlay.activeHolders.map { it.springs }
        val sharedOutlineProvider = overlay.activeHolders.first().flIconContainer.outlineProvider
        assertNotNull(sharedOutlineProvider)

        val density = context.resources.displayMetrics.density
        val expectedIconSize = (66f * density).toInt()
        overlay.activeHolders.forEach { holder ->
            assertSame(sharedOutlineProvider, holder.flIconContainer.outlineProvider)
            assertEquals(expectedIconSize / 2f, holder.flIconContainer.pivotX, 0.001f)
            assertEquals(expectedIconSize * 0.95f, holder.flIconContainer.pivotY, 0.001f)
        }

        // Simulate recency reorder: move last app to front and rotate remaining items
        val reordered = listOf(apps.last()) + apps.dropLast(1)
        overlay.show(reordered, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(25, overlay.inflationCountForTesting)
        assertEquals(25, overlay.springAllocationCountForTesting)
        assertEquals(25, getAppsContainer().childCount)

        for (i in reordered.indices) {
            val holder = overlay.activeHolders[i]
            assertSame("rootView should be reused at index $i", initialRootViews[i], holder.rootView)
            assertSame("IconSprings should be reused at index $i", initialSprings[i], holder.springs)
            assertEquals(reordered[i].packageName, holder.packageName)
            assertEquals(reordered[i].packageName, holder.rootView.tag)
            assertEquals(reordered[i].name, holder.ivOverlayAppIcon.contentDescription)
        }
        assertMagnificationMatchesReference(selectedIndex = 0)
    }

    @Test
    fun growAndShrinkOnlyInflatesOrRemovesDeltaViews() {
        val apps10 = makeApps(10)
        overlay.show(apps10, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(10, overlay.inflationCountForTesting)
        assertEquals(10, overlay.springAllocationCountForTesting)
        assertEquals(10, getAppsContainer().childCount)
        val firstTenViews = overlay.activeHolders.map { it.rootView }

        // Grow 10 -> 14: only 4 delta inflations
        val apps14 = makeApps(14)
        overlay.show(apps14, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(14, overlay.inflationCountForTesting)
        assertEquals(14, overlay.springAllocationCountForTesting)
        assertEquals(14, getAppsContainer().childCount)
        for (i in 0 until 10) {
            assertSame(firstTenViews[i], overlay.activeHolders[i].rootView)
        }
        val holdersToBeDetached = overlay.activeHolders.subList(8, 14).toList()

        // Shrink 14 -> 8: 0 inflations, 6 views detached and reset cleanly
        val apps8 = makeApps(8)
        overlay.show(apps8, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(14, overlay.inflationCountForTesting)
        assertEquals(14, overlay.springAllocationCountForTesting)
        assertEquals(8, getAppsContainer().childCount)
        holdersToBeDetached.forEach { detached ->
            assertTrue("Detached holder springs should be cancelled", detached.springs.cancelCallCount > 0)
            assertNull(detached.packageName)
            assertEquals(1.0f, detached.flIconContainer.scaleX, 0.001f)
            assertEquals(1.0f, detached.flIconContainer.scaleY, 0.001f)
            assertEquals(0f, detached.flIconContainer.translationX, 0.001f)
            assertEquals(0f, detached.flIconContainer.translationY, 0.001f)
        }

        // Grow back 8 -> 12: reuses 4 detached pooled holders with 0 new inflations
        val apps12 = makeApps(12)
        overlay.show(apps12, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(14, overlay.inflationCountForTesting)
        assertEquals(14, overlay.springAllocationCountForTesting)
        assertEquals(12, getAppsContainer().childCount)

        // Grow 12 -> 16: reuses remaining 2 detached holders + inflates only 2 new holders
        val apps16 = makeApps(16)
        overlay.show(apps16, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(16, overlay.inflationCountForTesting)
        assertEquals(16, overlay.springAllocationCountForTesting)
        assertEquals(16, getAppsContainer().childCount)
        assertMagnificationMatchesReference(selectedIndex = 0)
    }

    @Test
    fun nextPrevAndWrapAroundUpdateOnlyBoundedDirtyWindowWithZeroBackgroundReloads() {
        val apps = makeApps(25)
        val updatedIndices = mutableListOf<Int>()
        overlay.onSelectionItemUpdatedForTesting = { idx -> updatedIndices.add(idx) }

        overlay.show(apps, 5) {}
        shadowOf(Looper.getMainLooper()).idle()

        // Initial population triggers full sync across all 25 items
        assertEquals((0 until 25).toList(), updatedIndices)
        assertMagnificationMatchesReference(selectedIndex = 5)

        val backgroundsBefore = overlay.activeHolders.map { it.flIconContainer.background }
        backgroundsBefore.forEach { assertNotNull("flIconContainer should keep static XML background", it) }

        // Adjacent step: 5 -> 6 updates only [3..8] (6 items)
        updatedIndices.clear()
        val animateCountsBeforeNext = overlay.activeHolders.map { it.springs.animateCallCount }
        overlay.next()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals((3..8).toList(), updatedIndices)
        assertTrue(updatedIndices.size <= 6)
        for (i in apps.indices) {
            assertSame("Background should not be reloaded at index $i", backgroundsBefore[i], overlay.activeHolders[i].flIconContainer.background)
            val delta = overlay.activeHolders[i].springs.animateCallCount - animateCountsBeforeNext[i]
            if (i in 3..8) {
                assertEquals("Expected 1 spring update at dirty index $i", 1, delta)
            } else {
                assertEquals("Expected 0 spring updates outside dirty window at index $i", 0, delta)
            }
        }
        assertMagnificationMatchesReference(selectedIndex = 6)

        // Adjacent step back: 6 -> 5 updates only [3..8] (6 items)
        updatedIndices.clear()
        overlay.prev()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals((3..8).toList(), updatedIndices)
        assertTrue(updatedIndices.size <= 6)
        assertMagnificationMatchesReference(selectedIndex = 5)

        // Jump to index 15 while visible with identical list: updates union of [3..7] and [13..17] (10 items)
        updatedIndices.clear()
        overlay.show(apps, 15) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(3, 4, 5, 6, 7, 13, 14, 15, 16, 17), updatedIndices)
        assertTrue(updatedIndices.size <= 10)
        assertMagnificationMatchesReference(selectedIndex = 15)

        // Wrap-around: move to 0 then prev() -> 24 updates union of [0..2] and [22..24] (6 items)
        overlay.show(apps, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        updatedIndices.clear()
        overlay.prev()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(0, 1, 2, 22, 23, 24), updatedIndices)
        assertTrue(updatedIndices.size <= 10)
        assertMagnificationMatchesReference(selectedIndex = 24)

        // Wrap-around forward: 24 -> 0 updates union of [22..24] and [0..2] (6 items)
        updatedIndices.clear()
        overlay.next()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(setOf(0, 1, 2, 22, 23, 24), updatedIndices.toSet())
        assertTrue(updatedIndices.size <= 10)
        assertMagnificationMatchesReference(selectedIndex = 0)
    }

    @Test
    fun livePreviewScaleChangeResizesPooledHoldersInPlaceWithoutReinflation() {
        val apps = makeApps(25)
        overlay.showOrUpdatePreview(apps)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(25, overlay.inflationCountForTesting)
        val initialViews = overlay.activeHolders.map { it.rootView }

        ConfigManager.setDockScalePercent(context, 125)
        overlay.showOrUpdatePreview(apps)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(25, overlay.inflationCountForTesting)
        assertEquals(25, overlay.springAllocationCountForTesting)

        val density = context.resources.displayMetrics.density
        val expectedIconSize = (66f * density * 1.25f).toInt()
        for (i in apps.indices) {
            val holder = overlay.activeHolders[i]
            assertSame(initialViews[i], holder.rootView)
            assertEquals(expectedIconSize, holder.flIconContainer.layoutParams.width)
            assertEquals(expectedIconSize, holder.flIconContainer.layoutParams.height)
            assertEquals(expectedIconSize / 2f, holder.flIconContainer.pivotX, 0.001f)
            assertEquals(expectedIconSize * 0.95f, holder.flIconContainer.pivotY, 0.001f)
        }
        assertMagnificationMatchesReference(selectedIndex = 12, scalePercent = 125)
    }

    @Test
    fun destroyAndReShowResetsPoolAndSelectionStateCleanly() {
        val apps = makeApps(10)
        overlay.show(apps, 3) {}
        shadowOf(Looper.getMainLooper()).idle()

        val firstSprings = overlay.activeHolders.map { it.springs }
        overlay.destroy()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlay.activeHolders.isEmpty())
        firstSprings.forEach { assertTrue(it.cancelCallCount > 0) }

        overlay.show(apps, 2) {}
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(10, overlay.activeHolders.size)
        assertMagnificationMatchesReference(selectedIndex = 2)
    }

    @Test
    fun benchmarkPopulateAppsReorderBeforeAndAfter25Apps() {
        val apps = makeApps(25)
        val reordered = listOf(apps.last()) + apps.dropLast(1)
        val density = context.resources.displayMetrics.density
        val iconSize = (66f * density).toInt()
        val padH = (12f * density).toInt()
        val padV = (8f * density).toInt()

        // Baseline helper reproducing pre-change populateApps teardown + full reinflation
        val baselineContainer = LinearLayout(context)
        val inflater = LayoutInflater.from(context)
        val baselineViews = mutableListOf<View>()
        val baselineSprings = mutableListOf<AppSwitcherOverlay.IconSprings>()
        fun runBaselinePopulate(list: List<AppInfo>) {
            baselineContainer.removeAllViews()
            baselineViews.clear()
            baselineSprings.forEach { it.cancel() }
            baselineSprings.clear()
            for (i in list.indices) {
                val app = list[i]
                val itemView = inflater.inflate(R.layout.item_overlay_app, baselineContainer, false)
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
                    object : ViewOutlineProvider() {
                        override fun getOutline(
                            view: View,
                            outline: Outline,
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
                baselineContainer.addView(itemView)
                baselineViews.add(itemView)
                baselineSprings.add(AppSwitcherOverlay.IconSprings(flIcon))
                AppRepository.bindAppIcon(ivIcon, app)
            }
        }

        // Prime pooled overlay
        overlay.show(apps, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        // Warmup
        repeat(5) { iter ->
            val list = if (iter % 2 == 0) reordered else apps
            runBaselinePopulate(list)
            overlay.populateAppsForTesting(list)
        }
        shadowOf(Looper.getMainLooper()).idle()

        val iterations = 40
        val beforeNs =
            measureNanoTime {
                repeat(iterations) { iter ->
                    runBaselinePopulate(if (iter % 2 == 0) reordered else apps)
                }
            }
        val inflationsBefore = overlay.inflationCountForTesting
        val afterNs =
            measureNanoTime {
                repeat(iterations) { iter ->
                    overlay.populateAppsForTesting(if (iter % 2 == 0) reordered else apps)
                }
            }

        assertEquals("Pooled reorder must perform 0 inflations", inflationsBefore, overlay.inflationCountForTesting)
        println(
            "populateApps reorder (25 apps x $iterations iters): " +
                "before=${beforeNs / 1_000_000.0}ms, after=${afterNs / 1_000_000.0}ms " +
                "(${String.format("%.1f", beforeNs.toDouble() / afterNs.coerceAtLeast(1L))}x faster)",
        )
        assertTrue(
            "Expected pooled populateApps ($afterNs ns) to be faster than full reinflation ($beforeNs ns)",
            afterNs < beforeNs,
        )
    }

    @Test
    fun benchmarkUpdateSelectionStepBeforeAndAfter25Apps() {
        val apps = makeApps(25)
        overlay.show(apps, 0) {}
        shadowOf(Looper.getMainLooper()).idle()

        val root = getOverlayView()
        val tooltip = root.findViewById<android.widget.TextView>(R.id.tvDockTooltip)
        val tooltipContainer = root.findViewById<LinearLayout>(R.id.llDockTooltipContainer)
        val hsvOverlay = root.findViewById<android.widget.HorizontalScrollView>(R.id.hsvOverlay)
        val baselineViews = overlay.activeHolders.map { it.rootView }
        val baselineSprings = overlay.activeHolders.map { it.springs }

        // Baseline helper reproducing the exact pre-change updateSelection() body
        fun runBaselineSelectionStep(selectedIndex: Int) {
            val currentApp = apps.getOrNull(selectedIndex)
            android.util.Log.i("AppSwitcherOverlay", "SELECTED: index=$selectedIndex name=${currentApp?.name} pkg=${currentApp?.packageName}")
            val selectedView = baselineViews.getOrNull(selectedIndex)
            val density = context.resources.displayMetrics.density
            val scale = ConfigManager.getDockScalePercent(context) / 100f
            val showAppName = ConfigManager.isShowAppNameEnabled(context)
            val showCountdown = ConfigManager.isCountdownBarEnabled(context) && ConfigManager.getSwitchDelaySeconds(context) > 0
            if ((showAppName || showCountdown) && currentApp != null) {
                tooltip.visibility = if (showAppName) View.VISIBLE else View.GONE
                tooltip.text = currentApp.name
                tooltipContainer.visibility = View.VISIBLE
                tooltipContainer.alpha = 1.0f
                selectedView?.post {}
            } else {
                tooltipContainer.visibility = View.GONE
            }
            for (i in baselineViews.indices) {
                val view = baselineViews[i]
                val dist = abs(i - selectedIndex)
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
                ivIcon.alpha = itemAlpha
                flIcon.alpha = 1.0f
                flIcon.setBackgroundResource(R.drawable.bg_dock_icon_plate)
                val lpWidth = flIcon.layoutParams?.width?.takeIf { it > 0 } ?: flIcon.width
                val lpHeight = flIcon.layoutParams?.height?.takeIf { it > 0 } ?: flIcon.height
                if (lpWidth > 0 && lpHeight > 0) {
                    flIcon.pivotX = lpWidth / 2f
                    flIcon.pivotY = lpHeight * 0.95f
                }
                baselineSprings[i].animateTo(targetScale, targetShiftX, targetLiftY)
                if (dist == 0) {
                    hsvOverlay.post {
                        val scrollX = view.left - (hsvOverlay.width / 2) + (view.width / 2)
                        hsvOverlay.smoothScrollTo(scrollX.coerceAtLeast(0), 0)
                    }
                }
            }
        }

        // Warmup
        repeat(25) { step ->
            runBaselineSelectionStep(step % 25)
            overlay.updateSelectionForTesting(step % 25)
        }
        shadowOf(Looper.getMainLooper()).idle()

        val steps = 200
        val beforeNs =
            measureNanoTime {
                repeat(steps) { step ->
                    runBaselineSelectionStep(step % 25)
                }
            }
        val afterNs =
            measureNanoTime {
                repeat(steps) { step ->
                    overlay.updateSelectionForTesting(step % 25)
                }
            }
        shadowOf(Looper.getMainLooper()).idle()

        println(
            "updateSelection step (25 apps x $steps steps): " +
                "before=${beforeNs / 1_000_000.0}ms, after=${afterNs / 1_000_000.0}ms " +
                "(${String.format("%.1f", beforeNs.toDouble() / afterNs.coerceAtLeast(1L))}x faster)",
        )
        assertTrue(
            "Expected bounded updateSelection ($afterNs ns) to be faster than O(N) loop ($beforeNs ns)",
            afterNs < beforeNs,
        )
    }

    @Test
    fun iconSpringsSkipsRestingPropertiesAndAnimatesRunningOrDisplacedProperties() {
        val view = View(context)
        val springs = AppSwitcherOverlay.IconSprings(view)

        // Already at rest (1f, 1f, 0f, 0f) -> 0 springs started, targets still recorded.
        springs.animateTo(1.0f, 0f, 0f)
        assertEquals(1, springs.animateCallCount)
        assertEquals(0, springs.springStartCount)
        assertEquals(1.0f, springs.lastTargetScale, 0.001f)
        assertEquals(0f, springs.lastTargetX, 0.001f)
        assertEquals(0f, springs.lastTargetY, 0.001f)

        // Center icon profile: scaleX, scaleY, transY differ; transX is still 0f -> 3 starts.
        springs.animateTo(1.32f, 0f, -15f)
        assertEquals(2, springs.animateCallCount)
        assertEquals(3, springs.springStartCount)
        assertEquals(1.32f, springs.lastTargetScale, 0.001f)
        assertEquals(0f, springs.lastTargetX, 0.001f)
        assertEquals(-15f, springs.lastTargetY, 0.001f)

        // While those 3 springs are running, retargeting to rest must still invoke them (3 starts).
        springs.animateTo(1.0f, 0f, 0f)
        assertEquals(3, springs.animateCallCount)
        assertEquals(6, springs.springStartCount)

        // After cancel, only displaced properties start springs.
        springs.cancel()
        view.scaleX = 1.12f
        view.scaleY = 1.0f
        view.translationX = 6f
        view.translationY = 0f
        springs.animateTo(1.0f, 0f, 0f)
        assertEquals(4, springs.animateCallCount)
        assertEquals(8, springs.springStartCount)
    }

    @Test
    fun openAndReopenWith50AppsStartAtMost19Springs() {
        val apps = makeApps(50)
        overlay.show(apps, 25) {}
        shadowOf(Looper.getMainLooper()).idle()

        val initialTotalStarts = overlay.activeHolders.sumOf { it.springs.springStartCount }
        assertTrue(
            "Expected at most 19 spring starts on initial 50-app open, got $initialTotalStarts",
            initialTotalStarts <= 19,
        )
        assertEquals("Center icon should start 3 springs (scaleX, scaleY, transY)", 3, overlay.activeHolders[25].springs.springStartCount)
        for (i in apps.indices) {
            val starts = overlay.activeHolders[i].springs.springStartCount
            when (abs(i - 25)) {
                0 -> assertEquals(3, starts)
                1, 2 -> assertEquals(4, starts)
                else -> assertEquals("Resting icon at index $i must not start springs", 0, starts)
            }
        }
        assertMagnificationMatchesReference(selectedIndex = 25)

        // Simulate magnified transforms around index 25 before dismissing.
        for (i in 23..27) {
            val icon = overlay.activeHolders[i].flIconContainer
            icon.scaleX = if (i == 25) 1.32f else 1.12f
            icon.scaleY = if (i == 25) 1.32f else 1.12f
            icon.translationX = if (i == 25) 0f else (i - 25) * 4f
            icon.translationY = -10f
        }

        overlay.dismiss()
        shadowOf(Looper.getMainLooper()).idle()

        overlay.activeHolders.forEachIndexed { idx, holder ->
            assertEquals("scaleX not reset after dismiss at $idx", 1.0f, holder.flIconContainer.scaleX, 0.001f)
            assertEquals("scaleY not reset after dismiss at $idx", 1.0f, holder.flIconContainer.scaleY, 0.001f)
            assertEquals("translationX not reset after dismiss at $idx", 0f, holder.flIconContainer.translationX, 0.001f)
            assertEquals("translationY not reset after dismiss at $idx", 0f, holder.flIconContainer.translationY, 0.001f)
        }

        val startsBeforeReopen = overlay.activeHolders.map { it.springs.springStartCount }
        overlay.show(apps, 10) {}
        shadowOf(Looper.getMainLooper()).idle()

        var reopenTotalStarts = 0
        for (i in apps.indices) {
            val delta = overlay.activeHolders[i].springs.springStartCount - startsBeforeReopen[i]
            reopenTotalStarts += delta
            when (abs(i - 10)) {
                0 -> assertEquals(3, delta)
                1, 2 -> assertEquals(4, delta)
                else -> assertEquals("Resting icon at index $i must not start springs on reopen", 0, delta)
            }
        }
        assertTrue(
            "Expected at most 19 spring starts on 50-app reopen after dismiss, got $reopenTotalStarts",
            reopenTotalStarts <= 19,
        )
        assertMagnificationMatchesReference(selectedIndex = 10)
    }

    @Test
    fun benchmarkDockOpenAndReopenSpringStarts50Apps() {
        val apps = makeApps(50)
        val density = context.resources.displayMetrics.density
        val scale = 1.0f

        class BaselineUnconditionalSprings(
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
            var springStartCount: Int = 0
                private set

            fun animateTo(
                targetScale: Float,
                targetX: Float,
                targetY: Float,
            ) {
                springStartCount += 4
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

        // Prime overlay and create parallel resting views for apples-to-apples full-sync spring scheduling
        overlay.show(apps, 25) {}
        shadowOf(Looper.getMainLooper()).idle()
        val initialOverlayStarts = overlay.activeHolders.sumOf { it.springs.springStartCount }
        assertTrue("Initial 50-app open must start <= 19 springs, got $initialOverlayStarts", initialOverlayStarts <= 19)

        val baselineViews = List(apps.size) { View(context) }
        val baselineSprings = baselineViews.map { BaselineUnconditionalSprings(it) }
        val guardedViews = List(apps.size) { View(context) }
        val guardedSprings = guardedViews.map { AppSwitcherOverlay.IconSprings(it) }

        fun runFullSyncBaseline(selectedIndex: Int) {
            for (i in baselineSprings.indices) {
                val dist = abs(i - selectedIndex)
                val targetScale: Float
                val targetLiftY: Float
                val targetShiftX: Float
                when (dist) {
                    0 -> {
                        targetScale = 1.32f
                        targetLiftY = -15f * density * scale
                        targetShiftX = 0f
                    }
                    1 -> {
                        targetScale = 1.12f
                        targetLiftY = -6f * density * scale
                        targetShiftX = (if (i > selectedIndex) 1f else -1f) * 6f * density * scale
                    }
                    2 -> {
                        targetScale = 1.04f
                        targetLiftY = -2f * density * scale
                        targetShiftX = (if (i > selectedIndex) 1f else -1f) * 2f * density * scale
                    }
                    else -> {
                        targetScale = 1.0f
                        targetLiftY = 0f
                        targetShiftX = 0f
                    }
                }
                baselineSprings[i].animateTo(targetScale, targetShiftX, targetLiftY)
            }
            baselineSprings.forEach { it.cancel() }
        }

        fun runFullSyncGuarded(selectedIndex: Int) {
            for (i in guardedSprings.indices) {
                val dist = abs(i - selectedIndex)
                val targetScale: Float
                val targetLiftY: Float
                val targetShiftX: Float
                when (dist) {
                    0 -> {
                        targetScale = 1.32f
                        targetLiftY = -15f * density * scale
                        targetShiftX = 0f
                    }
                    1 -> {
                        targetScale = 1.12f
                        targetLiftY = -6f * density * scale
                        targetShiftX = (if (i > selectedIndex) 1f else -1f) * 6f * density * scale
                    }
                    2 -> {
                        targetScale = 1.04f
                        targetLiftY = -2f * density * scale
                        targetShiftX = (if (i > selectedIndex) 1f else -1f) * 2f * density * scale
                    }
                    else -> {
                        targetScale = 1.0f
                        targetLiftY = 0f
                        targetShiftX = 0f
                    }
                }
                guardedSprings[i].animateTo(targetScale, targetShiftX, targetLiftY)
            }
            for (i in guardedSprings.indices) {
                guardedSprings[i].cancel()
                val v = guardedViews[i]
                if (v.scaleX != 1.0f) v.scaleX = 1.0f
                if (v.scaleY != 1.0f) v.scaleY = 1.0f
                if (v.translationX != 0f) v.translationX = 0f
                if (v.translationY != 0f) v.translationY = 0f
            }
        }

        // Warmup
        repeat(10) { iter ->
            val idx = if (iter % 2 == 0) 10 else 35
            runFullSyncBaseline(idx)
            runFullSyncGuarded(idx)
        }

        val iterations = 100
        val baselineStartsBefore = baselineSprings.sumOf { it.springStartCount }
        val baselineNs =
            measureNanoTime {
                repeat(iterations) { iter ->
                    runFullSyncBaseline(if (iter % 2 == 0) 10 else 35)
                }
            }
        val baselineStartsDelta = baselineSprings.sumOf { it.springStartCount } - baselineStartsBefore

        val guardedStartsBefore = guardedSprings.sumOf { it.springStartCount }
        val guardedNs =
            measureNanoTime {
                repeat(iterations) { iter ->
                    runFullSyncGuarded(if (iter % 2 == 0) 10 else 35)
                }
            }
        val guardedStartsDelta = guardedSprings.sumOf { it.springStartCount } - guardedStartsBefore

        val baselineStartsPerOpen = baselineStartsDelta / iterations
        val guardedStartsPerOpen = guardedStartsDelta / iterations

        // Also verify full AppSwitcherOverlay dismiss -> reopen cycle stays <= 19 starts
        overlay.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        val overlayStartsBeforeReopen = overlay.activeHolders.sumOf { it.springs.springStartCount }
        overlay.show(apps, 35) {}
        shadowOf(Looper.getMainLooper()).idle()
        val overlayReopenStarts = overlay.activeHolders.sumOf { it.springs.springStartCount } - overlayStartsBeforeReopen

        println(
            "dock open/reopen spring starts (50 apps x $iterations iters): " +
                "baseline=$baselineStartsPerOpen starts/open (${baselineNs / 1_000_000.0}ms), " +
                "guarded=$guardedStartsPerOpen starts/open (${guardedNs / 1_000_000.0}ms), " +
                "overlayReopenStarts=$overlayReopenStarts " +
                "(${String.format("%.1f", baselineNs.toDouble() / guardedNs.coerceAtLeast(1L))}x faster)",
        )

        assertEquals(200, baselineStartsPerOpen)
        assertTrue("Expected guarded starts/open <= 19, got $guardedStartsPerOpen", guardedStartsPerOpen <= 19)
        assertTrue("Expected overlay reopen starts <= 19, got $overlayReopenStarts", overlayReopenStarts <= 19)
        assertTrue(
            "Expected guarded full-sync spring scheduling ($guardedNs ns) to be faster than baseline 4*N ($baselineNs ns)",
            guardedNs < baselineNs,
        )
    }
}
