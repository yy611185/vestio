from io import BytesIO
from urllib.parse import unquote
from zipfile import ZipFile

import pytest
from openpyxl import Workbook, load_workbook

from ledger import api
from ledger.calc import today
from ledger.workbook import HEADERS, LIMIT
from test_ledger import amounts, check, fx


def xlsx(*rows):
    book = Workbook()
    sheet = book.active
    sheet.title = "交易导入"
    sheet.append(HEADERS)
    for row in rows:
        sheet.append(row)
    out = BytesIO()
    book.save(out)
    return out.getvalue()


def send(fx, data, action="preview", skip=False):
    form = {"skip_duplicates": str(skip)}
    if action == "commit":
        form["preview_id"] = check(send(fx, data, skip=skip)).get("preview_id", "")
    return fx.ledger_call("POST", "/import/" + action, files={"file": ("a.xlsx", data)}, data=form)


def stock(*values, day=None):
    return [" IBKR ", "IBKR", "美股", "nasdaq", " aaPl ", "苹果", None, day or today(), *values]


def test_template_and_access(fx):
    fx.product("fund", "000001")
    result = fx.ledger_call("GET", "/import/template")
    assert "维序Vestio_批量导入模板.xlsx" in unquote(result.headers["content-disposition"])
    book = load_workbook(BytesIO(result.content))
    assert book.sheetnames == ["交易导入", "填写说明与示例", "账本字典参考"]
    sheet, guide, lookup = book.worksheets
    assert sheet.freeze_panes == "A2" and len(sheet.data_validations.dataValidation) == 3
    assert tuple(c.value for c in sheet[1]) == HEADERS
    assert all(c.value is None for c in sheet[2])
    assert sheet["E2"].number_format == sheet["H2"].number_format == "@"
    assert lookup["A2"].value == lookup["B2"].value == "IBKR"
    assert lookup["F2"].value == "000001"
    assert not check(send(fx, result.content))["can_commit"]
    examples = list(guide.values)[-5:]
    assert check(send(fx, xlsx(*examples)))["summary"]["valid_rows"] == 5
    viewer = fx.register("viewer", check(fx.ledger_call("POST", "/invites"), 201)["invite"])
    for action in ("template", "preview", "commit"):
        method = "GET" if action == "template" else "POST"
        kwargs = {} if method == "GET" else {"files": {"file": ("a.xlsx", b"bad")}}
        assert fx.ledger_call(method, "/import/" + action, user=viewer).status_code == 403
        for prefix in (f"/ledgers/{fx.ledger}", "/family", "/ledgers/family"):
            assert fx.call(method, prefix + "/import/" + action, user=viewer, **kwargs).status_code == 403


def test_reuse_and_skip_replays(fx):
    product = fx.product("us_stock", "AAPL")
    fx.add(product, "buy", 5, quantity="1", price="0.10")
    buy = stock("买入", 1, 0.1)
    data = xlsx(buy, [], buy, stock("sell", 2, "0.30"))
    result = check(send(fx, data))
    assert result["can_commit"] and result["summary"]["duplicate_rows"] == 2
    assert "已有交易" in result["rows"][0]["warnings"][0]
    assert "第 2 行" in result["rows"][1]["warnings"][1]
    assert result["rows"][0]["product_name"] == "AAPL"
    assert not result["new_products"] and not result["new_accounts"]
    skipped = check(send(fx, data, skip=True))
    assert skipped["rows"][0]["will_skip"]
    assert not skipped["can_commit"] and skipped["rows"][2]["row_number"] == 5
    assert "卖出份额超过" in skipped["rows"][2]["errors"][0]
    assert send(fx, data, "commit", True).status_code == 422
    amounts(fx.report()["positions"][0], quantity=1)
    data = xlsx(buy, stock("buy", 2, "0.123456789012345678901234"))
    assert check(send(fx, data, "commit", True))["skipped_duplicates"] == 1
    amounts(fx.report()["positions"][0], quantity=3, cost="0.346913578024691357802468")
    assert check(fx.call("GET", "/products"))[0]["name"] == "AAPL"
    assert not check(send(fx, data, skip=True))["can_commit"]


def test_multi_asset_rebuild(fx):
    for market, code, kind, value in [("US", "AAPL", "price", "40"), ("FX", "USD", "fx", "7"),
                                       ("FUND", "014978", "nav", "5")]:
        fx.quote(market, code, kind, 5, value)
    fund = ["基金平台", "长期", "普通公募", None, 14978, "基金", None, str(today()).replace("-", "/")]
    money = ["基金平台", "长期", "money", None, "000198", "货基", "CNY", today(), "货基更新", *([None]*5)]
    data = xlsx(stock("buy", 2, 20), stock("期初持仓", 3, None, 30, day=fx.days[4]),
                stock("卖出", 4, 30, None, 1), stock("拆股", None, None, None, None, 2),
                stock("分红", None, None, 5, 1), stock("分红再投", 1, None, 3),
                fund + ["买入", 10, 1], fund + ["buy", 10, 3], fund + ["sell", 5, 4],
                money + [100, 3, "累计"], money + [101, 1, "incremental"],
                ["基金平台", "长期", "QDII", None, "000002", "海外", None, today(), "buy", 5, 2])
    preview = check(send(fx, data))
    assert preview["can_commit"] and preview["summary"]["warning_rows"] == 3
    assert "014978" in preview["rows"][6]["warnings"][0]
    assert not check(fx.call("GET", "/products"))
    assert len(check(fx.ledger_call("GET", "/accounts"))) == 1
    assert check(send(fx, data, "commit")) == dict(created_accounts=1, created_products=4,
                                                   imported_trades=12, skipped_duplicates=0)
    positions = {p["code"]: p for p in fx.report()["positions"]}
    amounts(positions["AAPL"], quantity=3, cost=23, realized=69, dividends=7, total_pnl=173)
    amounts(positions["014978"], quantity=15, cost=30, realized=10, total_pnl=55)
    amounts(positions["000198"], market_value=101, total_pnl=4)
    amounts(positions["000002"], quantity=5, cost=10)
    before = check(fx.ledger_call("GET", "/snapshots", params={"date": str(fx.days[4])}))
    amounts(before[0]["data"], cost=30, quantity=3)
    assert len(check(fx.ledger_call("GET", "/snapshots", params={"date": str(today())}))) == 4


def test_historical_conflict_and_same_day(fx):
    product = fx.product("us_stock", "AAPL")
    fx.add(product, "buy", 1, quantity="1", price="1")
    fx.add(product, "sell", 4, quantity="1", price="2")
    result = check(send(fx, xlsx(stock("sell", 1, 2, day=fx.days[3]))))
    assert "已有交易" in result["rows"][0]["errors"][0]
    result = check(send(fx, xlsx(stock("sell", 1, 2), stock("buy", 1, 1))))
    assert result["rows"][0]["status"] == "error"


def test_archive_during_workbook_parse_invalidates_import(fx, monkeypatch):
    check(fx.call("POST", "/ledgers", json={"name": "备用"}), 201)
    data = xlsx(stock("buy", 1, 2))
    token = check(send(fx, data))["preview_id"]
    original = api.import_source

    def archive_while_parsing(*args):
        result = original(*args)
        check(fx.ledger_call("POST", "/manage", json={"action": "archive"}))
        return result

    monkeypatch.setattr(api, "import_source", archive_while_parsing)
    check(send(fx, data), 404)
    check(fx.ledger_call("POST", "/manage", json={"action": "restore"}))
    check(fx.ledger_call("POST", "/import/commit", files={"file": ("a.xlsx", data)},
                         data={"preview_id": token}), 404)
    check(fx.ledger_call("POST", "/manage", json={"action": "restore"}))
    assert not check(fx.ledger_call("GET", "/trades"))


def test_rollback_after_rebuild(fx, monkeypatch):
    original = api.rebuild_positions

    def fail_after_flush(db, affected):
        original(db, affected)
        db.flush()
        api.fail(422, "重算失败")

    monkeypatch.setattr(api, "rebuild_positions", fail_after_flush)
    data = xlsx(["新平台", "新账户", *stock("buy", 1, 10)[2:]])
    assert send(fx, data, "commit").status_code == 422
    assert not check(fx.call("GET", "/products"))
    assert len(check(fx.ledger_call("GET", "/accounts"))) == 1
    assert not check(fx.ledger_call("GET", "/trades"))
    assert not check(fx.ledger_call("GET", "/snapshots", params={"date": str(today())}))


def test_invalid_rows_and_limits(fx):
    good = stock("buy", 1, 2)
    invalid = [stock("buy", "NaN", 2), stock("sell", 1, "Inf"), stock("buy", "=1+1", 2),
               stock("buy", 1, 1, day="2024/01-01"), stock("buy", 1, 1, day="1899-01-01"), stock("buy", 1, 1, day="2999-01-01"),
               stock("opening", 1, 2, 3), stock("dividend", None, None, 1, 2),
               good[:5]+["不同名称"]+good[6:], good[:6]+["CNY"]+good[7:],
               ["平台", "账户", "货币基金", "", "000001", "货基", "", today(), "buy", 1, 2],
               ["平台", "账户", "QDII", "", "000002", "海外", "", today(), "split", *([None]*4), 2]]
    data = xlsx(good, *invalid)
    result = check(send(fx, data, "commit"), 422)["detail"]
    assert result["summary"]["error_rows"] == len(invalid)
    assert not check(fx.call("GET", "/products"))
    assert send(fx, b"x"*(LIMIT+1)).status_code == 413
    assert "2,000" in check(send(fx, xlsx(*([good]*2001))), 422)["detail"]
    assert send(fx, b"broken").status_code == 422


def test_raw_numeric_precision_and_sheet_conflicts(fx):
    exact = "12.123456789012345678901234"
    raw = xlsx(stock("buy", 1, 12345))
    out = BytesIO()
    with ZipFile(BytesIO(raw)) as source, ZipFile(out, "w") as target:
        for path in source.namelist():
            content = source.read(path)
            if path == "xl/worksheets/sheet1.xml":
                content = content.replace(b"<v>12345</v>", f"<v>{exact}</v>".encode())
            target.writestr(path, content)
    check(send(fx, out.getvalue(), "commit"))
    amounts(fx.report()["positions"][0], cost=exact)
    data = xlsx(["A", "B", "普通公募", "", "000123", "基金", "", today(), "buy", 1, 1],
                ["A", "B", "qdii", "", "000123", "基金", "", today(), "buy", 1, 1],
                stock("buy", 1, 1, None, 0, None, None, None, None, "note_x0001_"))
    preview = check(send(fx, data))
    assert "冲突" in preview["rows"][1]["errors"][0]
    assert "控制字符" in preview["rows"][2]["errors"][0]


def test_duplicate_account_is_ambiguous(fx):
    assert fx.ledger_call("POST", "/accounts", json={"name": "IBKR", "platform": "IBKR"}).status_code == 409
    # Simulate pre-migration data without the new unique index.
    from sqlalchemy import text
    from ledger.db import Account, write
    with fx.app.state.sessions() as db, write(db):
        db.execute(text("DROP INDEX uq_account_identity"))
        db.add(Account(ledger_id=fx.ledger, name="IBKR", platform="IBKR"))
    result = check(send(fx, xlsx(stock("buy", 1, 1))))
    assert not result["can_commit"]
    assert "同名账户" in result["rows"][0]["errors"][0]


def test_boundary_and_skip_all(fx):
    buy = stock("buy", 1, 1)
    data = xlsx([], *([buy] * 2000))
    preview = check(send(fx, data, skip=True))
    assert preview["summary"]["importable_rows"] == 1
    assert preview["summary"]["duplicate_rows"] == 1999
    assert preview["rows"][-1]["row_number"] == 2002
    assert check(send(fx, data, "commit", True))["skipped_duplicates"] == 1999
    assert send(fx, xlsx(buy), "commit", True).status_code == 422
    amounts(fx.report()["positions"][0], quantity=1)


def test_single_digit_date_and_error_row_isolation(fx):
    # Row 1 has an invalid negative price with wrong product name; Row 2 is valid with the real name and single-digit date
    bad = ["IBKR", "IBKR", "美股", "NASDAQ", "MSFT", "错误名称", "USD", "2025-1-5", "buy", 1, -10]
    good = ["IBKR", "IBKR", "美股", "NASDAQ", "MSFT", "微软", "USD", "2025-1-5", "buy", 1, 100]
    preview = check(send(fx, xlsx(bad, good)))
    assert preview["rows"][0]["status"] == "error"
    assert preview["rows"][1]["status"] == "ok"
    assert preview["rows"][1]["date"] == "2025-01-05"
    assert preview["rows"][1]["product_name"] == "微软"
