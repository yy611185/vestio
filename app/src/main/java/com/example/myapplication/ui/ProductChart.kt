package com.example.myapplication.ui

import android.os.Build
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import kotlin.math.roundToInt

internal enum class ChartPeriod(val label: String) {
    Holding("持有期"), ThreeMonths("近3月"), OneYear("近1年"), All("全部")
}

internal data class ProductChartEvent(
    val tradeId: Int, val kind: String, val accountId: Int, val accountName: String,
    val quantity: String?, val price: String?, val amount: String?, val fee: String?, val ratio: String?
)

internal data class ProductChartPoint(
    val date: String, val price: String?, val avgCost: String?, val pnlCny: String?,
    val gainCny: String?, val pnl: String?, val quantity: String?, val stale: Boolean,
    val events: List<ProductChartEvent>
)

internal data class ProductChartAccount(
    val accountId: Int, val ledgerId: Int, val accountName: String, val platform: String, val closed: Boolean
)

internal data class ProductChartMeta(
    val productId: Int, val market: String, val code: String, val name: String, val kind: String,
    val currency: String, val closed: Boolean, val firstTradeDate: String?, val closedDate: String?,
    val lastQuoteDate: String?, val splitAdjusted: Boolean, val postCloseTracking: Boolean
)

internal data class ProductChartData(
    val product: ProductChartMeta, val accounts: List<ProductChartAccount>, val points: List<ProductChartPoint>
)

private fun JSONObject.optional(key: String) = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

private fun <T> JSONObject.rows(key: String, read: JSONObject.() -> T): List<T> {
    val array = getJSONArray(key)
    return List(array.length()) { array.getJSONObject(it).read() }
}

internal fun parseProductChart(json: JSONObject) = ProductChartData(
    json.getJSONObject("product").run {
        ProductChartMeta(getInt("product_id"), getString("market"), getString("code"), getString("name"),
            getString("kind"), getString("currency"), getBoolean("closed"), optional("first_trade_date"),
            optional("closed_date"), optional("last_quote_date"), getBoolean("split_adjusted"),
            getBoolean("post_close_tracking"))
    },
    json.rows("accounts") {
        ProductChartAccount(getInt("account_id"), getInt("ledger_id"), getString("account_name"),
            getString("platform"), getBoolean("closed"))
    },
    json.rows("points") {
        ProductChartPoint(getString("date"), optional("price"), optional("avg_cost"), optional("pnl_cny"),
            optional("gain_cny"), optional("pnl"), optional("quantity"), getBoolean("stale"), rows("events") {
                ProductChartEvent(getInt("trade_id"), getString("kind"), getInt("account_id"),
                    getString("account_name"), optional("quantity"), optional("price"), optional("amount"),
                    optional("fee"), optional("ratio"))
            })
    }
)

private fun cutoff(date: String, days: Int): String {
    // Android 7 lacks java.time. Use UTC to keep calendar days independent of DST.
    if (Build.VERSION.SDK_INT >= 26) return LocalDate.parse(date).minusDays(days.toLong()).toString()
    val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
    format.timeZone = java.util.TimeZone.getTimeZone("UTC")
    return format.format(java.util.Date(requireNotNull(format.parse(date)).time - days * 86_400_000L))
}

internal fun sliceProductChart(data: ProductChartData, period: ChartPeriod): List<ProductChartPoint> {
    val points = data.points
    val end = data.product.closedDate
    return when (period) {
        ChartPeriod.Holding -> if (data.product.closed && end != null) points.filter { it.date <= end } else points
        ChartPeriod.All -> points
        else -> {
            val last = points.lastOrNull() ?: return points
            val start = cutoff(last.date, if (period == ChartPeriod.ThreeMonths) 90 else 365)
            points.filter { it.date >= start }
        }
    }
}

internal fun availableChartPeriods(data: ProductChartData) = ChartPeriod.entries.filter {
    when (it) {
        ChartPeriod.Holding -> true
        ChartPeriod.All -> data.product.closed
        else -> sliceProductChart(data, it).size in 2 until data.points.size
    }
}

internal fun primaryEventBadge(events: List<ProductChartEvent>): String? {
    val badges = events.map {
        when (it.kind) {
            "sell", "transfer_out" -> "S"
            "dividend" -> "D"
            "split" -> "×"
            else -> "B"
        }
    }
    return if ("B" in badges && "S" in badges) "B/S" else listOf("B", "S", "D", "×").firstOrNull { it in badges }
}

internal fun buildChartSegments(values: List<BigDecimal?>): List<List<Int>> {
    val segments = mutableListOf<MutableList<Int>>()
    values.forEachIndexed { i, value ->
        if (value != null) {
            if (i == 0 || values[i - 1] == null) segments.add(mutableListOf())
            segments.last().add(i)
        }
    }
    return segments
}

@Composable
internal fun ProductChartCard(
    api: LedgerApi, context: LedgerContext, position: Position, revision: Int,
    ledgerIds: List<Int>, ledgerNames: Map<Int, String>, onError: (Exception, (String) -> Unit) -> Unit
) {
    var accountId by remember { mutableStateOf<Int?>(null) }
    var period by remember { mutableStateOf(ChartPeriod.Holding) }
    var result by remember { mutableStateOf<ProductChartData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    val selected = accountId
    LaunchedEffect(api, context.ledgerId, position.product_id, selected, revision, retry) {
        loading = true
        error = null
        try {
            val next = ledgerIo { parseProductChart(api.productChart(context.ledgerId, position.product_id, selected, ledgerIds)) }
            if (period !in availableChartPeriods(next)) period = ChartPeriod.Holding
            result = next
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "标的走势加载失败"
            onError(e) { error = it }
        }
        loading = false
    }
    val stock = position.kind == AssetKind.us_stock || position.kind == AssetKind.hk_stock
    val colors = LocalLedgerColors.current
    val data = result
    BentoCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle("走势与收益曲线")
                if (data?.product?.splitAdjusted == true) Badge("前复权", colors.info, colors.infoBg)
            }
            Meta(if (stock) "前复权收盘价" else "单位净值")
        }
        error?.let {
            Meta(it, MaterialTheme.colorScheme.error)
            BentoOutlinedButton(onClick = { retry++ }) { Text("重试", style = NumericTextStyles.Meta) }
        }
        if (data == null) {
            if (loading) Meta("正在加载标的走势…")
            return@BentoCard
        }
        val periods = remember(data) { availableChartPeriods(data) }
        if (periods.size > 1) {
            BentoSegmentedBar(
                options = periods,
                selected = period,
                label = { it.label },
                onSelect = { period = it },
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (data.accounts.size >= 2) {
            val options = data.accounts.associateBy { it.accountId }
            Chips(listOf(null) + options.keys, selected, { id ->
                id?.let { options[it] }?.run {
                    "$platform / $accountName" +
                        (if (context.ledgerId == null) " · " + (ledgerNames[ledgerId] ?: "账本 $ledgerId") else "") +
                        (if (closed) " · 已清仓" else "")
                } ?: "全部账户"
            }) { accountId = it }
        }
        if (error != null) return@BentoCard
        val points = remember(data, period) { sliceProductChart(data, period) }
        Column(Modifier.fillMaxWidth().alpha(if (loading) .55f else 1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            key(points, period, selected) {
                ChartDetails(points, position, stock, data.accounts.size >= 2)
            }
            if (period == ChartPeriod.All && data.product.closed && !data.product.postCloseTracking)
                Meta("清仓后未持续拉取行情，展示至最后有效记录。")
        }
    }
}

@Composable
private fun ChartDetails(points: List<ProductChartPoint>, position: Position, stock: Boolean, multiple: Boolean) {
    val cursor = remember { mutableStateOf<Int?>(null) }
    val prices = remember(points) { points.map { it.price?.toBigDecimalOrNull() } }
    val validCount = remember(points) { prices.count { it != null } }
    val point = if (validCount == 1) points[prices.indexOfFirst { it != null }]
        else points.getOrNull(cursor.value ?: points.lastIndex)
    val currency = position.currency
    fun price(value: String?) = formatAmount(value, false, currency, digits = priceDigits(position.kind))
    fun signed(value: String?, unit: String = "CNY") = formatAmount(value, false, unit, signed = true)
    val colors = LocalLedgerColors.current
    if (point != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(point.date, style = NumericTextStyles.Body)
            if (point.price == null || point.pnlCny == null) Badge("待估值", colors.warn, colors.warnBg)
            if (point.stale) Badge("沿用前值", colors.warn, colors.warnBg)
            if (point.quantity?.toBigDecimalOrNull()?.signum() == 0) Badge("空仓", colors.info, colors.infoBg)
        }
        ValueRow(if (stock) "收盘价" else "单位净值", price(point.price), colors.info)
        ValueRow("持仓均价", point.avgCost?.let(::price) ?: "空仓", colors.warn)
        ValueRow("累计净盈亏", signed(point.pnlCny), pnlColor(point.pnlCny))
        ValueRow("较上点变动", signed(point.gainCny), pnlColor(point.gainCny))
        if (currency != "CNY") ValueRow("原币累计盈亏", signed(point.pnl, currency), pnlColor(point.pnl))
    }
    val costs = remember(points) { points.map { it.avgCost?.toBigDecimalOrNull() } }
    val profits = remember(points) { points.map { it.pnlCny?.toBigDecimalOrNull() } }
    val bounds = remember(points) { (prices + costs).filterNotNull() }
    val observed = remember(points) { profits.filterNotNull() }
    val missing = remember(points) { points.count { it.price == null || it.pnlCny == null } }
    val haptic = LocalHapticFeedback.current
    when (validCount) {
        0 -> Meta("暂无历史净值或行情，请先刷新估值。")
        1 -> Meta("仅 " + requireNotNull(point).date + " 有数据，至少需要两天数据才能绘制走势曲线。")
        else -> {
            Column(Modifier.fillMaxWidth().pointerInput(points) {
                fun select(x: Float) {
                    val pad = 6.dp.toPx()
                    val index = ((x - pad) / (size.width - 2 * pad).coerceAtLeast(1f) * points.lastIndex)
                        .roundToInt().coerceIn(points.indices)
                    if (cursor.value != index) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    cursor.value = index
                }
                detectHorizontalDragGestures(onDragStart = { select(it.x) },
                    onDragEnd = { cursor.value = null }, onDragCancel = { cursor.value = null }) { change, _ ->
                    change.consume()
                    select(change.position.x)
                }
            }, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Meta("最高 " + price(remember(points) { bounds.maxOrNull()?.toPlainString() }))
                ChartPlot(points, prices, costs, cursor)
                Meta("最低 " + price(remember(points) { bounds.minOrNull()?.toPlainString() }))
                Meta("累计净盈亏 · 最高 " + signed(remember(points) { observed.maxOrNull()?.toPlainString() }))
                ChartPlot(points, profits, null, cursor)
                Meta("最低 " + signed(remember(points) { observed.minOrNull()?.toPlainString() }))
            }
            Meta("B 买入/期初/再投/转入 · S 卖出/转出 · D 分红 · × 拆股")
        }
    }
    if (points.isNotEmpty()) Meta(points.first().date + " 至 " + points.last().date)
    if (missing > 0) Meta("区间内有 $missing 天缺少行情、净值或人民币盈亏，缺值处断开显示。")
    point?.events?.forEach { event ->
        val operation = when (event.kind) {
            "transfer_in" -> "转入"
            "transfer_out" -> "转出"
            else -> TradeKind.entries.find { it.name == event.kind }?.label ?: event.kind
        }
        Meta(listOfNotNull(operation, event.accountName.takeIf { multiple },
            event.quantity?.let { "份额 " + formatQuantity(it, false) }, event.price?.let { "前复权单价 " + price(it) },
            event.amount?.let { "金额 " + formatAmount(it, false, currency) },
            event.ratio?.let { "倍数 $it" },
            event.fee?.takeIf { (it.toBigDecimalOrNull()?.signum() ?: 0) != 0 }
                ?.let { "费用 " + formatAmount(it, false, currency) }
        ).joinToString(" · "))
    }
}

@Composable
private fun ChartPlot(
    points: List<ProductChartPoint>, values: List<BigDecimal?>, costs: List<BigDecimal?>?, cursor: State<Int?>
) {
    val colors = LocalLedgerColors.current
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant
    val primaryInk = MaterialTheme.colorScheme.onSurface
    val gridColor = colors.heroDivider
    val surface = MaterialTheme.colorScheme.surface
    val profit = costs == null
    Spacer(Modifier.fillMaxWidth().height(if (profit) 104.dp else 168.dp).drawWithCache {
        val bounds = (values + (costs ?: listOf(BigDecimal.ZERO))).filterNotNull()
        val min = bounds.minOrNull() ?: BigDecimal.ZERO
        val range = (bounds.maxOrNull() ?: min) - min
        val pad = 6.dp.toPx()
        val height = size.height
        val width = size.width
        fun x(i: Int) = pad + (width - 2 * pad) * i / points.lastIndex
        fun y(v: BigDecimal): Float {
            val fraction = if (range.signum() == 0) .5f else (v - min).divide(range, MathContext.DECIMAL64).toFloat()
            return height - pad - (height - 2 * pad) * fraction
        }
        val baseline = if (profit) y(BigDecimal.ZERO) else height
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
        val stroke = Stroke(2.dp.toPx())
        val dashed = Stroke(1.5.dp.toPx(), pathEffect = dash)
        val label = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10.dp.toPx()
            color = neutral.toArgb()
            textAlign = android.graphics.Paint.Align.CENTER
        }
        fun coordinates(series: List<BigDecimal?>) = series.mapIndexed { i, v -> v?.let { Offset(x(i), y(it)) } }
        val dots = coordinates(values)
        val averages = costs?.let(::coordinates)
        fun paths(series: List<BigDecimal?>, coords: List<Offset?>) = buildChartSegments(series).map { indices ->
            val start = coords[indices.first()]!!
            val line = Path().apply {
                moveTo(start.x, start.y)
                indices.drop(1).forEach { i -> coords[i]!!.let { lineTo(it.x, it.y) } }
            }
            val fill = Path().apply {
                addPath(line)
                lineTo(x(indices.last()), baseline)
                lineTo(start.x, baseline)
                close()
            }
            Triple(line, fill, start.takeIf { indices.size == 1 })
        }
        val lines = paths(values, dots)
        val costLines = if (costs != null && averages != null) paths(costs, averages) else emptyList()
        val markers = if (profit) emptyList() else points.mapIndexedNotNull { i, point ->
            primaryEventBadge(point.events)?.let { i to it }
        }
        fun DrawScope.curve(ink: Color, below: Boolean = false) {
            val brush = Brush.verticalGradient(listOf(ink.copy(alpha = .24f), ink.copy(alpha = .015f)),
                startY = if (below) height else 0f, endY = baseline)
            lines.forEach { (line, fill, single) ->
                if (single != null) drawCircle(ink, 2.5.dp.toPx(), single)
                else {
                    drawPath(fill, brush)
                    drawPath(line, ink, style = stroke)
                }
            }
        }
        fun DrawScope.highlight(at: Offset, ink: Color) {
            drawCircle(surface, 5.dp.toPx(), at)
            drawCircle(ink, 3.5.dp.toPx(), at)
        }
        onDrawBehind {
            if (profit) {
                clipRect(bottom = baseline) { curve(colors.pnlPositive) }
                clipRect(top = baseline) { curve(colors.pnlNegative, true) }
                drawLine(neutral.copy(alpha = .6f), Offset(0f, baseline), Offset(width, baseline),
                    1.dp.toPx(), pathEffect = dash)
                drawContext.canvas.nativeCanvas.drawText("¥0", 9.dp.toPx(),
                    if (baseline < 14.dp.toPx()) baseline + 12.dp.toPx() else baseline - 3.dp.toPx(), label)
            } else {
                for (i in 1..3) {
                    val grid = height * i / 4
                    drawLine(gridColor, Offset(0f, grid), Offset(width, grid), 1.dp.toPx())
                }
                curve(primaryInk)
                costLines.forEach { (line, _, single) ->
                    if (single != null) drawCircle(colors.warn, 2.dp.toPx(), single)
                    else drawPath(line, colors.warn, style = dashed)
                }
                markers.forEach { (i, badge) ->
                    val at = dots[i] ?: averages?.get(i) ?: Offset(x(i), height - pad)
                    highlight(at, when (badge) {
                        "B" -> colors.info
                        "S" -> colors.pnlNegative
                        "D" -> colors.pnlPositive
                        else -> colors.warn
                    })
                    drawContext.canvas.nativeCanvas.drawText(badge, at.x.coerceIn(10.dp.toPx(), width - 10.dp.toPx()),
                        if (at.y < 20.dp.toPx()) at.y + 16.dp.toPx() else at.y - 7.dp.toPx(), label)
                }
            }
            cursor.value?.let { i ->
                drawLine(neutral, Offset(x(i), 0f), Offset(x(i), height), 1.dp.toPx(), pathEffect = dash)
                averages?.get(i)?.let { highlight(it, colors.warn) }
                dots[i]?.let { at ->
                    val ink = if (!profit) primaryInk else when (values[i]?.signum()) {
                        1 -> colors.pnlPositive
                        -1 -> colors.pnlNegative
                        else -> neutral
                    }
                    highlight(at, ink)
                }
            }
        }
    })
}
