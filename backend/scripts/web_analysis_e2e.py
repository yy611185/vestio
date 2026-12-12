"""Exercise the analysis panel with a temporary ledger and real browser."""
from datetime import timedelta
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from scripts.web_import_e2e import main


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
    page.goto(origin)
    page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
    page.reload(wait_until="networkidle")
    page.get_by_text("展开收益分析").click()
    panel = page.locator(".performance")
    expect(panel.locator("svg")).to_have_count(2)
    expect(panel).to_contain_text("512.50")
    expect(panel).to_contain_text("TWR 2.50%")
    expect(panel).to_contain_text("累计净分红")
    expect(panel).to_contain_text("累计持仓汇兑")
    panel.locator("select").select_option("5")
    panel.get_by_text("按日", exact=True).click()
    panel.get_by_text("更早").click()
    expect(panel.locator("tbody tr")).to_have_count(6)
    page.set_viewport_size({"width": 360, "height": 800})
    panel.get_by_text("按年", exact=True).click()
    expect(panel).to_contain_text("12.50")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    page.locator(".hero").get_by_text("隐藏金额").click()
    expect(panel).to_have_count(0)
    print("Analysis desktop/mobile passed")


if __name__ == "__main__":
    main(exercise)
