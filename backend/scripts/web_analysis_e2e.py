"""Exercise the analysis page with a temporary ledger and real browser."""
import os
from datetime import timedelta
from decimal import Decimal
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from ledger.market import daily, record
from scripts.web_import_e2e import choose, main


def seed(db):
    day = today()
    record(db, ("FUND", "123456", "nav", "CNY"), dict(
        market="FUND", code="123456", kind="nav", currency="CNY", value=Decimal("2"),
        as_of=daily(str(day)), session="nav", fetched_at=daily(str(day)), business_date=day,
        source="fixture", status="fresh"))


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 1280, "height": 850})
    page.set_default_timeout(6000)
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="owner", password="pass1234", invite=invite)).json()
    headers = {"Authorization": "Bearer " + auth["access_token"]}
    ledger = api + "/ledgers/1"
    account = page.request.post(ledger + "/accounts", headers=headers, data={
        "platform": "自选平台", "name": "证券"}).json()
    for kind, offset, amount in [("opening", 15, "500"), ("interest", 1, "12.5")]:
        assert page.request.post(ledger + "/funds?request_id=" + str(uuid4()), headers=headers,
            data=dict(account_id=account["id"], currency="CNY", kind=kind, amount=amount,
                      date=str(today()-timedelta(days=offset)))).ok
    requests = []
    page.on("request", lambda req: requests.append(req.url) if "/analysis?" in req.url else None)
    page.goto(origin)
    page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
    page.reload(wait_until="networkidle")
    expect(page.locator(".hero")).to_be_visible()
    expect(page.locator("main")).not_to_contain_text("收益分析")
    # The overview draws the same series and derives the day change from it.
    trend = page.get_by_role("slider", name="净资产走势")
    expect(trend).to_have_attribute("aria-valuetext", str(today()) + " ¥512.50")
    trend.press("Home")
    expect(trend).to_have_attribute("aria-valuetext", str(today()-timedelta(days=15)) + " ¥500.00")
    expect(page.locator(".net")).to_have_text("¥512.50")
    expect(page.locator(".facts")).to_contain_text("较前一日")
    page.get_by_role("button", name="1 月", exact=True).click()
    expect(trend).to_have_attribute("aria-valuemax", "15")
    assert len(requests) == 1, requests
    nav = page.get_by_role("button", name="收益", exact=True)
    expect(nav.locator("svg")).to_be_visible()
    nav.click()
    expect(nav).to_have_attribute("aria-current", "page")
    expect(page.locator("h1")).to_have_text("收益分析")
    expect(page.locator(".hero")).to_have_count(0)
    expect(page.get_by_role("button", name="＋ 新增")).to_be_enabled()
    panel = page.locator(".performance")
    curves = panel.get_by_role("slider")
    expect(curves).to_have_count(2)
    assets = panel.get_by_role("slider", name="含现金总资产")
    assets.scroll_into_view_if_needed()
    box = assets.bounding_box()
    assert box
    y = box["y"] + box["height"] / 2
    page.mouse.move(box["x"] + 1, y)
    page.mouse.down()
    page.mouse.move(box["x"] + box["width"] / 2, y, steps=12)
    expect(assets).to_have_attribute("aria-valuenow", "8")
    page.mouse.up()
    assets.press("Home")
    expect(assets).to_have_attribute("aria-valuetext", str(today()-timedelta(days=15)) + " ¥500.00")
    assets.press("End")
    expect(panel).to_contain_text("512.50")
    expect(panel.locator(".metrics > div").first).to_contain_text("2.50%")
    expect(panel).to_contain_text("累计净分红")
    expect(panel).to_contain_text("累计持仓汇兑")
    if os.getenv("VESTIO_SCREENSHOT"):
        assets.blur()
        page.wait_for_timeout(400)
        page.screenshot(path=os.environ["VESTIO_SCREENSHOT"], animations="disabled")
    choose(panel.get_by_label("年化基准"), "5")
    expect(panel.get_by_label("年化基准")).to_have_attribute("data-value", "5")
    assert requests[-1].endswith("/ledgers/1/analysis?benchmark=5")
    panel.get_by_text("按日", exact=True).click()
    panel.get_by_text("更早").click()
    expect(panel.locator("tbody tr")).to_have_count(6)
    page.set_viewport_size({"width": 360, "height": 800})
    panel.get_by_text("按年", exact=True).click()
    expect(panel).to_contain_text("12.50")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    if os.getenv("VESTIO_SCREENSHOT"):
        page.screenshot(path=os.environ["VESTIO_SCREENSHOT"] + ".mobile.png", animations="disabled")
    page.get_by_role("button", name="隐藏金额", exact=True).click()
    expect(panel).to_have_count(0)
    count = len(requests)
    page.locator(".mobile-nav").get_by_text("总览").click()
    choose(page.get_by_label("切换账本"), "family")
    page.locator(".mobile-nav").get_by_text("收益").click()
    expect(page.locator("main")).to_contain_text("已隐藏收益分析")
    assert len(requests) == count
    page.get_by_role("button", name="显示金额").click()
    expect(panel).to_contain_text("512.50")
    assert "/family/analysis?" in requests[-1]
    expect(page.locator("main")).to_contain_text("只读")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    page.locator(".mobile-nav").get_by_text("总览").click()
    expect(panel).to_have_count(0)
    # An imported holding may predate the first available observation by years.
    product = page.request.post(ledger + "/products", headers=headers,
        data=dict(kind="fund", code="123456", name="测试基金", currency="CNY", market="FUND")).json()
    assert page.request.post(ledger + "/trades?request_id=" + str(uuid4()), headers=headers,
        data=dict(kind="buy", account_id=account["id"], product_id=product["id"],
                  date=str(today()-timedelta(days=15)), price="1", quantity="10")).ok
    choose(page.get_by_label("切换账本"), "1")
    page.locator(".mobile-nav").get_by_text("收益").click()
    expect(panel).to_contain_text("522.50")
    expect(panel).to_contain_text("15 天缺少估值或汇率")
    expect(curves).to_have_count(0)
    expect(panel.get_by_text("至少需要两天数据", exact=False)).to_have_count(2)
    assert page.request.post(ledger + "/accounts/" + str(account["id"]) + "/manage",
        headers=headers, data={"action": "archive"}).ok
    assert page.request.post(ledger + "/accounts", headers=headers,
        data={"platform": "自选平台", "name": "备用"}).ok
    page.reload(wait_until="networkidle")
    page.locator(".mobile-nav").get_by_text("财务").click()
    page.get_by_role("button", name="更正").click()
    expect(page.locator("dialog")).to_contain_text("原账户已归档")
    expect(page.locator("dialog [name=account_id]")).to_have_value("")
    # A cancelled discard must preserve the complete draft and keyboard focus.
    quantity = page.locator("dialog [name=quantity]")
    precise = "123,456,789,012,345,678,901,234,567,890.123456789012345678901234"
    quantity.fill(precise)
    quantity.press("Escape")
    confirm = page.locator("dialog.confirm-dialog")
    expect(confirm).to_be_visible()
    confirm.press("Escape")
    expect(confirm).to_have_count(0)
    expect(quantity).to_be_focused()
    expect(quantity).to_have_value(precise)
    expect(page.locator("dialog.is-closing")).to_have_count(0)
    # Swiping the grabber must preserve the draft when discard is cancelled.
    page.locator("dialog").evaluate("el => el.scrollTop = 0")
    grabber = page.locator(".sheet-grabber").bounding_box()
    assert grabber
    x, y = grabber["x"] + 10, grabber["y"] + 2
    page.mouse.move(x, y)
    page.mouse.down()
    page.mouse.move(x, y + 120, steps=10)
    page.mouse.up()
    expect(confirm).to_be_visible()
    confirm.get_by_role("button", name="取消").click()
    expect(confirm).to_have_count(0)
    expect(quantity).to_have_value(precise)
    expect(page.locator("dialog.is-closing")).to_have_count(0)
    print("Analysis desktop/mobile passed")


if __name__ == "__main__":
    main(exercise, seed)
