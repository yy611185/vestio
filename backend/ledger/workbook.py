"""Vestio import workbook layout and bounded XLSX reader."""
from datetime import date
from decimal import Decimal, InvalidOperation
from io import BytesIO
from zipfile import ZipFile

from fastapi import HTTPException
from openpyxl import Workbook, load_workbook
from openpyxl.styles import Font, PatternFill
from openpyxl.utils import get_column_letter
from openpyxl.worksheet._reader import WorkSheetParser
from openpyxl.worksheet.datavalidation import DataValidation
from sqlalchemy import select

from .db import Account, Product

HEADERS = ("平台*", "账户名称*", "资产类别*", "市场", "标的代码*", "标的名称", "币种", "业务日期*",
           "交易类型*", "份额", "原币单价", "原币金额", "原币费用/税费", "拆股比例", "货基余额(CNY)",
           "货基收益(CNY)", "收益口径", "备注")
ASSETS = dict(us_stock="美股", hk_stock="港股", fund="普通公募", qdii="QDII", money="货币基金")
TRADES = dict(opening="期初持仓", buy="买入", sell="卖出", dividend="分红", reinvest="分红再投",
              split="拆股", money_update="货基更新")
MODES = dict(incremental="增量", cumulative="累计")
LIMIT = 5 * 1024**2


def heading(sheet, values):
    sheet.append(values)
    sheet.row_dimensions[sheet.max_row].height = 25
    for cell in sheet[sheet.max_row]:
        cell.font = Font(name="Arial", bold=True, color="FFFFFF")
        cell.fill = PatternFill("solid", fgColor="202630")


def template(db, ledger_id):
    book = Workbook()
    entry = book.active
    entry.title = "交易导入"
    guide = book.create_sheet("填写说明与示例")
    lookup = book.create_sheet("账本字典参考")
    for sheet in book:
        sheet.freeze_panes = "A2"
        sheet.sheet_format.defaultRowHeight = 21
        for i in range(1, 19):
            sheet.column_dimensions[get_column_letter(i)].width = 24 if i in (2, 6, 18) else 18
    heading(entry, HEADERS)
    for col in "EH":
        entry.column_dimensions[col].number_format = "@"
        for n in range(2, 2002):
            entry[f"{col}{n}"].number_format = "@"
    for col, options in (("C", ASSETS), ("I", TRADES), ("Q", MODES)):
        rule = DataValidation(type="list", formula1='"' + ",".join(options.values()) + '"',
                              allow_blank=True, showErrorMessage=True, error="请选择列表中的值")
        entry.add_data_validation(rule)
        rule.add(f"{col}2:{col}2001")

    heading(guide, ["维序 Vestio", "填写说明"])
    for label, hint in [
        ("交易导入", "从第 2 行填写，* 为必填。仅导入第一张交易导入表，最多 2,000 行、5 MB。同日多笔交易请按发生先后从上到下排列。"),
        ("标的代码", "保留文本格式，基金代码为六位数字。新标的必填名称。美股必填市场，默认 USD，港股默认 HK、HKD（00700 或 0700.HK），基金默认 FUND、CNY。"),
        ("日期与数字", "使用 YYYY-MM-DD 或 YYYY/MM/DD。高精度数字请用文本保存。不填公式，不适用的字段留空，备注选填。"),
        ("期初持仓", "填写份额，原币单价与原币金额（总成本）二选一，可填费用。"),
        ("买入", "填写份额、原币单价，可填费用。"),
        ("卖出", "填写份额、原币单价，可填费用，不能超过可用持仓。"),
        ("分红", "填写原币金额，可填税费，税费不能超过分红。"),
        ("分红再投", "填写原币金额、再投份额，可填税费，税费不能超过分红。"),
        ("拆股", "仅限美股和港股。填写拆股比例，例如 1 拆 2 填 2。"),
        ("货基更新", "仅限货币基金。填写余额、收益及收益口径（增量或累计）。"),
    ]:
        guide.append([label, hint])
        guide.merge_cells(start_row=guide.max_row, end_row=guide.max_row, start_column=2, end_column=10)
    heading(guide, HEADERS)
    for asset, market, code, name, currency, values in [
        ("美股", "NASDAQ", "AAPL", "苹果", "USD", ["买入", 10, "185.25", None, "1.5"]),
        ("港股", "HK", "00700", "腾讯控股", "HKD", ["买入", 100, "300.12", None, "10"]),
        ("普通公募", "FUND", "000001", "示例公募", "CNY", ["期初持仓", 500, None, "600"]),
        ("QDII", "FUND", "014978", "示例海外基金", "CNY", ["买入", 100, "1.2345"]),
        ("货币基金", "FUND", "000198", "示例货基", "CNY", ["货基更新", *([None] * 5), "8000", "1.26", "增量"]),
    ]:
        guide.append(["示例平台", "投资账户", asset, market, code, name, currency, "2025-01-02", *values])
    heading(lookup, ["平台", "账户名称", "账户状态", "资产类别", "市场", "代码", "名称", "币种"])
    accounts = db.scalars(select(Account).where(Account.ledger_id == ledger_id).order_by(Account.id))
    for n, account in enumerate(accounts, 2):
        status = "已归档（不可导入）" if account.archived else "可用"
        for i, v in enumerate((account.platform, account.name, status), 1):
            lookup.cell(n, i, v).data_type = "s"
    for n, p in enumerate(db.scalars(select(Product).order_by(Product.id)), 2):
        for i, v in enumerate((ASSETS[p.kind], p.market, p.code, p.name, p.currency), 4):
            lookup.cell(n, i, v).data_type = "s"
    output = BytesIO()
    book.save(output)
    return output.getvalue()


class DecimalSheetParser(WorkSheetParser):
    """Preserve OOXML numeric literals before openpyxl converts them to floats."""

    def parse_cell(self, element):
        numeric = element.get("t", "n") == "n" and int(element.get("s", 0)) not in self.date_formats
        if numeric:
            element.set("t", "str")
        cell = super().parse_cell(element)
        value = cell["value"]
        if numeric and value is not None and cell["data_type"] != "f":
            try:
                number = Decimal(value)
                if number.is_finite() and number == 0:
                    number = Decimal(0)
                # Bound expansion of scientific notation before formatting untrusted inputs.
                if number.is_finite() and -24 <= number.as_tuple().exponent <= 30:
                    if cell["column"] == 5 and number == number.to_integral_value():
                        number = number.to_integral_value()
                    cell["value"] = format(number, "f")
                else:
                    cell["data_type"] = "e"
            except InvalidOperation:
                cell["data_type"] = "e"
        return cell


def read_rows(sheet):
    # Use the streaming parser directly to keep sparse row numbers and decimal precision.
    result = []
    previous = 0
    header = False
    with sheet._get_source() as source:
        parser = DecimalSheetParser(source, sheet._shared_strings, epoch=sheet.parent.epoch,
                                    date_formats=sheet.parent._date_formats)
        for n, cells in parser.parse():
            if n <= previous or n > 1048576:
                raise HTTPException(422, "工作表行号异常，请重新保存文件")
            previous = n
            values = [""] * len(HEADERS)
            invalid = False
            for cell in cells:
                col, value = cell["column"], cell["value"]
                if value is None:
                    continue
                if not 1 <= col <= len(values):
                    raise HTTPException(422, f"第 {n} 行存在模板以外的数据列")
                invalid |= cell["data_type"] in ("f", "e")
                values[col - 1] = value.strftime("%Y-%m-%d") if isinstance(value, date) else str(value)
            if n == 1:
                header = True
                if tuple(v.strip() for v in values) != HEADERS:
                    raise HTTPException(422, "表头与模板不一致，请保留模板原始列名和顺序")
                continue
            if not any(v.strip() for v in values):
                continue
            if len(result) >= 2000:
                raise HTTPException(422, "有效数据不能超过 2,000 行")
            result.append((n, values, invalid))
    if not header:
        raise HTTPException(422, "缺少模板首行表头")
    return result


def read_upload(file):
    raw = file.file.read(LIMIT + 1)
    if len(raw) > LIMIT:
        raise HTTPException(413, "文件不能超过 5 MB")
    if not (file.filename or "").lower().endswith(".xlsx"):
        raise HTTPException(422, "请选择 .xlsx 文件")
    try:
        with ZipFile(BytesIO(raw)) as archive:
            if sum(item.file_size for item in archive.infolist()) > 64 * 1024**2:
                raise HTTPException(422, "工作簿解压后过大，请拆分文件")
        book = load_workbook(BytesIO(raw), read_only=True, keep_links=False)
        try:
            if "交易导入" not in book.sheetnames:
                raise HTTPException(422, "缺少「交易导入」工作表，请下载专属模板")
            return read_rows(book["交易导入"])
        finally:
            book.close()
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(422, "无法读取 Excel，请检查文件格式和内容，移除非法控制字符后重试") from exc
