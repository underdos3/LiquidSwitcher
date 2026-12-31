package com.baris.tvappswitcher

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemActionTest {
    @Test
    fun canonicalActionIdsMatchSpecification() {
        val expectedIds =
            mapOf(
                SystemAction.LAST_APP to "action:last_app",
                SystemAction.HOME to "action:home",
                SystemAction.BACK to "action:back",
                SystemAction.RECENTS to "action:recents",
                SystemAction.POWER_DIALOG to "action:power_dialog",
                SystemAction.SCREENSHOT to "action:screenshot",
                SystemAction.TV_SETTINGS to "action:tv_settings",
                SystemAction.MUTE to "action:mute",
            )

        assertEquals(8, SystemAction.entries.size)
        for ((action, expectedId) in expectedIds) {
            assertEquals(expectedId, action.id)
            assertTrue(SystemAction.isActionTarget(expectedId))
            assertEquals(action, SystemAction.fromId(expectedId))
        }
    }

    @Test
    fun parsingRejectsPackageNamesUnknownActionsAndBlankInputs() {
        assertFalse(SystemAction.isActionTarget(null))
        assertFalse(SystemAction.isActionTarget(""))
        assertFalse(SystemAction.isActionTarget("com.netflix.ninja"))
        assertFalse(SystemAction.isActionTarget("com.action.app"))

        assertNull(SystemAction.fromId(null))
        assertNull(SystemAction.fromId(""))
        assertNull(SystemAction.fromId("com.netflix.ninja"))
        assertNull(SystemAction.fromId("action:unknown_future_action"))
        assertTrue(SystemAction.isActionTarget("action:unknown_future_action"))
    }

    @Test
    fun screenshotActionIsGatedToApi28AndAbove() {
        val api26Actions = SystemAction.availableActions(Build.VERSION_CODES.O)
        val api27Actions = SystemAction.availableActions(Build.VERSION_CODES.O_MR1)
        val api28Actions = SystemAction.availableActions(Build.VERSION_CODES.P)
        val api34Actions = SystemAction.availableActions(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

        assertFalse(api26Actions.contains(SystemAction.SCREENSHOT))
        assertEquals(7, api26Actions.size)

        assertFalse(api27Actions.contains(SystemAction.SCREENSHOT))
        assertEquals(7, api27Actions.size)

        assertTrue(api28Actions.contains(SystemAction.SCREENSHOT))
        assertEquals(8, api28Actions.size)

        assertTrue(api34Actions.contains(SystemAction.SCREENSHOT))
        assertEquals(8, api34Actions.size)
    }
}
