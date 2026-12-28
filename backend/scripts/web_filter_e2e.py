"""Exercise overview reflow and long series using a temporary SQLite ledger."""
from datetime import timedelta
from decimal import Decimal
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from ledger.market import daily, record
from scripts.web_import_e2e import choose, main


def seed(db):
    for i in range(8):
        code = str(200000 + i)
        for offset, price in ((1100, "1"), (600, "0.95"), (0, "1.1")):
            day = today() - timedelta(days=offset)
            record(db, ("FUND", code, "nav", "CNY"), dict(
                market="FUND", code=code, kind="nav", currency="CNY", value=Decimal(price),
                as_of=daily(str(day)), session="nav", fetched_at=daily(str(day)), business_date=day,
                source="fixture", status="fresh"))


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 1440, "height": 1080})
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="owner", password="pass1234", invite=invite)).json()

    def post(path, **data):
        response = page.request.post(api + "/ledgers/1/" + path, data=data,
                                     headers={"Authorization": "Bearer " + auth["access_token"]})
        assert response.ok, response.text()
        return response.json()["id"]

    accounts = [post("accounts", platform=name, name=name) for name in ("平台甲", "平台乙")]
    names = ["中证债券", "沪深精选", "安信成长", "博时稳健", "国债指数", "华夏红利", "易方达精选", "海外指数"]
    for i in range(8):
        code = str(200000 + i)
        product = post("products", kind="qdii" if i == 7 else "fund",
                       code=code, name=names[i], market="FUND", currency="CNY")
        post("trades?request_id=" + str(uuid4()), account_id=accounts[int(i == 7)],
             product_id=product, kind="buy", quantity=str(10 + i), price={1: "0.99", 2: "1.2"}.get(i, "1"),
             date=str(today() - timedelta(days=1100 if i == 0 else 0)))
    page.goto(origin)
    page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
    page.reload(wait_until="networkidle")
    expect(page.locator(".holding")).to_have_count(8)
    expect(page.locator(".topbar")).to_be_visible()
    expect(page.locator(".topbar nav button")).to_have_count(4)
    page.evaluate("""() => {
        window.measure = () => ['html', '#root', '.top-inner', '.top-actions', 'main', '.hero'].map(s => {
            const {left, width} = document.querySelector(s).getBoundingClientRect()
            return [left, width]
        })
    }""")
    baseline = page.evaluate("measure()")
    platforms = page.get_by_label("平台筛选")
    qdii = page.locator(".band-legend").get_by_role("button", name="QDII")
    for button, count in [(platforms.get_by_text("平台乙", exact=True), 1), (platforms.get_by_text("全部", exact=True), 8),
                          (qdii, 1), (qdii, 8)] * 3:
        button.click()
        expect(page.locator(".holding")).to_have_count(count, timeout=500)
        if count == 1:
            expect(page.locator(".holding")).to_contain_text("200007")
        for _ in range(4):
            assert page.evaluate("measure()") == baseline
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
            assert page.evaluate("""[...document.querySelectorAll('.holding')].every(el =>
                !getComputedStyle(el).transitionProperty.includes('transform') &&
                getComputedStyle(el).transform === 'none')""")
            page.wait_for_timeout(30)
    values = page.locator(".holding-value")
    platforms.get_by_text("全部", exact=True).click()
    expect(values).to_have_count(8)
    sort = page.get_by_role("button", name="持仓排序", exact=True)
    first = page.locator(".holding .asset-name").first

    def order(label, index):
        sort.click()
        panel = page.get_by_role("dialog", name="持仓排序")
        panel.get_by_role("button", name=label, exact=True).click()
        expect(panel).not_to_be_visible()
        expect(first).to_have_text(names[index])

    expect(first).to_have_text(names[7])
    sort.click()
    selected = page.get_by_role("dialog", name="持仓排序").get_by_role("button", pressed=True)
    expect(selected).to_have_accessible_name("持仓金额 从高到低")
    page.keyboard.press("Escape")
    expect(sort).to_be_focused()
    order("持仓金额 从低到高", 0)
    order("标的名称 A → Z", 2)
    order("标的名称 Z → A", 0)
    order("收益率 从高到低", 1)
    order("收益率 从低到高", 2)
    order("收益金额 从高到低", 7)
    order("收益金额 从低到高", 2)
    order("最近交易日期 从新到旧", 2)
    order("最近交易日期 从旧到新", 0)
    page.get_by_role("button", name="置顶 " + names[3], exact=True).click()
    expect(first).to_have_text(names[3])
    page.reload(wait_until="networkidle")
    expect(first).to_have_text(names[3])
    expect(page.locator(".holding .asset-name").nth(1)).to_have_text(names[0])
    choose(page.get_by_label("切换账本"), "family")
    expect(first).to_have_text(names[7])
    choose(page.get_by_label("切换账本"), "1")
    expect(first).to_have_text(names[3])
    page.get_by_role("button", name="取消置顶 " + names[3], exact=True).click()
    expect(first).to_have_text(names[0])
    page.set_viewport_size({"width": 360, "height": 800})
    order("持仓金额 从高到低", 7)
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    page.set_viewport_size({"width": 1440, "height": 1080})
    page.get_by_role("button", name="对账表", exact=True).click()
    header = page.get_by_role("columnheader", name="人民币市值")
    expect(header).to_have_attribute("aria-sort", "descending")
    header.get_by_role("button").click()
    expect(header).to_have_attribute("aria-sort", "ascending")
    expect(page.locator(".reconcile-table tbody tr")).to_have_count(8)
    print("12 switches, zero horizontal change", baseline)
    page.get_by_role("button", name="收益", exact=True).click()
    expect(page.get_by_role("button", name="更新估值")).to_be_visible()
    slider = page.get_by_role("slider").first
    expect(slider).to_have_attribute("aria-valuemax", "1100")
    box = slider.bounding_box()
    page.mouse.move(box["x"] + box["width"] / 2, box["y"] + 20)
    expect(slider).to_have_attribute("aria-valuenow", "550")
    slider.press("Home")
    expect(slider).to_have_attribute("aria-valuenow", "0")
    slider.press("End")
    expect(slider).to_have_attribute("aria-valuenow", "1100")
    for label in ("按日", "按月", "按年"):
        page.get_by_text(label, exact=True).click()
        if label != "按年":
            page.get_by_text("更早", exact=True).click()
            expect(page.locator(".performance tbody tr")).to_have_count(10)
    page.route("**/valuations", lambda route: route.fulfill(json={
        "status": "completed", "id": 1, "message": "补录历史行情/净值 1 条"}))
    with page.expect_response(lambda r: "/analysis?" in r.url):
        page.get_by_role("button", name="更新估值").click()
    expect(slider).to_have_attribute("aria-valuemax", "1100")
    print("1101-day scrub, period switching and valuation refresh passed")


if __name__ == "__main__":
    main(exercise, seed)
