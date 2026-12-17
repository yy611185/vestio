package com.example.myapplication

import com.example.myapplication.ui.AddRoute
import com.example.myapplication.ui.DockScrollController
import com.example.myapplication.ui.Editor
import com.example.myapplication.ui.Page
import com.example.myapplication.ui.Setup
import com.example.myapplication.ui.dockSlots
import com.example.myapplication.ui.navigateBack
import com.example.myapplication.ui.requiresRecord
import com.example.myapplication.ui.title
import org.junit.Assert.*
import org.junit.Test

class DockScrollControllerTest {
    private val dock = DockScrollController()

    @Test fun collapsesAt32AndExpandsAt16() {
        assertFalse(dock.scroll(31.5f))
        assertTrue(dock.scroll(.5f))
        assertTrue(dock.scroll(120f))
        assertTrue(dock.scroll(-15f))
        assertFalse(dock.scroll(-1f))
    }

    @Test fun jitterCancelsTravelWithoutFlickering() {
        repeat(40) {
            assertFalse(dock.scroll(3f))
            assertFalse(dock.scroll(-3f))
        }
        assertTrue(dock.scroll(32f))
        repeat(40) {
            assertTrue(dock.scroll(-2f))
            assertTrue(dock.scroll(2f))
        }
    }

    @Test fun topAndPullResetEvenDuringShortReverseScroll() {
        assertTrue(dock.scroll(42f))
        assertFalse(dock.scroll(-1f, atTop = true))
        assertFalse(dock.scroll(50f, refreshing = true))
        assertFalse(dock.scroll(31f))
    }

    @Test fun pageAndLedgerResetDiscardPartialDistance() {
        dock.scroll(30f)
        dock.reset()
        assertFalse(dock.scroll(2f))
        assertTrue(dock.scroll(35f))
        dock.reset()
        assertFalse(dock.collapsed)
    }

    @Test fun onlyOwnersGetMiddleActionAndDetailIsNeverATab() {
        val pages = listOf(Page.Assets, Page.Analysis, Page.Activity, Page.Settings)
        assertEquals(pages, dockSlots(Page.entries, canRecord = false))
        assertEquals(listOf(Page.Assets, Page.Analysis, null, Page.Activity, Page.Settings),
            dockSlots(Page.entries, canRecord = true))
    }

    @Test fun addFlowBackStackAndPermissions() {
        assertNull(AddRoute.Hub.navigateBack())
        assertEquals("新增", AddRoute.Hub.title())
        assertTrue(AddRoute.Hub.requiresRecord())

        val hubTrade = AddRoute.Trade(Editor(), fromHub = true)
        assertEquals("记一笔", hubTrade.title())
        assertEquals(AddRoute.Hub, hubTrade.navigateBack())

        val directTrade = AddRoute.Trade(Editor(), fromHub = false)
        assertNull(directTrade.navigateBack())

        val hubSetup = AddRoute.SetupForm(Setup.Product, fromHub = true)
        assertEquals("新增标的", hubSetup.title())
        assertEquals(AddRoute.Hub, hubSetup.navigateBack())
        assertTrue(hubSetup.requiresRecord())

        val invite = AddRoute.SetupForm(Setup.Invite, fromHub = false)
        assertFalse(invite.requiresRecord())
        assertNull(invite.navigateBack())

        val hubImport = AddRoute.BatchImport(fromHub = true)
        assertEquals("批量导入", hubImport.title())
        assertTrue(hubImport.requiresRecord())
        assertEquals(AddRoute.Hub, hubImport.navigateBack(importCommitted = false))
        assertNull(hubImport.navigateBack(importCommitted = true))
    }
}
