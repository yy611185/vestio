package com.example.myapplication.ui

import androidx.compose.runtime.*
import com.example.myapplication.data.LedgerContext

/** Navigation is scoped to the active session and survives configuration changes with its flow store. */
internal class LedgerNavigation(private val store: LedgerFlowStore) {
    var page by mutableStateOf(Page.Assets)
        private set
    var funds by mutableStateOf(false)
        private set
    var historyClosed by mutableStateOf(false)
        private set
    var settings by mutableStateOf(SettingsCategory.DisplayAndPrivacy)
    var transferProduct by mutableStateOf<Int?>(null)
    var confirmLeaveUncertain by mutableStateOf(false)
    var switching by mutableStateOf(false)
    var showQuickAdd by mutableStateOf(false)

    fun select(target: Page) {
        if (target != page) settings = SettingsCategory.DisplayAndPrivacy
        page = target
        historyClosed = false
    }

    fun history(closed: Boolean = false) {
        select(Page.Activity)
        transferProduct = null
        funds = false
        historyClosed = closed
    }

    fun cash(productId: Int? = null) {
        select(Page.Activity)
        store.selectedProduct = null
        transferProduct = productId
        funds = true
    }

    fun switchTo(target: LedgerContext, from: Int?) {
        store.switchTo(target, from)
        transferProduct = null
        historyClosed = false
        confirmLeaveUncertain = false
        showQuickAdd = false
        switching = false
    }

    fun exit(route: AddRoute?, id: Int?) {
        if (route == null) return
        if (route is AddRoute.BatchImport) store.clearImportSessionIfNotUncertain(id)
        store.navigateAddRouteTo(route.navigateBack(store.importCommitted), id)
    }

    fun back(route: AddRoute?, id: Int?) {
        if (store.operation.busy) return
        when {
            route is AddRoute.BatchImport && store.hasUncertainImport(id) -> confirmLeaveUncertain = true
            route != null -> exit(route, id)
            store.selectedProduct != null -> store.selectedProduct = null
            else -> select(Page.Assets)
        }
    }
}
