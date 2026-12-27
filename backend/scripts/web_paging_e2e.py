"""Verify real paging, compact overview requests and invalidation on a temporary ledger."""
from datetime import timedelta
from decimal import Decimal
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from ledger.market import daily, record
from scripts.web_import_e2e import choose, main


def seed(db):
    for offset in (120, 0):
        day = today() - timedelta(days=offset)
        record(db, ("FUND", "123456", "nav", "CNY"), dict(
            market="FUND", code="123456", kind="nav", currency="CNY", value=Decimal("1.03"),
            as_of=daily(str(day)), session="nav", fetched_at=daily(str(day)), business_date=day,
            source="fixture", status="fresh"))


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 390, "height": 840})
    page.set_default_timeout(10000)
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="paging", password="pass1234", invite=invite)).json()
    headers = {"Authorization": "Bearer " + auth["access_token"]}
    book = api + "/ledgers/1"

    def post(path, **data):
        response = page.request.post(book + "/" + path, data=data, headers=headers)
        assert response.ok, response.text()
        return response.json()["id"]

    account = post("accounts", platform="平台", name="账户")
    product = post("products", name="分页测试", code="123456", market="FUND", currency="CNY", kind="fund")

    def buy(i):
        post("trades?request_id=" + str(uuid4()), account_id=account, product_id=product,
             date=str(today() - timedelta(days=120 if i == 1 else 0)), quantity="1", price="1.01",
             kind="buy", note=f"记录{i}")

    for i in range(1, 35):
        buy(i)
    page.goto(origin)
    page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
    urls = []
    page.on("request", lambda req: urls.append(req.url) if req.method == "GET" else None)
    page.reload(wait_until="networkidle")
    page.locator(".holding").scroll_into_view_if_needed()
    expect(page.locator(".price-trend svg")).to_be_visible()
    assert book + "/analysis?benchmark=3&compact=true" in urls
    assert book + f"/products/{product}/chart?compact=true" in urls
    assert not any("/trades" in url for url in urls)
    page.locator(".mobile-nav").get_by_text("财务").click()
    cards = page.locator(".trade-card")
    more = page.get_by_role("button", name="查看更多交易")
    expect(cards).to_have_count(16)
    assert [url for url in urls if "/trades" in url] == [book + "/trades?limit=16"]
    page.route("**/trades?*cursor=*", lambda route: route.fulfill(status=503, json={"detail": "暂时失败"}), times=1)
    more.click()
    expect(page.get_by_text("暂时失败")).to_be_visible()
    expect(cards).to_have_count(16)
    page.get_by_role("button", name="重试加载").click()
    expect(cards).to_have_count(32)
    more.click()
    expect(cards).to_have_count(34)
    assert cards.locator(".trade-note").all_text_contents() == [f"记录{i}" for i in range(34, 0, -1)]
    expect(more).to_have_count(0)

    cards.first.get_by_role("button", name="更正").click()
    dialog = page.locator("dialog")
    dialog.locator("[name=date]").fill(str(today() - timedelta(days=1)))
    dialog.get_by_role("button", name="保存更正").click()
    expect(cards).to_have_count(16)
    expect(cards.first.locator(".trade-note")).to_have_text("记录33")
    assert [url for url in urls if "/trades" in url][-1] == book + "/trades?limit=16"

    # A second client invalidates the cursor. Restart rather than combining two snapshots.
    buy(35)
    more.click()
    expect(page.get_by_text("流水范围已变更", exact=False)).to_be_visible()
    expect(cards).to_have_count(0)
    page.get_by_role("button", name="重试", exact=True).click()
    expect(cards.first.locator(".trade-note")).to_have_text("记录35")
    held = []
    page.route("**/trades?*cursor=*", lambda route: held.append((route, route.fetch())), times=1)
    more.click()
    expect(page.get_by_role("button", name="加载中…")).to_be_disabled()
    page.get_by_text("卖出", exact=True).click()
    expect(page.get_by_text("没有符合筛选条件的交易")).to_be_visible()
    route, response = held.pop()
    route.fulfill(response=response)
    page.wait_for_load_state("networkidle")
    expect(cards).to_have_count(0)
    choose(page.locator(".topbar").get_by_label("切换账本"), "family")
    expect(cards).to_have_count(16)
    expect(cards.get_by_role("button", name="更正")).to_have_count(0)
    assert api + "/family/trades?limit=16" in urls
    choose(page.locator(".topbar").get_by_label("切换账本"), "1")
    page.locator(".mobile-nav").get_by_text("总览").click()
    page.route("**/ledgers/1/valuations", lambda route: held.append(route))
    page.get_by_role("button", name="更新估值").click()
    expect(page.get_by_role("button", name="估值中…")).to_be_disabled()
    choose(page.locator(".topbar").get_by_label("切换账本"), "family")
    expect(page.locator("main")).to_contain_text("当前为只读视角")
    held.pop().fulfill(json={"id": 1, "status": "completed", "message": "旧账本估值完成"})
    page.wait_for_load_state("networkidle")
    expect(page.locator("body")).not_to_contain_text("旧账本估值完成")

    # Verify the array fallback during a rolling rollout against a pre-pagination server.
    page.route("**/family/trades?*", lambda route: route.fulfill(status=404, json={"detail": "Not Found"}), times=1)
    page.locator(".mobile-nav").get_by_text("财务").click()
    expect(cards).to_have_count(35)
    expect(cards.first.locator(".trade-note")).to_have_text("记录35")

    # A successful family read may silently exclude a revoked ledger. A cursor
    # conflict can also be a normal edit and should keep the user's chosen view.
    switch = page.locator(".topbar").get_by_label("切换账本")
    for i in (1, 2):
        token = page.request.post(book + "/invites", headers=headers).json()["invite"]
        viewer = page.request.post(api + "/auth/register", data=dict(
            username="viewer" + str(i), password="pass1234", invite=token)).json()
        page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", viewer)
        page.reload(wait_until="networkidle")
        choose(switch, "family")
        expect(page.locator(".holding")).to_contain_text("分页测试")
        if i == 1:
            page.locator(".mobile-nav").get_by_text("财务").click()
            expect(cards).to_have_count(16)
            expect(cards.first).to_contain_text("我的账本 #1")
            buy(36)
            more.click()
            expect(page.get_by_text("流水范围已变更", exact=False)).to_be_visible()
            page.get_by_role("button", name="重试", exact=True).click()
            expect(cards.first.locator(".trade-note")).to_have_text("记录36")
        assert page.request.delete(book + "/grants/" + str(viewer["user_id"]), headers=headers).ok
        if i == 1:
            more.click()
        else:
            page.locator(".mobile-nav").get_by_text("收益").click()
        expect(page.get_by_text("家庭账本范围已变化", exact=False)).to_be_visible()
        page.wait_for_load_state("networkidle")
        expect(page.locator("main")).not_to_contain_text("分页测试")
        expect(page.locator(".holding")).to_have_count(0)
        expect(cards).to_have_count(0)
        expect(page.locator("main")).to_contain_text("当前为只读视角")
    print("Compact overview and paged personal/family history passed")


if __name__ == "__main__":
    main(exercise, seed)
