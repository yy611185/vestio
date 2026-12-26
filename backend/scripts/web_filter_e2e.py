"""Exercise overview reflow and long series using a temporary SQLite ledger."""
from datetime import timedelta
from decimal import Decimal
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from ledger.market import daily, record
from scripts.web_import_e2e import main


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
    for i in range(8):
        code = str(200000 + i)
        product = post("products", kind="qdii" if i == 7 else "fund",
                       code=code, name=code, market="FUND", currency="CNY")
        post("trades?request_id=" + str(uuid4()), account_id=accounts[int(i == 7)],
             product_id=product, kind="buy", quantity="10", price="1",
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
    sort = page.get_by_label("持仓排序")
    sort.select_option("value-asc")
    expect(sort).to_have_value("value-asc")
    sort.select_option("value-desc")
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
