package com.example.myapplication

import com.example.myapplication.data.*
import com.example.myapplication.ui.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LedgerConsistencyTest {
    @Test fun readOnlyAllowsCreatingOwnLedgerOnly() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = LedgerFlowStore(scope)
            for (id in listOf(null, 2)) {
                val context = LedgerContext("只读", id, "viewer")
                val create = AddRoute.SetupForm(Setup.Ledger)
                store.openAddRoute(create, id)
                assertEquals(create, store.resolveActiveAddRoute(context, false))
                store.openAddRoute(AddRoute.SetupForm(Setup.Account), id)
                assertNull(store.resolveActiveAddRoute(context, false))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun distinguishDuplicatesAndSmallDifferences() {
        val contexts = (1..2).map { LedgerContext("同名", it, "owner") }
        val names = contexts.associate { it.ledgerId!! to it.displayName(contexts) }
        val accounts = (1..3).map { Account(it, minOf(it, 2), "账户", "平台") }
        assertEquals(3, accountLabels(accounts, names).values.toSet().size)
        assertEquals("+¥0.001", formatCheckAmount("0.001", "CNY", false, true))
        assertEquals("-¥0.00001", formatCheckAmount("-0.00001", "CNY", false, true))
        assertEquals("****", formatCheckAmount("0.001", "CNY", true, true))
    }
}
