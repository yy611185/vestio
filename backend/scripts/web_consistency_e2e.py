"""Cross-session selection, lost responses and revoked reads on a temporary ledger."""
from datetime import timedelta
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from scripts.web_import_e2e import choose, main


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 390, "height": 840})
    page.set_default_timeout(6500)
    api = origin + "/api/v1"

    def register(name, token):
        return page.request.post(api + "/auth/register", data=dict(
            username=name, password="pass1234", invite=token)).json()

    def login(auth):
        page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
        page.reload(wait_until="networkidle")

    owner = register("owner", invite)
    headers = {"Authorization": "Bearer " + owner["access_token"]}
    book = api + "/ledgers/1"

    def post(path, **data):
        response = page.request.post(book + "/" + path, data=data, headers=headers)
        assert response.ok, response.text()
        return response.json()

    def buy(product):
        return post("trades?request_id=" + str(uuid4()), product_id=product, account_id=account,
                    date=str(today()), quantity="1", price="10", kind="buy")

    account = post("accounts", platform="平台", name="主账户")["id"]
    a, b = [post("products", kind="fund", market="FUND", currency="CNY", name=name, code=code)["id"]
            for name, code in [("基金甲", "111111"), ("基金乙", "222222")]]
    buy(a)
    page.goto(origin, wait_until="networkidle")
    login(owner)
    expect(page.locator(".holding")).to_have_count(1)
    buy(b)
    page.locator(".mobile-nav").get_by_text("财务").click()
    cards = page.locator(".trade-card")
    cards.get_by_role("button", name="基金乙", exact=True).click()
    heading = page.locator(".product-heading")
    expect(heading).to_contain_text("基金乙")
    heading.get_by_role("button", name="记一笔").click()
    dialog = page.locator("dialog")
    expect(dialog.get_by_role("combobox", name="标的", exact=True)).to_have_value("基金乙 · 222222")
    dialog.locator("[name=quantity]").fill("1")
    dialog.locator("[name=price]").fill("10")
    requests = []

    def lose_first_response(route):
        requests.append((route.request.url, route.request.post_data_json))
        if len(requests) == 1:
            assert route.fetch().ok
            route.abort()
        else:
            route.continue_()

    page.route("**/trades?request_id=*", lose_first_response)
    dialog.get_by_text("保存交易").click()
    page.get_by_text("先核对流水").click()
    expect(cards).to_have_count(3)
    page.get_by_role("button", name="＋ 新增", exact=True).click()
    page.get_by_role("button", name="重试原请求").click()
    expect(dialog).to_have_count(0)
    first, retry = requests
    assert first == retry and first[1]["product_id"] == b and first[1]["account_id"] == account
    assert len(page.request.get(book + "/trades", headers=headers).json()) == 3
    # A deliberate identical trade has its own ID. A stale list must not open A
    # when a second session closes, then removes every trade in B.
    post("trades?request_id=" + str(uuid4()), **first[1])
    other = post("accounts", platform="平台", name="另一账户")["id"]
    for kind in ("buy", "sell"):
        post("trades?request_id=" + str(uuid4()), product_id=b, account_id=other,
             date=str(today()), quantity="1", price="10", kind=kind)

    def show_history():
        page.reload(wait_until="networkidle")
        page.locator(".mobile-nav").get_by_text("财务").click()
        expect(cards.first).to_be_visible()

    open_b = cards.get_by_role("button", name="基金乙", exact=True).first
    show_history()
    open_b.click()
    expect(heading).to_contain_text("部分账户已清仓")
    heading.get_by_role("button", name="记一笔").click()
    expect(dialog.locator("[name=account_id]")).to_have_value(str(other))
    show_history()
    # The product still exists in the main account. Losing only the selected
    # account must not silently redirect the next purchase to the main account.
    for row in page.request.get(book + "/trades", headers=headers, params={"account_id": other}).json():
        assert page.request.delete(book + "/trades/" + str(row["id"]), headers=headers,
                                   params={"revision": row["recorded_at"]}).ok
    open_b.click()
    expect(heading).to_contain_text("所选账户已无此标的记录")
    expect(heading.get_by_role("button", name="记一笔")).to_have_count(0)
    show_history()
    post("trades?request_id=" + str(uuid4()), product_id=b, account_id=account,
         date=str(today()), quantity="3", price="10", kind="sell")
    open_b.click()
    expect(heading).to_contain_text("基金乙 已清仓")
    show_history()
    trades = page.request.get(book + "/trades", headers=headers).json()
    for trade in sorted(trades, key=lambda t: -t["id"]):
        if trade["product_id"] == b:
            assert page.request.delete(book + "/trades/" + str(trade["id"]), headers=headers,
                                       params={"revision": trade["recorded_at"]}).ok
    open_b.click()
    expect(page.get_by_text("所选标的已不在此账本中", exact=False)).to_be_visible()
    expect(heading).to_have_count(0)

    page.set_viewport_size({"width": 1280, "height": 840})
    shared = page.request.post(api + "/ledgers", data={"name": "共享测试"}, headers=headers).json()
    book = api + "/ledgers/" + str(shared["id"])
    account = post("accounts", platform="平台", name="现金")["id"]
    post("funds?request_id=" + str(uuid4()), kind="opening", amount="54321", currency="CNY",
         date=str(today() - timedelta(days=1)), account_id=account)
    viewer = register("viewer", post("invites")["invite"])
    login(viewer)
    switch = page.get_by_label("切换账本")
    choose(switch, str(shared["id"]))
    page.locator(".topbar nav").get_by_text("收益").click()
    panel = page.locator(".performance")
    expect(panel).to_contain_text("54,321")
    assert page.request.delete(book + "/grants/" + str(viewer["user_id"]), headers=headers).ok
    with page.expect_response("**/ledgers/*/analysis?benchmark=5") as denied:
        choose(panel.get_by_label("年化基准"), "5")
    assert denied.value.status == 403
    page.wait_for_load_state("networkidle")
    expect(page.locator("main")).not_to_contain_text("54,321")
    choose(switch, "family")
    page.wait_for_load_state("networkidle")
    expect(page.locator("main")).not_to_contain_text("54,321")
    print("Cross-session selection, retry and revocation passed")


if __name__ == "__main__":
    main(exercise)
