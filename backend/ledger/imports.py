"""Build a read-only import plan. Only persist() attaches new objects to the session."""
import re
from collections import defaultdict
from dataclasses import dataclass

from pydantic import ValidationError
from sqlalchemy import select

from .calc import replay, today, trades_for
from .db import Account, Product, Trade
from .schema import AccountInput, ProductInput, TradeInput, hk_identity, validated_trade
from .workbook import ASSETS, HEADERS, MODES, TRADES

VALUES = ("quantity", "price", "amount", "fee", "ratio", "balance", "income", "income_mode")
LABELS = dict(zip(VALUES, HEADERS[9:17]), date="业务日期", platform="平台", name="名称", code="标的代码",
              currency="币种", market="市场", note="备注")


def enum_key(options, value, label):
    if options is ASSETS and value.lower() == "stock":
        return "us_stock"
    for key, caption in options.items():
        if value.lower() == key or value == caption:
            return key
    raise ValueError(f"{label}请填写{'、'.join(options.values())}")


def signature(t):
    return (t.date, t.kind, *(getattr(t, key) for key in VALUES))


@dataclass
class Item:
    account: Account
    product: Product
    trade: Trade
    row: dict


class ImportPlan:
    def __init__(self, db, ledger_id, source, skip_duplicates):
        self.ledger_id = ledger_id
        self.skip = skip_duplicates
        self.accounts = {}
        self.products = {(p.market, p.code): p for p in db.scalars(select(Product))}
        for a in db.scalars(select(Account).where(Account.ledger_id == ledger_id)):
            key = a.platform.strip(), a.name.strip()
            self.accounts[key] = None if key in self.accounts else a

        self.rows = []
        self.items = []
        groups = defaultdict(list)
        for n, raw, invalid in source:
            values = [v.strip() for v in raw]
            row = dict(row_number=n, date=values[7], platform=values[0], account_name=values[1],
                       kind=values[2], product_code=values[4], product_name=values[5], trade_kind=values[8],
                       summary="", is_duplicate=False, will_skip=False, warnings=[], errors=[])
            self.rows.append(row)
            try:
                if invalid:
                    raise ValueError("请将公式、无效数字或错误单元格改为实际值")
                if any(re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]|_x00(?:0[0-8bcef]|1[0-9a-f])_", v, re.I) for v in raw):
                    raise ValueError("请移除非法控制字符")
                item = self.parse(row, values)
                groups[item.account, item.product].append(item)
            except ValidationError as exc:
                for issue in exc.errors():
                    field = ".".join(map(str, issue["loc"]))
                    label = LABELS.get(field, field)
                    msg = issue["msg"].removeprefix("Value error, ") if issue["type"] == "value_error" else "格式或长度不正确"
                    row["errors"].append(f"{label}：{msg}" if label else msg)
            except ValueError as exc:
                row["errors"].append(str(exc))

        for (account, product), group in groups.items():
            history = trades_for(db, account.id, product.id) if account.id and product.id else []
            self.check_group(db, product, history, group)
        self.items.sort(key=lambda i: (i.trade.date, i.row["row_number"]))
        for row in self.rows:
            row["status"] = "error" if row["errors"] else "warning" if row["warnings"] else "ok"
        self.pending = [i for i in self.items if not i.row["errors"]]
        self.new_accounts = list(dict.fromkeys(i.account for i in self.pending if not i.account.id))
        self.new_products = list(dict.fromkeys(i.product for i in self.pending if not i.product.id))

    def parse(self, row, v):
        account_data = AccountInput(platform=v[0], name=v[1])
        key = (account_data.platform, account_data.name)
        new_account = key not in self.accounts
        account = Account(ledger_id=self.ledger_id, **account_data.model_dump()) if new_account else self.accounts[key]
        if account is None:
            raise ValueError("同一平台有多个同名账户，无法唯一匹配，请先核对账本")

        if account.archived:
            raise ValueError("投资账户已归档，请先在设置中恢复")
        kind = row["kind"] = enum_key(ASSETS, v[2], "资产类别")
        us_stock = kind == "us_stock"
        market = v[3].upper() or ("" if us_stock else "HK" if kind == "hk_stock" else "FUND")
        currency = v[6].upper() or ("USD" if us_stock else "HKD" if kind == "hk_stock" else "CNY")
        code = "".join(v[4].split()).upper()
        if kind == "hk_stock":
            market, code = hk_identity(market, code)
        elif not us_stock and re.fullmatch("[0-9]{1,5}", code):
            code = code.zfill(6)
            row["warnings"].append(f"基金代码已补前导零为 {code}，请核对")
        row["product_code"] = code
        if not code or not market:
            raise ValueError("请填写标的代码，美股还须填写市场")
        product = self.products.get((market, code))
        if product:
            if (product.kind, product.currency) != (kind, currency):
                raise ValueError("资产类别或币种与同一标的冲突")
            if not product.id and v[5] and v[5] != product.name:
                raise ValueError("表格内同一标的名称冲突")
        if not v[5] and (not product or not product.id):
            raise ValueError("新建标的须填写标的名称")
        name = product.name if product else v[5]
        checked = ProductInput(kind=kind, market=market, code=code, name=name, currency=currency)
        new_product = product is None
        if new_product:
            product = Product(**checked.model_dump())
        row["product_name"] = name

        trade_kind = row["trade_kind"] = enum_key(TRADES, v[8], "交易类型")
        values = {k: value for k, value in zip(VALUES, v[9:17]) if value}
        if v[16]:
            values["income_mode"] = enum_key(MODES, v[16], "收益口径")
        # IDs are placeholders for detached records until persist() flushes the dictionaries.
        match = re.fullmatch(r"([0-9]{4})([-/])([0-9]{1,2})\2([0-9]{1,2})", v[7])
        day = f"{match.group(1)}-{int(match.group(3)):02d}-{int(match.group(4)):02d}" if match else v[7]
        data = TradeInput(account_id=account.id or 1, product_id=product.id or 1,
                          date=day, kind=trade_kind, note=v[17], **values)
        trade = Trade(**validated_trade(data, product))
        if new_account:
            self.accounts[key] = account
        if new_product:
            self.products[market, code] = product
        row["date"] = data.date.isoformat()
        row["summary"] = " · ".join(f"{LABELS[k]} {MODES.get(val, val)}" for k, val in values.items())
        return Item(account, product, trade, row)

    def check_group(self, db, product, history, group):
        existing = {signature(t) for t in history}
        seen = {}
        incoming = {}
        for item in group:
            row = item.row
            key = signature(item.trade)
            if key in existing:
                row["warnings"].append("疑似与已有交易重复")
            if key in seen:
                row["warnings"].append(f"疑似与表格第 {seen[key]} 行重复")
            row["is_duplicate"] = key in existing or key in seen
            seen.setdefault(key, row["row_number"])
            row["will_skip"] = self.skip and row["is_duplicate"]
            if not row["will_skip"]:
                incoming[item.trade] = row
                self.items.append(item)
        if not incoming:
            return
        # Stable sort keeps persisted IDs first on the same day, then worksheet order.
        timeline = sorted([*history, *incoming], key=lambda t: t.date)

        def oversell(trade):
            reason = "卖出份额超过可用持仓"
            if trade in incoming:
                incoming[trade]["errors"].append(reason)
            else:
                for t, row in incoming.items():
                    if t.date < trade.date and (t.kind == "sell" or (t.kind == "split" and t.ratio < 1)):
                        row["errors"].append(f"影响已有交易 {trade.id}（{trade.date}）：{reason}")

        replay(db, product, timeline, today(), on_oversell=oversell)

    def preview(self):
        total = len(self.rows)
        errors = sum(bool(r["errors"]) for r in self.rows)
        summary = dict(total_rows=total, valid_rows=total - errors, importable_rows=len(self.pending),
                       error_rows=errors, duplicate_rows=sum(r["is_duplicate"] for r in self.rows),
                       warning_rows=sum(bool(r["warnings"]) for r in self.rows),
                       new_account_count=len(self.new_accounts), new_product_count=len(self.new_products))
        return dict(can_commit=not errors and bool(self.pending), skip_duplicates=self.skip, summary=summary,
                    new_accounts=[dict(name=a.name, platform=a.platform) for a in self.new_accounts],
                    new_products=[dict(kind=p.kind, market=p.market, code=p.code, name=p.name, currency=p.currency)
                                  for p in self.new_products], rows=self.rows)

    def persist(self, db):
        db.add_all([*self.new_accounts, *self.new_products])
        db.flush()
        affected = {}
        for item in self.pending:
            t = item.trade
            t.account_id, t.product_id = item.account.id, item.product.id
            affected.setdefault((t.account_id, t.product_id), t.date)
            db.add(t)
        return affected

    def result(self):
        return dict(created_accounts=len(self.new_accounts), created_products=len(self.new_products),
                    imported_trades=len(self.pending), skipped_duplicates=sum(r["will_skip"] for r in self.rows))
