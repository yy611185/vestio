package com.example.myapplication.data

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun safeSpreadsheetText(field: String?): String {
    val raw = field.orEmpty()
    val lead = raw.trimStart().trimStart('\uFEFF').trimStart().firstOrNull()
    return if (lead in listOf('=', '+', '-', '@', '＝', '＋', '－', '＠') && exactDecimal(raw) == null) "'$raw" else raw
}

internal fun exportDemo(
    format: ExportFormat, positions: List<Position>, trades: List<Trade>
): ByteArray {
    val transactions = listOf(listOf("id", "date", "account_id", "product_id", "kind", "currency",
        "quantity", "price", "amount", "fee", "ratio", "balance", "income", "income_mode",
        "fx_rate", "cash", "cash_cny", "realized", "realized_cny", "note")) + trades.map {
        val input = it.input
        listOf(it.id.toString(), input.date, input.account_id.toString(), input.product_id.toString(),
            input.kind.name, it.currency, input.quantity, input.price, input.amount, input.fee,
            input.ratio, input.balance, input.income, input.income_mode, it.fx_rate, it.cash,
            it.cash_cny, it.realized, it.realized_cny, input.note)
    }
    if (format == ExportFormat.Csv) return transactions.joinToString("\r\n", prefix = "\uFEFF", postfix = "\r\n") { row ->
        row.joinToString(",") { field ->
            val safe = safeSpreadsheetText(field)
            "\"" + safe.replace("\"", "\"\"") + "\""
        }
    }.toByteArray()

    val holdings = listOf(listOf("account_id", "account_name", "product_id", "code", "currency", "quantity",
        "cost", "cost_cny", "market_value", "market_value_cny", "realized", "realized_cny",
        "unrealized", "unrealized_cny", "dividends", "dividends_cny", "total_pnl", "total_pnl_cny")) +
        positions.flatMap { position ->
        position.accounts.map { account ->
            val amount = account.metrics
            listOf(account.account_id.toString(), account.account_name, position.product_id.toString(),
                position.code, position.currency, amount.quantity, amount.cost, amount.cost_cny,
                amount.market_value, amount.market_value_cny, amount.realized, amount.realized_cny,
                amount.unrealized, amount.unrealized_cny, amount.dividends, amount.dividends_cny,
                amount.total_pnl, amount.total_pnl_cny)
        }
    }
    return xlsx(holdings, transactions)
}

private fun xlsx(holdings: List<List<String?>>, transactions: List<List<String?>>): ByteArray {
    val output = ByteArrayOutputStream()
    val spreadsheet = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    val relationship = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    val packageRelationship = "http://schemas.openxmlformats.org/package/2006/relationships"
    ZipOutputStream(output).use { zip ->
        fun file(path: String, xml: String) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(xml.toByteArray())
            zip.closeEntry()
        }
        file("[Content_Types].xml", """
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
              <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
              <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
            </Types>
        """.trimIndent())
        file("_rels/.rels", """
            <Relationships xmlns="$packageRelationship">
              <Relationship Id="rId1" Type="$relationship/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>
        """.trimIndent())
        file("xl/workbook.xml", """
            <workbook xmlns="$spreadsheet" xmlns:r="$relationship">
              <sheets><sheet name="持仓" sheetId="1" r:id="rId1"/><sheet name="交易" sheetId="2" r:id="rId2"/></sheets>
            </workbook>
        """.trimIndent())
        file("xl/_rels/workbook.xml.rels", """
            <Relationships xmlns="$packageRelationship">
              <Relationship Id="rId1" Type="$relationship/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="$relationship/worksheet" Target="worksheets/sheet2.xml"/>
            </Relationships>
        """.trimIndent())
        listOf(holdings, transactions).forEachIndexed { index, rows ->
            file("xl/worksheets/sheet${index + 1}.xml", buildString {
                append("<worksheet xmlns=\"$spreadsheet\"><sheetData>")
                rows.forEach { row ->
                    append("<row>")
                    row.forEach { value ->
                        val escaped = safeSpreadsheetText(value).filter { it >= ' ' || it in "\t\n\r" }
                            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                        append("<c t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(escaped).append("</t></is></c>")
                    }
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            })
        }
    }
    return output.toByteArray()
}
