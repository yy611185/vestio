package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*

@Composable
internal fun VerifyPage(
    portfolio: Portfolio, selectedId: Int?, hidden: Boolean, context: LedgerContext,
    onSelect: (Int) -> Unit, onEdit: (Editor) -> Unit
) {
    val position = portfolio.positions.firstOrNull { it.product_id == selectedId } ?: portfolio.positions.firstOrNull()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { SectionTitle("标的核对") }
        if (position == null) {
            item { LedgerCard { Text("当前账本没有可核对的持仓") } }
            return@LazyColumn
        }
        item {
            val ids = portfolio.positions.map { it.product_id }
            Chips(ids, position.product_id, { id -> portfolio.positions.first { it.product_id == id }.code }, onSelect)
        }
        item {
            LedgerCard {
                SectionTitle("${position.name}  ${position.code}")
                Meta("${position.kind.label} · ${position.kind.costLabel}")
                val amount = position.metrics
                NumberText(formatAmount(amount.market_value_cny, hidden, "CNY"), NumericTextStyles.Amount)
                ValueRow("原币市值", formatAmount(amount.market_value, hidden, position.currency))
                ValueRow("未实现盈亏", formatAmount(amount.unrealized_cny, hidden, "CNY", signed = true), pnlColor(amount.unrealized_cny))
                ValueRow("已实现盈亏", formatAmount(amount.realized_cny, hidden, "CNY", signed = true), pnlColor(amount.realized_cny))
                ValueRow("累计净分红", formatAmount(amount.dividends_cny, hidden, "CNY", signed = true))
                if (context.permits(LedgerAction.Record)) {
                    val kind = if (position.kind == AssetKind.money) TradeKind.money_update else TradeKind.buy
                    LedgerTextButton(onClick = { onEdit(Editor(kind, position.product_id, position.accounts.first().account_id)) }) {
                        Text("+ 记录该标的")
                    }
                }
            }
        }
        item { SectionTitle("跨账户持仓与成本") }
        items(position.accounts, key = { it.account_id }) { account ->
            LedgerCard {
                val amount = account.metrics
                val currency = position.currency
                SectionTitle(account.account_name)
                if (position.kind != AssetKind.money) {
                    ValueRow("持仓份额", formatQuantity(amount.quantity, hidden))
                    ValueRow("原币均价", account.average_cost?.let {
                        formatAmount(it, hidden, currency, digits = priceDigits(position.kind))
                    } ?: "—")
                }
                ValueRow("原币市值", formatAmount(amount.market_value, hidden, currency))
                ValueRow("人民币市值", formatAmount(amount.market_value_cny, hidden, "CNY"))
                ValueRow("未实现盈亏 · 原币", formatAmount(amount.unrealized, hidden, currency, signed = true), pnlColor(amount.unrealized))
                ValueRow("未实现盈亏 · 人民币", formatAmount(amount.unrealized_cny, hidden, "CNY", signed = true), pnlColor(amount.unrealized_cny))
                ValueRow("已实现盈亏 · 原币", formatAmount(amount.realized, hidden, currency, signed = true), pnlColor(amount.realized))
                ValueRow("已实现盈亏 · 人民币", formatAmount(amount.realized_cny, hidden, "CNY", signed = true), pnlColor(amount.realized_cny))
                if (position.kind == AssetKind.money) {
                    ValueRow("最近平台校对", account.valuation.business_date ?: "待校对")
                    ValueRow("累计收益", formatAmount(account.money_income, hidden, currency))
                    account.public_yield?.let { yield ->
                        ValueRow("万份收益 · 公开参考", formatAmount(yield.value, hidden, "CNY", digits = 4))
                        ValueRow("七日年化 · 公开参考", yield.annualized?.let { "$it%" } ?: "待更新")
                    }
                }
                account.lots.forEach { lot ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val kind = TradeKind.entries.firstOrNull { it.name == lot.kind }?.label ?: "平均成本池"
                    Meta("$kind · ${lot.date} · 剩余 ${formatQuantity(lot.quantity, hidden)}")
                    ValueRow("单位成本 · 业务日汇率",
                        "${formatAmount(lot.unit_cost, hidden, currency, digits = priceDigits(position.kind))} · ${formatAmount(lot.fx_rate, false, digits = 4)}")
                    ValueRow("剩余人民币成本", formatAmount(lot.cost_cny, hidden, "CNY"))
                }
                account.reinvestments.forEach {
                    Meta("${it.date} · 分红再投新增 ${formatQuantity(it.quantity, hidden)} 份")
                }
            }
        }
        item { SectionTitle("估值溯源") }
        items(position.accounts, key = { "valuation-${it.account_id}" }) { account ->
            LedgerCard {
                val quote = account.valuation
                SectionTitle(account.account_name)
                ValueRow("当前采用价格/净值",
                    formatAmount(quote.value, hidden, position.currency, digits = priceDigits(position.kind)))
                ValueRow("来源与所属时间", listOfNotNull(quote.session, quote.source?.let { if (it == "manual") "平台手填" else it },
                    quote.business_date, quote.as_of?.let(::displayTimestamp)).joinToString(" · ").ifBlank { "等待下次拉取" })
                ValueRow("服务端获取时间", quote.fetched_at?.let(::displayTimestamp) ?: "待获取")
                ValueRow("人民币折算汇率", if (position.currency == "CNY") "原币无需折算" else
                    "${formatAmount(account.fx.value, false, digits = 4)} · ${account.fx.source ?: "等待参考汇率"} · ${account.fx.label}")
                ValueRow("每日快照状态", if (account.snapshot_ready) "今日已记录" else "今日待记录")
                if (quote.status != "fresh") StatusBanner(
                    if (quote.value == null) "待估值 · 正在等待下次行情或净值拉取" else "沿用历史有效值 · ${quote.business_date.orEmpty()}",
                    warn = true
                )
            }
        }
    }
}

private val timeZoneSuffix = Regex("(Z|[+-][0-9]{2}:[0-9]{2})$")

private fun displayTimestamp(value: String): String {
    if ('T' !in value) return value
    val zone = timeZoneSuffix.find(value)?.value
    return listOfNotNull(value.take(16).replace('T', ' '), zone).joinToString(" ")
}
