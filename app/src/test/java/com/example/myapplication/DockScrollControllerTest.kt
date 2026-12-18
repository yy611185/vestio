package com.example.myapplication

import com.example.myapplication.ui.AddRoute
import com.example.myapplication.ui.Editor
import com.example.myapplication.ui.Page
import com.example.myapplication.ui.Setup
import com.example.myapplication.ui.bottomNavSlots
import com.example.myapplication.ui.navigateBack
import com.example.myapplication.ui.requiresRecord
import com.example.myapplication.ui.title
import org.junit.Assert.*
import org.junit.Test

class DockScrollControllerTest {
    @Test fun onlyOwnersGetMiddleActionAndDetailIsNeverATab() {
        val pages = listOf(Page.Assets, Page.Analysis, Page.Activity, Page.Settings)
        assertEquals(pages, bottomNavSlots(Page.entries, canRecord = false))
        assertEquals(
            listOf(Page.Assets, Page.Analysis, null, Page.Activity, Page.Settings),
            bottomNavSlots(Page.entries, canRecord = true)
        )
    }

    @Test fun addFlowRoutesReturnDirectlyToPrimaryScreenAndCheckPermissions() {
        val trade = AddRoute.Trade(Editor(), fromHub = false)
        assertEquals("记一笔", trade.title())
        assertTrue(trade.requiresRecord())
        assertNull(trade.navigateBack())

        val setupProduct = AddRoute.SetupForm(Setup.Product, fromHub = false)
        assertEquals("新增标的", setupProduct.title())
        assertTrue(setupProduct.requiresRecord())
        assertNull(setupProduct.navigateBack())

        val invite = AddRoute.SetupForm(Setup.Invite, fromHub = false)
        assertEquals("填写家人邀请码", invite.title())
        assertFalse(invite.requiresRecord())
        assertNull(invite.navigateBack())

        val batchImport = AddRoute.BatchImport(fromHub = false)
        assertEquals("批量导入", batchImport.title())
        assertTrue(batchImport.requiresRecord())
        assertNull(batchImport.navigateBack(importCommitted = false))
        assertNull(batchImport.navigateBack(importCommitted = true))
    }
}
