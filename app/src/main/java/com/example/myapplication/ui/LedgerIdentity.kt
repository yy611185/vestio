package com.example.myapplication.ui

import com.example.myapplication.data.Account
import com.example.myapplication.data.LedgerContext
import com.example.myapplication.data.Reconciliation

internal fun LedgerContext.displayName(contexts: List<LedgerContext>): String =
    if (ledgerId != null && contexts.any { it.name == name && it.ledgerId != ledgerId }) "$name #$ledgerId" else name

internal fun accountLabels(accounts: List<Account>, ledgerNames: Map<Int, String> = emptyMap()): Map<Int, String> {
    val labels = accounts.associate { account ->
        val ledger = if (ledgerNames.isEmpty()) null else ledgerNames[account.ledger_id] ?: "账本 #${account.ledger_id}"
        account.id to listOfNotNull(ledger, accountLabel(account.platform, account.name)).joinToString(" · ")
    }
    val counts = labels.values.groupingBy { it }.eachCount()
    return labels.mapValues { (id, label) -> if (counts.getValue(label) > 1) "$label #$id" else label }
}

// The current account may already have been renamed or merged. Never substitute its name here.
internal fun originalCheckLabel(row: Reconciliation): String {
    val ledger = row.originalLedgerId
    val account = row.originalAccountId
    val platform = row.originalPlatform?.takeIf { it.isNotBlank() }
    val name = row.originalAccountName?.takeIf { it.isNotBlank() }
    return listOfNotNull(
        ledger?.let { "账本 #$it" },
        if (platform != null && name != null) accountLabel(platform, name) else "原账户待核实",
        account?.let { "账户 #$it" }
    ).joinToString(" · ")
}
