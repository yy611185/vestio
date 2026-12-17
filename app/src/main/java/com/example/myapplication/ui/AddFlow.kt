package com.example.myapplication.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*

internal enum class Setup { Account, Product, Ledger, Invite }

internal sealed interface AddRoute {
    data object Hub : AddRoute
    data class Trade(val request: Editor, val fromHub: Boolean) : AddRoute
    data class SetupForm(val action: Setup, val fromHub: Boolean) : AddRoute
    data class BatchImport(val fromHub: Boolean) : AddRoute
}

internal fun AddRoute.title(): String = when (this) {
    AddRoute.Hub -> "新增"
    is AddRoute.Trade -> if (request.trade == null) "记一笔" else "更正交易"
    is AddRoute.SetupForm -> when (action) {
        Setup.Account -> "新增账户"
        Setup.Product -> "新增标的"
        Setup.Ledger -> "新增账本"
        Setup.Invite -> "填写家人邀请码"
    }
    is AddRoute.BatchImport -> "批量导入"
}

internal fun AddRoute.requiresRecord(): Boolean = when (this) {
    is AddRoute.SetupForm -> action != Setup.Invite
    else -> true
}

internal fun AddRoute.navigateBack(importCommitted: Boolean = false): AddRoute? = when (this) {
    AddRoute.Hub -> null
    is AddRoute.Trade -> if (fromHub) AddRoute.Hub else null
    is AddRoute.SetupForm -> if (fromHub) AddRoute.Hub else null
    is AddRoute.BatchImport -> if (fromHub && !importCommitted) AddRoute.Hub else null
}

private data class HubOption(
    val title: String,
    val subtitle: String,
    val icon: VestioIcon,
    val destination: () -> AddRoute
)

@Composable
internal fun AddHubPage(onSelect: (AddRoute) -> Unit) {
    val options = remember {
        listOf(
            HubOption("记一笔", "记录买入、卖出、分红或货基更新", VestioIcon.PenLine) { AddRoute.Trade(Editor(), fromHub = true) },
            HubOption("新增标的", "登记美股、港股、基金或货基", VestioIcon.Candlestick) { AddRoute.SetupForm(Setup.Product, fromHub = true) },
            HubOption("新增账户", "添加券商或基金平台账户", VestioIcon.Building) { AddRoute.SetupForm(Setup.Account, fromHub = true) },
            HubOption("新增账本", "创建独立的投资账本", VestioIcon.FolderPlus) { AddRoute.SetupForm(Setup.Ledger, fromHub = true) },
            HubOption("批量导入", "下载 Excel 模板并预检批量导入交易", VestioIcon.Spreadsheet) { AddRoute.BatchImport(fromHub = true) }
        )
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(pageScrollState())
            .padding(LocalPagePadding.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Meta("选择需要新增或导入的内容")
        options.forEach { item ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .glass(MaterialTheme.shapes.large)
                    .clickable { onSelect(item.destination()) }
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    AppIcon(item.icon, tier = IconTier.Lg, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                    Meta(item.subtitle)
                }
                AppIcon(VestioIcon.ChevronRight, tier = IconTier.Md, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun SetupPage(
    action: Setup,
    knownPlatforms: List<String>,
    operation: LedgerOperation,
    onError: (Exception, (String) -> Unit) -> Unit,
    onBack: () -> Unit,
    submit: (List<String>, AssetKind) -> LedgerContext?,
    onSaved: (LedgerContext?) -> Unit
) {
    val (subtitle, labels, submitText) = when (action) {
        Setup.Account -> Triple("添加券商或基金平台账户，用于归集对应持仓与资金。", listOf("账户名称", "平台"), "保存账户")
        Setup.Product -> Triple("登记美股、港股、公募基金、QDII 或货币基金标的。", listOf("名称", "代码", "市场（如 NASDAQ）"), "保存标的")
        Setup.Ledger -> Triple("创建独立的投资账本，创建后将自动切换到新账本。", listOf("账本名称"), "创建账本")
        Setup.Invite -> Triple("输入家人生成的共享邀请码，兑换后获得只读查看权限。", listOf("邀请码"), "兑换邀请码")
    }
    val values = remember(action) {
        mutableStateListOf(*Array(labels.size) { idx ->
            if (action == Setup.Product && idx == 2) "NASDAQ" else ""
        })
    }
    var kind by remember(action) { mutableStateOf(AssetKind.us_stock) }
    var error by remember(action) { mutableStateOf<String?>(null) }
    val platformPresets = remember(knownPlatforms) {
        (knownPlatforms + listOf("长桥证券", "IBKR", "支付宝", "广发基金")).distinct()
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(pageScrollState())
            .imePadding()
            .padding(LocalPagePadding.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        LedgerCard {
            Meta(subtitle)
            if (action == Setup.Product) {
                Chips(AssetKind.entries, kind, { it.label }, { kind = it; error = null })
                Meta(
                    when (kind) {
                        AssetKind.hk_stock -> "自动匹配 HK 市场 · HKD · 如 00700 或 0700.HK"
                        AssetKind.us_stock -> "自动使用 USD 核算 · 默认 NASDAQ"
                        else -> "自动匹配 FUND 市场 · CNY · 六位基金代码"
                    }
                )
            }
            val visible = if (action == Setup.Product && kind != AssetKind.us_stock) labels.take(2) else labels
            visible.forEachIndexed { index, label ->
                InputField(label, values[index], { values[index] = it; error = null })
            }
            if (action == Setup.Account) {
                Meta("常用平台（点击填入）")
                Chips(platformPresets, values[1], { it }, { values[1] = it; error = null })
            }
            FormFeedback(error, operation.busy)
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LedgerTextButton(onClick = onBack, enabled = !operation.busy) { Text("返回") }
                PrimaryButton(
                    modifier = Modifier.weight(1f),
                    enabled = !operation.busy,
                    onClick = {
                        val fields = values.map(String::trim)
                        val productKind = kind
                        error = null
                        operation.run(
                            { submit(fields, productKind) },
                            onSaved,
                            { onError(it) { message -> error = message } }
                        )
                    }
                ) { Text(submitText) }
            }
        }
    }
}
