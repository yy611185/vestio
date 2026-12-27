"""Run with python -m scripts.web_history_e2e after building web/dist."""
import os
from uuid import uuid4
from datetime import timedelta
from decimal import Decimal

from playwright.sync_api import expect

from ledger.calc import today
from ledger.market import daily, record
from scripts.web_import_e2e import choose, main


def seed_fx(db):
    day = today()
    record(db, ("FX", "USD", "fx", "CNY"), dict(
        market="FX", code="USD", kind="fx", currency="CNY", value=Decimal("7.1234"),
        as_of=daily(str(day)), session="fx", fetched_at=daily(str(day)), business_date=day,
        source="fixture", status="fresh"))


def check_history(browser, origin, root, invite):
    page = browser.new_page(is_mobile=True, has_touch=True, viewport={"width": 360, "height": 800})
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="history", password="test12345", invite=invite)).json()

    def post(path, **data):
        if path == "trades":
            path += "?request_id=" + str(uuid4())
        response = page.request.post(api + "/ledgers/1/" + path, data=data,
                                     headers={"Authorization": "Bearer " + auth["access_token"]})
        assert response.ok, response.text()
        return response.json()["id"]

    a = post("accounts", name="长期", platform="支付宝")
    b = post("accounts", name="定投", platform="广发基金")
    name = "华安纳斯达克100ETF联接A"
    fund = post("products", name=name, kind="qdii", market="FUND", code="040046", currency="CNY")
    stock = post("products", name="样本股票", kind="us_stock", market="NASDAQ", code="AAPL", currency="USD")
    day = today()
    yesterday = (day - timedelta(days=1)).isoformat()
    post("trades", product_id=fund, account_id=a, date=(day - timedelta(days=2)).isoformat(), kind="buy", quantity="123456.789123",
         price="1.123456789", fee="0.001")
    post("trades", product_id=fund, account_id=b, date=yesterday, kind="buy", quantity="10", price="1")
    post("trades", product_id=fund, account_id=a, date=yesterday, kind="sell", quantity="2", price="2", fee="0.1")
    post("trades", product_id=stock, account_id=a, date=day.isoformat(), kind="buy", quantity="2", price="101")
    for _ in range(5):
        post("trades", product_id=stock, account_id=a, date=day.isoformat(), kind="dividend", amount="2", fee="0.15")
    page.goto(origin, wait_until="networkidle")
    page.evaluate("auth => sessionStorage.setItem('wealth.auth', JSON.stringify(auth))", auth)
    add = page.get_by_role("button", name="更多新增操作", exact=True)
    menu = page.get_by_role("menu")
    page.route("**/ledgers/1/accounts", lambda route: route.abort(), times=1)
    page.reload(wait_until="networkidle")
    add.click()
    expect(menu.get_by_role("menuitem", name="记一笔")).to_be_disabled()
    expect(menu.get_by_role("menuitem", name="批量导入")).to_be_focused()
    menu.get_by_role("menuitem", name="批量导入").click()
    expect(page.get_by_role("tab", name="记一笔")).to_be_disabled()
    page.reload(wait_until="networkidle")

    def check_widths(check_menu=False):
        for width in (320, 360, 390, 430, 481, 768, 1280, 1440):
            page.set_viewport_size({"width": width, "height": 850})
            if check_menu:
                add.click()
                expect(menu.get_by_role("menuitem")).to_have_count(5)
                bounds = menu.bounding_box()
                assert 0 <= bounds["x"] <= width - bounds["width"], (width, bounds)
                assert bounds["y"] + bounds["height"] <= 850
                page.keyboard.press("Escape")
                expect(add).to_be_focused()
            assert page.evaluate("[innerWidth, document.documentElement.scrollWidth, visualViewport.scale]") == [
                width, width, 1], (width, page.locator("h1").inner_text())
        page.set_viewport_size({"width": 360, "height": 800})

    check_widths(True)
    add.press("ArrowDown")
    expect(menu.get_by_role("menuitem").first).to_be_focused()
    page.keyboard.press("ArrowUp")
    expect(menu.get_by_role("menuitem").last).to_be_focused()
    page.keyboard.press("Tab")
    expect(menu).to_have_count(0)
    add.click()
    page.locator(".brand").click()
    expect(menu).to_have_count(0)
    page.get_by_role("button", name=name, exact=True).click()
    history = page.locator(".history")
    rows = history.locator("article")
    expect(rows).to_have_count(3)
    expect(rows.first).to_contain_text("卖出")
    expect(rows.first).to_contain_text(yesterday)
    expect(rows.first).to_contain_text("CNY")
    expect(rows.first).to_contain_text("3.9")
    expect(rows.nth(1)).to_contain_text("定投")
    expect(rows.last).to_contain_text("123,456.789123")
    expect(rows.last).to_contain_text("1.123456789")
    expect(rows.last).to_contain_text("0.001")
    check_widths()
    if os.getenv("VESTIO_SCREENSHOT"):
        page.screenshot(path=os.environ["VESTIO_SCREENSHOT"], full_page=True)
    page.get_by_role("button", name="隐藏金额", exact=True).click()
    expect(history).not_to_contain_text("1.123456789")
    expect(history).to_contain_text("****")
    page.get_by_role("button", name="显示金额", exact=True).click()
    choose(page.get_by_label("当前标的"), str(stock))
    expect(rows).to_have_count(5)
    expect(rows.first).to_contain_text("USD")
    expect(rows.first).to_contain_text("现金分红")
    history.get_by_role("button", name="查看更多交易").click()
    expect(rows).to_have_count(6)
    expect(rows.last).to_contain_text("-202")
    page.locator(".product-heading").get_by_role("button", name="记一笔", exact=True).click()
    dialog = page.locator("dialog")
    expect(dialog).to_be_visible()
    check_widths()
    assert dialog.evaluate("e => e.scrollWidth <= e.clientWidth")
    page.get_by_role("button", name="关闭", exact=True).click()
    long_note = "用于测试多行折叠与展开。" * 8
    money = post("products", name="货币基金样本", kind="money", market="FUND", code="000198", currency="CNY")
    for kind, product, fields in [
        ("opening", stock, dict(quantity="2", amount="200", note=long_note)),
        ("reinvest", stock, dict(quantity="1", amount="90", fee="1", note=long_note)),
        ("split", stock, dict(ratio="1.25")),
        ("money_update", money, dict(balance="12345678901234567890123.45", income="12.30", income_mode="incremental")),
    ]:
        post("trades", product_id=product, account_id=a, date=day.isoformat(), kind=kind, **fields)
    page.reload(wait_until="networkidle")
    page.locator(".mobile-nav").get_by_text("财务").click()
    cards = page.locator(".trade-card")
    expect(cards).to_have_count(13)
    check_widths(True)
    for text in ("1.1235", "$101.00", "7.1234", "1.25 倍", "新增收益", "¥12.30", "净再投金额",
                 "$89.00", "-$200.00", "12,345,678,901,234,567,890,123.45", "+¥1.65"):
        expect(page.locator(".bento")).to_contain_text(text)
    toggles = cards.locator(".note-toggle")
    gain = cards.locator(".gain")
    expect(gain).to_have_count(1)
    for theme in ("light", "dark"):
        for scheme in ("cn", "us"):
            page.get_by_role("button", name="设置", exact=True).click()
            page.get_by_text("浅色" if theme == "light" else "暗色", exact=True).click()
            page.get_by_text("红涨绿跌" if scheme == "cn" else "绿涨红跌", exact=True).click()
            page.locator(".mobile-nav").get_by_text("财务").click()
            expect(page.locator("html")).to_have_attribute("data-theme", theme)
            red, green, _ = gain.evaluate("e => getComputedStyle(e).color.match(/\\d+/g).map(Number)")
            assert (red > green) == (scheme == "cn")
    expect(toggles).to_have_count(2)
    toggles.first.click()
    expect(toggles.first).to_have_text("收起")
    expect(toggles.last).to_have_text("展开")
    toggles.first.click()
    expect(cards.locator(".clamped")).to_have_count(2)
    page.get_by_role("button", name="隐藏金额", exact=True).click()
    for item in cards.locator("dd, .trade-headline, .return").all_inner_texts():
        assert not any(c.isdigit() for c in item.replace(day.isoformat(), "")), item
    expect(cards.locator(".quote-line").first).to_contain_text("USD/CNY ****")
    expect(cards.locator(".gain, .loss")).to_have_count(0)
    page.get_by_role("button", name="显示金额", exact=True).click()
    cards.get_by_role("button", name=name, exact=True).first.click()
    expect(page.locator("h1")).to_have_text("标的详情")
    page.set_viewport_size({"width": 1440, "height": 850})
    page.locator(".topbar nav").get_by_text("财务").click()
    page.get_by_text("紧凑对账表", exact=True).click()
    page.reload(wait_until="networkidle")
    page.locator(".topbar nav").get_by_text("财务").click()
    expect(page.locator("tbody tr")).to_have_count(13)
    page.get_by_text("卡片", exact=True).click()
    page.set_viewport_size({"width": 360, "height": 800})
    for tab in ("财务", "收益", "设置", "总览"):
        page.locator(".mobile-nav").get_by_text(tab).click()
        expect(page.locator("h1")).to_contain_text(tab)
        page.wait_for_load_state("networkidle")
        check_widths()
    # The desktop switcher is replaced by this one after the last resize.
    choose(page.locator(".topbar").get_by_label("切换账本"), "family")
    expect(page.locator("main")).to_contain_text("当前为只读视角")
    page.get_by_role("button", name=name, exact=True).click()
    expect(rows).to_have_count(3)
    expect(page.locator(".product-heading").get_by_role("button", name="记一笔", exact=True)).to_have_count(0)
    print("Vestio history and mobile layout E2E passed")


if __name__ == "__main__":
    main(check_history, seed_fx)
