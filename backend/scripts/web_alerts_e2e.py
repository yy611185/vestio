"""Run with python -m scripts.web_alerts_e2e after building web/dist."""
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from scripts.web_import_e2e import choose, main


def exercise(browser, origin, root, invite):
    context = browser.new_context()
    context.set_default_timeout(9000)
    api = origin + "/api/v1"
    credentials = dict(username="alerts", password="test12345")
    auth = context.request.post(api + "/auth/register", data=dict(**credentials, invite=invite)).json()

    def post(path, **data):
        response = context.request.post(api + "/ledgers/1/" + path, data=data,
                                        headers={"Authorization": "Bearer " + auth["access_token"]})
        assert response.ok, response.text()
        return response.json()["id"]

    account = post("accounts", name="长期", platform="支付宝")
    for code in ("040046", "014978"):
        product = post("products", name="华安纳斯达克100ETF联接" + code, kind="qdii",
                       market="FUND", code=code, currency="CNY")
        post("trades?request_id=" + str(uuid4()), product_id=product, account_id=account,
             date=today().isoformat(), kind="buy", quantity="10", price="1")

    page = context.new_page()
    page.goto(origin)
    # Two previous quote dates for one product must migrate to a single dismissal.
    page.evaluate("""auth => {
        sessionStorage.setItem('wealth.auth', JSON.stringify(auth))
        sessionStorage.setItem('vestio.dismissed_alerts', JSON.stringify([
            '1:1|1|估值:stale_fallback:2025-01-01', '1:1|1|估值:stale_fallback:2025-01-02'
        ]))
    }""", auth)
    page.reload(wait_until="networkidle")

    def open_center(pending, ignored):
        page.get_by_title("提示中心").click()
        center = page.locator(".alert-center")
        expect(center.get_by_role("tab", name=f"待处理（{pending}）")).to_have_attribute("aria-selected", "true")
        expect(center.get_by_role("tab", name=f"已忽略（{ignored}）")).to_be_visible()
        expect(center.locator("article")).to_have_count(pending)
        return center

    center = open_center(1, 1)
    expect(center).not_to_contain_text("040046")
    center.get_by_role("tab", name="已忽略（1）").click()
    center.get_by_role("button", name="恢复 040046 估值提示").click()
    center.get_by_role("tab", name="待处理（2）").click()
    center.get_by_role("button", name="全部忽略").click()
    expect(center.locator("article")).to_have_count(0)
    expect(page.locator(".alert-dot")).to_have_count(0)
    page.reload(wait_until="networkidle")
    open_center(0, 2)
    page.keyboard.press("Escape")
    choose(page.get_by_label("切换账本"), "family")
    open_center(2, 0)
    page.keyboard.press("Escape")
    page.get_by_role("button", name="设置", exact=True).click()
    page.locator(".preferences nav").get_by_text("登录与安全").click()
    page.get_by_role("button", name="退出登录").click()
    page.get_by_role("button", name="确认退出").click()
    expect(page.locator(".auth")).to_be_visible()
    page.close()

    page = context.new_page()
    page.set_viewport_size({"width": 360, "height": 800})
    page.goto(origin)
    for field, value in credentials.items():
        page.locator(f"input[name={field}]").fill(value)
    page.locator("form button[type=submit]").click()
    center = open_center(0, 2)
    center.get_by_role("tab", name="已忽略（2）").click()
    expect(center.locator("article")).to_have_count(2)
    assert center.evaluate("el => el.scrollWidth <= el.clientWidth")
    page.keyboard.press("Escape")
    expect(center).not_to_be_visible()
    open_center(0, 2)
    center.get_by_role("tab", name="已忽略（2）").click()
    center.get_by_role("button", name="恢复已忽略").click()
    center.get_by_role("button", name="忽略 040046 估值提示").click()
    page.reload(wait_until="networkidle")
    expect(open_center(1, 1)).not_to_contain_text("040046")
    context.close()
    print("Alerts E2E passed")


if __name__ == "__main__":
    main(exercise)
