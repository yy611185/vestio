"""Aggregate-only views over the caller's authorized ledger IDs."""
from collections import defaultdict
from decimal import Decimal, localcontext

from .analysis import analysis
from .calc import ZERO, add, portfolio, today, wire
from .cash import cash_summary

LABELS = {"us_stock": "美股", "hk_stock": "港股", "fund": "基金", "qdii": "QDII",
          "money": "货币基金", "cash": "现金"}


def advanced_analysis(db, ids, benchmark):
    with localcontext() as ctx:
        ctx.prec = 180
        return wire(_metrics(db, ids, benchmark))


def _metrics(db, ids, benchmark):
    day = today()
    book = portfolio(db, ids)
    totals = book["totals"]
    assets = totals["net_assets_cny"]
    history = analysis(db, ids, benchmark)
    days = history["days"]
    stale = any(row["stale"] for row in days)
    currencies = defaultdict(lambda: ZERO)
    kinds = defaultdict(lambda: ZERO)
    gains = defaultdict(lambda: ZERO)
    for p in book["positions"]:
        for group, key in ((currencies, p["currency"]), (kinds, p["kind"])):
            group[key] = add(group[key], p["market_value_cny"])
        stale |= any(a[field]["status"] == "stale_fallback"
                     for a in p["accounts"] for field in ("valuation", "fx"))
    for p in book["positions"] + book["closed_positions"]:
        gains[p["kind"]] = add(gains[p["kind"]], p["total_pnl_cny"])
    for pocket in cash_summary(db, ids, day)["balances"]:
        if pocket["amount"]:
            currency = pocket["currency"]
            currencies[currency] = add(currencies[currency], pocket["amount_cny"])
            stale |= pocket["fx"]["status"] == "stale_fallback"
    if totals["cash_cny"] != ZERO:
        kinds["cash"] = totals["cash_cny"]
    if totals["cash_income_cny"] != ZERO:
        gains["cash"] = totals["cash_income_cny"]

    def weights(values):
        return {key: dict(value_cny=v, weight=v / assets if assets and assets > ZERO and v is not None else None)
                for key, v in sorted(values.items())}

    allocation = weights(kinds)
    concentration = None
    if assets and assets > ZERO and allocation:
        largest = max(allocation, key=lambda k: allocation[k]["value_cny"])
        concentration = dict(kind=largest, weight=allocation[largest]["weight"])
    return dict(ledger_ids=ids, start_date=days[0]["date"] if days else None, as_of=day,
                net_assets_cny=assets, net_pnl_cny=totals["net_pnl_cny"],
                currency_exposure=weights(currencies), allocation=allocation,
                concentration=concentration, pnl_contribution=dict(gains), stale=stale,
                benchmark_annual_percent=benchmark,
                **{key: history[key] for key in ("twr", "xirr", "drawdown", "benchmark", "excess")},
                notes=[
                    "自首笔记录至今。资产与盈亏按最新可用估值折算为人民币，盈亏贡献含清仓及现金净收入。",
                    "币种按计价币种归类，含现金，不穿透底层资产。权重以净资产为分母，净资产非正或不全时不计算。",
                    "时间加权收益与最大回撤按每日净值计算。基准按固定年化率和实际天数复利折算，超额收益为两者之差。"
                ])


def build_report(db, ids, benchmark):
    data = advanced_analysis(db, ids, benchmark)

    def show(value, percent=False):
        if value is None:
            return "暂无数据"
        return format(Decimal(value), ".2%" if percent else ",.2f") + ("" if percent else " 元")

    top = data["concentration"]
    largest = f"{LABELS[top['kind']]} {show(top['weight'], True)}" if top else "暂无数据"
    exposure = "、".join(f"{c} {show(row['value_cny'])}" for c, row in data["currency_exposure"].items())
    gains = "、".join(f"{LABELS[k]} {show(v)}" for k, v in data["pnl_contribution"].items())
    lines = [
        f"投资报告（{data['start_date'] or '暂无记录'} 至 {data['as_of']}）",
        f"净资产 {show(data['net_assets_cny'])}，累计盈亏 {show(data['net_pnl_cny'])}。",
        f"计价币种敞口为 {exposure or '无'}。占比最高的资产类别为 {largest}。",
        f"各类盈亏贡献为 {gains or '无'}。",
        f"时间加权收益率 {show(data['twr'], True)}，最大回撤 {show(data['drawdown'], True)}。",
        f"年化 {benchmark}% 的同期基准收益率 {show(data['benchmark'], True)}，超额收益率 {show(data['excess'], True)}。",
    ]
    if data["stale"]:
        lines.append("期间部分估值或汇率沿用了此前的有效值。")
    return data | {"report": "\n".join(lines + data["notes"])}
