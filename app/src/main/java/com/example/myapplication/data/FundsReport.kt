package com.example.myapplication.data

import org.json.JSONObject

data class CashBalance(
    val accountId: Int, val currency: String, val start: String, val amount: String,
    val amountCny: String?, val fx: Quote
)

data class CashEntry(
    val id: Int, val accountId: Int, val date: String, val recordedAt: String,
    val origin: String, val kind: String, val currency: String, val amount: String?,
    val productId: Int?, val quantity: String?, val targetId: Int?, val targetCurrency: String?,
    val received: String?, val rate: String?, val note: String
)

data class CheckSource(val label: String, val quote: Quote)

data class Reconciliation(
    val id: Int, val accountId: Int, val date: String, val recordedAt: String,
    val metric: String, val productId: Int?, val currency: String, val actual: String,
    val expected: String, val difference: String, val sources: List<CheckSource>, val note: String,
    val originalLedgerId: Int?, val originalAccountId: Int?, val originalPlatform: String?,
    val originalAccountName: String?
)

data class FundsReport(
    val cashCny: String?, val cashIncomeCny: String?, val balances: List<CashBalance>,
    val checks: List<Reconciliation>, val entries: List<CashEntry>
)

private fun JSONObject.optionalId(key: String) = if (isNull(key)) null else getInt(key)

internal fun JSONObject.fundsReport(): FundsReport {
    val totals = getJSONObject("totals")
    return FundsReport(
        totals.string("cash_cny"), totals.string("cash_income_cny"),
        getJSONArray("balances").objects {
            CashBalance(getInt("account_id"), getString("currency"), getString("start"),
                decimal("amount"), string("amount_cny"), getJSONObject("fx").quote())
        },
        getJSONArray("checks").objects {
            Reconciliation(
                getInt("id"), getInt("account_id"), getString("date"), getString("recorded_at"),
                getString("metric"), optionalId("product_id"), getString("currency"),
                decimal("actual"), decimal("expected"), decimal("difference"),
                optJSONArray("sources")?.objects { CheckSource(getString("label"), quote()) }.orEmpty(),
                string("note").orEmpty(), optionalId("original_ledger_id"), optionalId("original_account_id"),
                string("original_platform"), string("original_account_name")
            )
        },
        getJSONArray("entries").objects {
            CashEntry(
                getInt("id"), getInt("account_id"), getString("date"), getString("recorded_at"),
                getString("origin"), getString("kind"), getString("currency"), string("amount"),
                optionalId("product_id"), string("quantity"), optionalId("target_id"), string("target_currency"),
                string("received"), string("rate"), string("note").orEmpty()
            )
        }
    )
}
