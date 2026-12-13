import json
from datetime import datetime, time, timedelta
from decimal import Decimal

import httpx
from sqlalchemy import select

from ledger import market, worker
from ledger.db import Probe, Quote, now, write
from test_ledger import amounts, check, fx


def mock_client(monkeypatch, respond):
    client = httpx.Client
    monkeypatch.setattr(httpx, "Client", lambda **kw: client(transport=httpx.MockTransport(respond)))
    monkeypatch.delenv("APCA_API_KEY_ID", raising=False)


def test_split_history_and_analysis(fx, monkeypatch):
    stock = fx.product("us_stock", "TQQQ")
    fx.add(stock, "buy", 0, price="100.05", quantity="1")
    fx.add(stock, "split", 1, ratio="2")
    fund = fx.product("qdii", "270048")
    fx.add(fund, "buy", 0, price="1", quantity="10")
    fx.add(fund, "sell", 2, price="1", quantity="10")
    assert check(fx.ledger_call("GET", "/analysis"))["days"][0]["assets"] is None
    calls = []

    def respond(request):
        calls.append(request.url.path)
        if "pingzhongdata" in request.url.path:
            x = int(market.daily(str(fx.days[0])).timestamp()) * 1000
            return httpx.Response(200, text=f'var Data_netWorthTrend = [{{"x":{x},"y":1.0000}}];')
        assert request.url.params["events"] == "splits"
        times = [int(datetime.combine(d, time(10), market.US).timestamp()) for d in fx.days[:2]]
        chart = dict(meta=dict(currency="USD", symbol="TQQQ"), timestamp=times,
                     events=dict(splits={"1": dict(date=times[1], numerator=2, denominator=1)}),
                     indicators=dict(quote=[dict(close=[50025, 50025])]))
        payload = json.dumps(dict(chart=dict(result=[chart]))).replace("[50025, 50025]", "[50.025, 50.025]")
        return httpx.Response(200, text=payload)

    mock_client(monkeypatch, respond)
    monkeypatch.setattr(worker, "collect_targets", lambda ts: [(None, [], [])] * len(ts))
    fx.quote("FX", "USD", "fx", 0, "7")
    fx.quote("FX", "USD", "fx", 1, "7")
    sessions = fx.app.state.sessions
    assert worker.run_cycle(sessions, fx.ledger)[4] == 3
    report = check(fx.ledger_call("GET", "/analysis"))
    for day in report["days"][:2]:
        amounts(day, assets="710.35", pnl=0)
    assert all(d["assets"] and d["pnl"] for d in report["days"])
    assert all(report[k] is not None for k in ("xirr", "twr", "drawdown"))
    for k in ("months", "years"):
        amounts(report[k][0], gain=0)
    assert worker.run_cycle(sessions, fx.ledger)[4] == 0
    assert len(calls) == 2


def test_f10_and_hk_intraday(monkeypatch):
    day = datetime(2025, 11, 20, 15, tzinfo=market.HK)
    prior = day - timedelta(days=1)
    monkeypatch.setattr(market, "now", lambda: market.utc(day))

    def respond(request):
        if "pingzhongdata" in request.url.path:
            return httpx.Response(503)
        if "lsjz" in request.url.path:
            assert request.url.params["pageSize"] == "20"
            return httpx.Response(200, json=dict(Data=dict(LSJZList=[
                dict(FSRQ=str(day.date()), DWJZ="1.1234567890123456789")])))
        assert request.url.path.endswith("/0700.HK")
        times = [int(t.timestamp()) for t in (prior, day)]
        chart = dict(meta=dict(currency="HKD", symbol="0700.HK"), timestamp=times,
                     events=dict(splits={"1": dict(date=times[1], numerator=3, denominator=2)}),
                     indicators=dict(quote=[dict(close=[100, 102])]))
        return httpx.Response(200, json=dict(chart=dict(result=[chart])))

    mock_client(monkeypatch, respond)
    nav, = market.historical_quotes(("FUND", "270048", "nav", "CNY"), prior.date(), day.date())
    assert nav["source"] == "Eastmoney Fund F10" and nav["value"] == Decimal("1.1234567890123456789")
    hk, = market.historical_quotes(("HK", "00700", "price", "HKD"), prior.date(), day.date())
    assert hk["value"] == 150 and hk["as_of"] == prior.replace(hour=16)


def test_full_span_and_probe(fx, monkeypatch):
    fx.days[0] -= timedelta(days=400)
    fx.add(fx.product("us_stock", "HOLD"), "buy", 0, price="10", quantity="1")
    fx.quote("FX", "USD", "fx", 0, "7")
    sessions = fx.app.state.sessions
    with sessions() as db, write(db):
        db.add(Probe(market="FX", code="USD", kind="fx_history", attempted_at=now(), failed=0))
    calls = []

    def fetch(target, start, end):
        calls.append((target[1], start, end))
        return [dict(market=target[0], code=target[1], kind=target[2], currency=target[3],
                     value=Decimal(7), as_of=market.daily(str(d)), business_date=d,
                     source="mock", fetched_at=now(), session="daily_reference", status="fresh")
                for d in (start, end)]

    monkeypatch.setattr(worker, "collect_targets", lambda ts: [(None, [], [])] * len(ts))
    monkeypatch.setattr(worker, "historical_quotes", fetch)
    monkeypatch.setattr(worker, "historical_fx", lambda c, a, b: fetch(("FX", c, "fx", "CNY"), a, b))
    worker.run_cycle(sessions)
    worker.run_cycle(sessions)
    assert len(calls) == 3
    assert ("HOLD", fx.days[0] - timedelta(days=14), fx.days[4]) in calls
    assert max(b for c, a, b in calls if c == "USD") == fx.days[4]
    with sessions() as db:
        assert len(db.scalars(select(Quote)).all()) == 7



def test_internal_fx_gap_with_exact_trade_rates(fx, monkeypatch):
    fx.days[0] -= timedelta(days=35)
    product = fx.product("us_stock", "SOLD")
    fx.add(product, "buy", 0, quantity="1", price="10")
    fx.add(product, "sell", 4, quantity="1", price="10")
    for i in (0, 4):
        fx.quote("FX", "USD", "fx", i, "7")
    calls = []
    monkeypatch.setattr(worker, "collect_targets", lambda ts: [(None, [], [])] * len(ts))
    monkeypatch.setattr(worker, "historical_quotes", lambda *args: [])
    monkeypatch.setattr(worker, "historical_fx", lambda *args: calls.append(args) or [])
    worker.run_cycle(fx.app.state.sessions, fx.ledger)
    assert calls == [("USD", fx.days[0] - timedelta(days=7), fx.days[4])]
