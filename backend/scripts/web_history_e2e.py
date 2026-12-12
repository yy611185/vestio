"""Run with python -m scripts.web_history_e2e after building web/dist."""
import os
from datetime import timedelta

from playwright.sync_api import expect

from ledger.calc import today
from scripts.web_import_e2e import main


def check_history(browser, origin, root, invite):
    page = browser.new_page(is_mobile=True, has_touch=True, viewport={"width": 360, "height": 800})
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="history", password="test12345", invite=invite)).json()

    def post(path, **data):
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
    page.reload(wait_until="networkidle")

    def check_widths():
        for width in (320, 360, 390, 430, 768, 1280):
            page.set_viewport_size({"width": width, "height": 850})
            assert page.evaluate("[innerWidth, document.documentElement.scrollWidth, visualViewport.scale]") == [
                width, width, 1], (width, page.locator("h1").inner_text())
        page.set_viewport_size({"width": 360, "height": 800})

    check_widths()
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
    page.get_by_text("隐藏金额", exact=True).click()
    expect(history).not_to_contain_text("1.123456789")
    expect(history).to_contain_text("****")
    page.get_by_text("显示金额", exact=True).click()
    page.get_by_label("当前标的").select_option(str(stock))
    expect(rows).to_have_count(5)
    expect(rows.first).to_contain_text("USD")
    expect(rows.first).to_contain_text("现金分红")
    history.get_by_role("button", name="查看更多交易").click()
    expect(rows).to_have_count(6)
    expect(rows.last).to_contain_text("-202")
    page.get_by_role("button", name="记录该标的").click()
    dialog = page.locator("dialog")
    expect(dialog).to_be_visible()
    check_widths()
    assert dialog.evaluate("e => e.scrollWidth <= e.clientWidth")
    page.get_by_text("关闭", exact=True).click()
    for tab in ("流水", "家庭", "资产"):
        page.locator(".mobile-nav").get_by_text(tab).click()
        expect(page.locator("h1")).to_contain_text(tab)
        page.wait_for_load_state("networkidle")
        check_widths()
    page.locator(".ledger-switch").select_option("family")
    expect(page.locator("main")).to_contain_text("当前为只读视角")
    page.get_by_role("button", name=name, exact=True).click()
    expect(rows).to_have_count(3)
    expect(page.get_by_role("button", name="记录该标的")).to_have_count(0)
    print("Vestio history and mobile layout E2E passed")


if __name__ == "__main__":
    main(check_history)
