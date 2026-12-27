"""Spreadsheet safety and download headers."""
import csv
import io
from urllib.parse import quote

from fastapi import Response
from openpyxl import Workbook


def attachment(filename, label):
    return {"Content-Disposition": f"""attachment; filename="{filename}"; filename*=UTF-8''{quote(label)}"""}


def spreadsheet_text(value):
    if isinstance(value, str) and value.lstrip().lstrip("\ufeff").lstrip().startswith(("=", "+", "-", "@", "＝", "＋", "－", "＠")):
        from decimal import Decimal, InvalidOperation
        try:
            if Decimal(value).is_finite():
                return value
        except InvalidOperation:
            pass
        return "'" + value
    return value


TRADE_COLUMNS = ("id", "date", "account_id", "product_id", "kind", "currency", "quantity", "price",
                 "amount", "fee", "ratio", "balance", "income", "income_mode", "fx_rate", "cash", "cash_cny",
                 "realized", "realized_cny", "note")
POSITION_COLUMNS = ("account_id", "account_name", "product_id", "code", "currency", "quantity",
                    "cost", "cost_cny", "market_value", "market_value_cny", "realized", "realized_cny",
                    "unrealized", "unrealized_cny", "dividends", "dividends_cny", "total_pnl", "total_pnl_cny")


def render_export(format, trades, report):
    if format == "csv":
        output = io.StringIO(newline="")
        writer = csv.writer(output)
        writer.writerow(TRADE_COLUMNS)
        writer.writerows([spreadsheet_text(row[key]) for key in TRADE_COLUMNS] for row in trades)
        return Response(output.getvalue().encode("utf-8-sig"), media_type="text/csv",
                        headers=attachment("trades.csv", "交易.csv"))
    book = Workbook()
    sheet = book.active
    sheet.title = "持仓"
    sheet.append(POSITION_COLUMNS)
    for product in report["positions"]:
        for account in product["accounts"]:
            row = product | account
            sheet.append([spreadsheet_text(row[key]) for key in POSITION_COLUMNS])
    sheet = book.create_sheet("交易")
    sheet.append(TRADE_COLUMNS)
    for row in trades:
        sheet.append([spreadsheet_text(row[key]) for key in TRADE_COLUMNS])
    output = io.BytesIO()
    book.save(output)
    return Response(output.getvalue(), media_type="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    headers=attachment("ledger.xlsx", "维序 Vestio.xlsx"))
