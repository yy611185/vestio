import os
import re
from concurrent.futures import ThreadPoolExecutor
from datetime import date, datetime, time, timezone
from decimal import Decimal, localcontext
from zoneinfo import ZoneInfo

import httpx
from sqlalchemy import select

from .db import Probe, Quote, now, utc

CN = ZoneInfo("Asia/Shanghai")
US = ZoneInfo("America/New_York")
BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
TARGETS = [
    ("HK", "00700", "price", "HKD"),
    ("US", "AAPL", "price", "USD"),
    ("FUND", "270002", "nav", "CNY"),
    ("FUND", "270048", "nav", "CNY"),
    ("FUND", "000179", "nav", "CNY"),
    ("FUND", "000198", "money_yield", "CNY"),
    ("FX", "HKD", "fx", "CNY"),
    ("FX", "USD", "fx", "CNY"),
]


def product_target(product):
    market = "US" if product.kind == "us_stock" else product.market
    kind = {"us_stock": "price", "hk_stock": "price", "fund": "nav",
            "qdii": "nav", "money": "money_yield"}[product.kind]
    return market, product.code, kind, product.currency


def decimal_json(response):
    import json
    response.raise_for_status()
    return json.loads(response.text, parse_float=Decimal)


def number(value, positive=True):
    if isinstance(value, float):
        raise ValueError("market number must be exact")
    result = Decimal(str(value).strip().replace("%", ""))
    if (not result.is_finite() or abs(result.adjusted()) > 30 or len(result.as_tuple().digits) > 54
            or (positive and result <= 0)):
        raise ValueError("invalid market value")
    return result


def timestamp(value):
    return datetime.fromtimestamp(value, timezone.utc)


def daily(day, tz=CN):
    return datetime.combine(date.fromisoformat(day), time(), tz)


def stock_session(t):
    local = t.astimezone(US)
    if local.weekday() >= 5:
        return "overnight"
    if time(4) <= local.time() < time(9, 30):
        return "premarket"
    if time(9, 30) <= local.time() <= time(16):
        return "regular"
    if time(16) < local.time() <= time(20):
        return "afterhours"
    return "overnight"


def alpaca(client, code):
    key, secret = os.getenv("APCA_API_KEY_ID"), os.getenv("APCA_API_SECRET_KEY")
    if not key or not secret:
        raise ValueError("Alpaca credentials missing")
    result = decimal_json(client.get(
        f"https://data.alpaca.markets/v2/stocks/{code}/trades/latest",
        params={"feed": "iex"}, headers={"APCA-API-KEY-ID": key, "APCA-API-SECRET-KEY": secret},
    ))["trade"]
    t = datetime.fromisoformat(result["t"])
    return number(result["p"]), None, t, t.astimezone(US).date(), stock_session(t), "Alpaca IEX"


def yahoo(client, code):
    symbol = code.replace(".", "-")
    chart = decimal_json(client.get(
        f"https://query1.finance.yahoo.com/v8/finance/chart/{symbol}",
        params={"range": "5d", "interval": "5m", "includePrePost": "true"},
    ))["chart"]["result"][0]
    closes = chart["indicators"]["quote"][0]["close"]
    observations = [(timestamp(t), c) for t, c in zip(chart["timestamp"], closes) if c is not None]
    t, value = observations[-1]
    coverage = ",".join(sorted({stock_session(t) for t, _ in observations}))
    return number(value), None, t, t.astimezone(US).date(), stock_session(t), "Yahoo Finance 5m", coverage


def nasdaq_rows(client, code, assetclass=None, **params):
    candidates = (assetclass,) if assetclass else ("stocks", "etf")
    for assetclass in candidates:
        response = client.get(
            f"https://api.nasdaq.com/api/quote/{code}/historical",
            params=dict(assetclass=assetclass, **params),
            headers={"Accept": "application/json", "Origin": "https://www.nasdaq.com"},
        )
        if response.status_code in (400, 404) and len(candidates) > 1 and assetclass == "stocks":
            continue
        data = decimal_json(response).get("data") or {}
        rows = (data.get("tradesTable") or {}).get("rows")
        if rows:
            return rows, assetclass
    return [], None


def nasdaq_close(client, code):
    rows, _ = nasdaq_rows(client, code, limit=10)
    row = rows[0]
    day = datetime.strptime(row["date"], "%m/%d/%Y").date()
    t = datetime.combine(day, time(16), US)
    return number(row["close"].replace("$", "").replace(",", "")), None, t, day, "regular_close", "Nasdaq historical close"


def eastmoney(client, code, kind):
    result = decimal_json(client.get(
        "https://api.fund.eastmoney.com/f10/lsjz",
        params={"fundCode": code, "pageIndex": 1, "pageSize": 10},
        headers={"Referer": f"https://fundf10.eastmoney.com/jjjz_{code}.html"},
    ))["Data"]["LSJZList"]
    for row in sorted(result, key=lambda row: row["FSRQ"], reverse=True):
        try:
            value = number(row["DWJZ"], positive=kind != "money_yield")
            annual = number(row["LJJZ"], False) if kind == "money_yield" else None
            t = daily(row["FSRQ"])
            return value, annual, t, t.date(), kind, "Eastmoney Fund F10"
        except (ValueError, ArithmeticError, AttributeError, TypeError):
            continue
    raise ValueError("no complete fund observation")


def pingzhongdata(client, code, kind):
    import json
    response = client.get(f"https://fund.eastmoney.com/pingzhongdata/{code}.js")
    response.raise_for_status()
    if kind == "money_yield":
        names = ("Data_millionCopiesIncome", "Data_sevenDaysYearIncome")
        series = [
            dict(json.loads(re.search(r"var " + name + r"\s*=\s*(\[.*?\]);", response.text).group(1),
                            parse_float=Decimal))
            for name in names
        ]
        raw = max(series[0].keys() & series[1].keys())
        t = timestamp(raw // 1000).astimezone(CN)
        return number(series[0][raw], False), number(series[1][raw], False), t, t.date(), kind, "Eastmoney fund public series"
    rows = json.loads(re.search(r"var Data_netWorthTrend\s*=\s*(\[.*?\]);", response.text).group(1),
                      parse_float=Decimal)
    row = max(rows, key=lambda row: row["x"])
    t = timestamp(row["x"] // 1000).astimezone(CN)
    return number(row["y"]), None, t, t.date(), kind, "Eastmoney fund public series"


def hong_kong(client, code, host="query1"):
    symbol = f"{int(code):04d}.HK"
    meta = decimal_json(client.get(
        f"https://{host}.finance.yahoo.com/v8/finance/chart/{symbol}",
        params={"range": "1d", "interval": "1d"},
    ))["chart"]["result"][0]["meta"]
    if meta["currency"] != "HKD" or meta["symbol"] != symbol:
        raise ValueError("unexpected HK quote")
    t = timestamp(meta["regularMarketTime"]).astimezone(ZoneInfo("Asia/Hong_Kong"))
    return number(meta["regularMarketPrice"]), None, t, t.date(), "regular", "Yahoo Finance HK"


def frankfurter(client, currency):
    row = decimal_json(client.get("https://api.frankfurter.dev/v1/latest",
                                  params={"base": currency, "symbols": "CNY"}))
    t = daily(row["date"], ZoneInfo("Europe/Brussels"))
    return number(row["rates"]["CNY"]), None, t, t.date(), "daily_reference", "Frankfurter ECB"


def currency_chart(client, currency):
    row = decimal_json(client.get(f"https://open.er-api.com/v6/latest/{currency}"))
    if row["result"] != "success":
        raise ValueError("no FX result")
    t = timestamp(row["time_last_update_unix"])
    return number(row["rates"]["CNY"]), None, t, t.date(), "daily_reference", "ExchangeRate-API open"


def market_client(timeout):
    return httpx.Client(timeout=timeout, transport=httpx.HTTPTransport(retries=1),
                        follow_redirects=False, headers={"User-Agent": BROWSER_UA})


def collect(target):
    market, code, kind, currency = target
    errors = []
    with market_client(timeout=8) as client:
        if kind == "price" and market == "HK":
            providers = [(hong_kong, (code,))]
        elif kind == "price":
            providers = [(alpaca, (code,)), (yahoo, (code,)), (nasdaq_close, (code,))]
        elif kind == "fx":
            providers = [(frankfurter, (code,)), (currency_chart, (code,))]
        else:
            providers = [(eastmoney, (code, kind)), (pingzhongdata, (code, kind))]
        for provider, args in providers:
            try:
                value, annualized, as_of, day, session, source, *coverage = provider(client, *args)
                fetched = now()
                local_today = fetched.astimezone(US if market == "US" else CN).date()
                if day > local_today or utc(as_of) > fetched:
                    raise ValueError("observation is in the future")
                return dict(market=market, code=code, kind=kind, currency=currency,
                            value=value, annualized=annualized, as_of=as_of, business_date=day,
                            session=session, source=source, fetched_at=fetched, status="fresh"), errors, coverage
            except httpx.HTTPStatusError as e:
                errors.append(f"{provider.__name__}: HTTP {e.response.status_code}")
            except (httpx.HTTPError, ValueError, ArithmeticError, KeyError, IndexError, TypeError, AttributeError) as e:
                errors.append(f"{provider.__name__}: {type(e).__name__}" +
                              (" (credentials missing)" if str(e) == "Alpaca credentials missing" else ""))
    return None, errors, []


def latest(db, market, code, kind, day, *, live=False):
    # The local business day takes precedence across providers. For example,
    # midnight in Brussels precedes the previous day's 23:30 UTC reference.
    row = db.scalar(select(Quote).where(
        Quote.market == market, Quote.code == code, Quote.kind == kind, Quote.business_date <= day
    ).order_by(Quote.business_date.desc(), Quote.as_of.desc(), Quote.fetched_at.desc(), Quote.id.desc()).limit(1))
    probe = db.get(Probe, (market, code, kind)) if live else None
    return quote_data(row, day, probe)


def quote_data(row, day, probe=None):
    if row is None:
        return dict(value=None, annualized=None, source=None, currency=None, as_of=None,
                    business_date=None, session=None, fetched_at=None, status="pending_valuation")
    status = row.status
    if row.business_date < day or (probe and probe.failed and utc(probe.attempted_at) >= utc(row.fetched_at)):
        status = "stale_fallback"
    return dict(value=row.value, annualized=row.annualized, source=row.source,
                currency=row.currency, as_of=utc(row.as_of), business_date=row.business_date,
                session=row.session, fetched_at=utc(row.fetched_at), status=status)


def record(db, target, observation, probe=True, cache=None):
    market, code, kind, _ = target
    if probe:
        db.merge(Probe(market=market, code=code, kind=kind, attempted_at=now(),
                       failed=int(observation is None)))
    if observation is not None:
        key = observation["source"], utc(observation["as_of"])
        already = cache.get(key) if cache is not None else db.scalar(select(Quote).where(
            Quote.market == market, Quote.code == code, Quote.kind == kind,
            Quote.source == observation["source"], Quote.as_of == observation["as_of"],
        ))
        if already is None:
            item = Quote(**observation)
            db.add(item)
            if cache is not None:
                cache[key] = item
            return True
        if utc(already.fetched_at) > utc(observation["fetched_at"]):
            return False
        if (already.value, already.annualized) != (observation["value"], observation.get("annualized")):
            already.value = observation["value"]
            already.annualized = observation.get("annualized")
            already.fetched_at = observation["fetched_at"]
            already.status = observation["status"]
            return True
    return False


def collect_targets(targets):
    with ThreadPoolExecutor(max_workers=6) as pool:
        def isolated(target):
            try:
                return collect(target)
            except Exception as exc:
                return None, [type(exc).__name__], []
        return list(pool.map(isolated, targets))


def record_many(db, target, observations):
    market, code, kind, _ = target
    cache = {(q.source, utc(q.as_of)): q for q in db.scalars(select(Quote).where(
        Quote.market == market, Quote.code == code, Quote.kind == kind))}
    return [row["business_date"] for row in observations if record(db, target, row, False, cache)]


def fund_series(client, target, start, end):
    import json
    response = client.get(f"https://fund.eastmoney.com/pingzhongdata/{target[1]}.js")
    response.raise_for_status()
    series = re.search(r"var Data_netWorthTrend\s*=\s*(\[.*?\]);", response.text, re.S)
    for row in json.loads(series.group(1), parse_float=Decimal):
        yield timestamp(row["x"] // 1000).astimezone(CN).date(), row["y"], "Eastmoney fund public series"


def fund_pages(client, target, start, end):
    code = target[1]
    for page in range(1, 501):
        data = decimal_json(client.get(
            "https://api.fund.eastmoney.com/f10/lsjz",
            params=dict(fundCode=code, pageIndex=page, pageSize=20,
                        startDate=str(start), endDate=str(end)),
            headers={"Referer": f"https://fundf10.eastmoney.com/jjjz_{code}.html"},
        ))
        rows = data["Data"]["LSJZList"]
        for row in rows:
            yield date.fromisoformat(row["FSRQ"]), row["DWJZ"], "Eastmoney Fund F10"
        if len(rows) < 20 or page * 20 >= int(data.get("TotalCount") or 10000):
            break


def alpaca_daily(client, target, start, end):
    headers = {"APCA-API-KEY-ID": os.getenv("APCA_API_KEY_ID"),
               "APCA-API-SECRET-KEY": os.getenv("APCA_API_SECRET_KEY")}
    params = dict(timeframe="1Day", adjustment="raw", start=str(start), end=str(end),
                  limit=10000, feed="iex")
    for _ in range(10):
        data = decimal_json(client.get(f"https://data.alpaca.markets/v2/stocks/{target[1]}/bars",
                                       params=params, headers=headers))
        for bar in data["bars"]:
            yield datetime.fromisoformat(bar["t"]).astimezone(US).date(), bar["c"], "Alpaca IEX raw 1d"
        if not data.get("next_page_token"):
            break
        params["page_token"] = data["next_page_token"]


HK = ZoneInfo("Asia/Hong_Kong")


def split_chart(client, target, start, host="query1"):
    market, code, _, currency = target
    symbol, zone = (f"{int(code):04d}.HK", HK) if market == "HK" else (code.replace(".", "-"), US)
    # Include splits after disposal to undo Yahoo's adjustment for closed positions.
    until = now()
    chart = decimal_json(client.get(
        f"https://{host}.finance.yahoo.com/v8/finance/chart/{symbol}",
        params=dict(period1=int(datetime.combine(start, time(), zone).timestamp()),
                    period2=int(until.timestamp()), interval="1d", events="splits"),
    ))["chart"]["result"][0]
    if chart["meta"]["symbol"] != symbol or chart["meta"]["currency"] != currency:
        raise ValueError("unexpected chart")
    splits = []
    for event in chart.get("events", {}).get("splits", {}).values():
        instant = timestamp(event["date"])
        if instant <= until:
            splits.append((instant.astimezone(zone).date(), number(event["numerator"]),
                           number(event["denominator"])))
    return chart, zone, splits


def yahoo_daily(client, target, start, end):
    try:
        chart, zone, splits = split_chart(client, target, start)
    except httpx.HTTPError:
        # US already uses query2 for the Nasdaq fallback's split check.
        if target[0] != "HK":
            raise
        chart, zone, splits = split_chart(client, target, start, "query2")
    source = "Yahoo Finance HK 1d" if zone == HK else "Yahoo Finance 1d"
    closes = chart["indicators"]["quote"][0]["close"]
    for raw, close in zip(chart["timestamp"], closes, strict=True):
        if close is None:
            continue
        day = timestamp(raw).astimezone(zone).date()
        with localcontext() as ctx:
            ctx.prec = 48
            value = number(close)
            for split, numerator, denominator in splits:
                if day < split:
                    value = value * numerator / denominator
        yield day, value, source


def nasdaq_daily(client, target, start, end):
    # Without a raw adjustment flag only use dates with no subsequent split.
    _, _, splits = split_chart(client, target, start, "query2")
    start = max([start] + [day for day, _, _ in splits])
    if start > end:
        return
    assetclass = None
    for offset in range(0, 20000, 1000):
        rows, assetclass = nasdaq_rows(client, target[1], assetclass, fromdate=str(start),
                                       todate=str(end), limit=1000, offset=offset)
        for row in rows:
            day = datetime.strptime(row["date"], "%m/%d/%Y").date()
            if day >= start:
                yield day, row["close"].replace("$", "").replace(",", ""), "Nasdaq historical close"
        if len(rows) < 1000:
            break


def historical_quotes(target, start, end):
    import logging
    market, code, kind, currency = target
    if kind == "money_yield":
        return []
    providers = [fund_series, fund_pages] if kind == "nav" else [yahoo_daily]
    if market == "US":
        if os.getenv("APCA_API_KEY_ID") and os.getenv("APCA_API_SECRET_KEY"):
            providers.insert(0, alpaca_daily)
        providers.append(nasdaq_daily)
    zone = US if market == "US" else HK if market == "HK" else CN
    with market_client(timeout=15) as client:
        for provider in providers:
            try:
                rows = list(provider(client, target, start, end))
                fetched = now()
                result = []
                for day, value, source in rows:
                    if not start <= day <= min(end, fetched.astimezone(zone).date()):
                        continue
                    as_of = daily(str(day)) if kind == "nav" else datetime.combine(day, time(16), zone)
                    if utc(as_of) > fetched:
                        continue
                    try:
                        price = number(value)
                    except (ArithmeticError, ValueError):
                        continue
                    result.append(dict(market=market, code=code, kind=kind, currency=currency,
                                       value=price, as_of=as_of, business_date=day, source=source,
                                       session="nav" if kind == "nav" else "regular_close",
                                       fetched_at=fetched, status="fresh"))
                if result:
                    return result
            except (httpx.HTTPError, ValueError, ArithmeticError, KeyError, IndexError,
                    TypeError, AttributeError, OSError) as exc:
                logging.getLogger(__name__).warning("%s %s %s", code, provider.__name__, type(exc).__name__)
    return []
