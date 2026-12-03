package org.feoearth.coda

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabletBrowseLayoutTest {
    @Test
    fun landscapeNavigationAndDockShareTheRightPane() {
        val width = 1170.dp
        val layout = requireNotNull(TabletBrowseLayout.forWindow(width, 768.dp))

        assertEquals(332.dp, layout.sidebarWidth)
        assertEquals(352.dp, layout.detailStart)
        assertEquals(width, layout.detailStart + layout.detailWidth)
        assertTrue(layout.showsDockProgress)
    }

    @Test
    fun portraitUsesACompactDockWithinTheRightPane() {
        val width = 800.dp
        val layout = requireNotNull(TabletBrowseLayout.forWindow(width, 1100.dp))

        assertEquals(256.dp, layout.sidebarWidth)
        assertEquals(524.dp, layout.detailWidth)
        assertFalse(layout.showsDockProgress)
    }

    @Test
    fun progressUsesTheDockWidthAfterItsMargins() {
        assertFalse(requireNotNull(TabletBrowseLayout.forWindow(1103.dp, 720.dp)).showsDockProgress)
        assertTrue(requireNotNull(TabletBrowseLayout.forWindow(1104.dp, 720.dp)).showsDockProgress)
    }

    @Test
    fun compactWindowsKeepPhoneNavigation() {
        assertNull(TabletBrowseLayout.forWindow(699.dp, 1000.dp))
        assertNull(TabletBrowseLayout.forWindow(900.dp, 440.dp))
    }
}
