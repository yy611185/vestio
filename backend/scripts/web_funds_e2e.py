"""Run after building web/dist. Uses only a temporary fixture."""
import os
from pathlib import Path
from playwright.sync_api import expect
from scripts.web_import_e2e import choose, main


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 1280, "height": 850})
    page.set_default_timeout(8500)
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="owner", password="pass1234", invite=invite)).json()
    headers = {"Authorization": "Bearer " + auth["access_token"]}
    for name in ("证券", "基金"):
        assert page.request.post(api + "/ledgers/1/accounts", headers=headers, data={
            "platform": "自选平台", "name": name}).ok
    page.goto(origin)
    page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
    page.reload(wait_until="networkidle")
    page.on("dialog", lambda d: d.accept())
    def snap(label):
        page.wait_for_load_state("networkidle")
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
        if os.getenv("VESTIO_SHOTS"):
            page.screenshot(path=str(Path(os.environ["VESTIO_SHOTS"]) / (label + ".png")))
    page.get_by_role("button", name="设置", exact=True).click()
    snap("settings")
    page.locator(".preferences nav").get_by_text("账本与账户").click()
    snap("accounts")
    page.get_by_role("button", name="财务", exact=True).click()
    page.get_by_role("tab", name="现金").click()
    def record(kind, amount):
        page.get_by_text("记录资金或转仓").click()
        choose(page.get_by_label("变动类型"), kind)
        page.locator("[name=amount]").fill(amount)
        if kind == "transfer":
            choose(page.get_by_label("转入账户"), "2")
        page.get_by_text("保存流水").click()
        expect(page.locator(".entry-grid")).to_have_count(0)
        page.wait_for_load_state("networkidle")
    record("opening", "500")
    page.get_by_role("button", name="撤销", exact=True).click()
    expect(page.get_by_text("结算起点", exact=False)).to_contain_text("未启用")
    page.get_by_role("button", name="取消", exact=True).click()
    record("transfer", "30")
    expect(page.locator("main")).to_contain_text("¥470.00")
    # Hold a response until the form's exit transition would have completed.
    held = []
    def intercept(route):
        if route.request.method == "POST":
            held.append(route)
        else:
            route.continue_()
    page.route("**/funds?request_id=*", intercept)
    page.get_by_text("记录资金或转仓").click()
    page.locator("[name=amount]").fill("123.45")
    page.get_by_text("保存流水").click()
    expect(page.get_by_text("记录资金或转仓")).to_be_disabled()
    page.wait_for_timeout(500)
    held.pop().fulfill(status=422, json={"detail": "请核对测试金额"})
    expect(page.get_by_text("请核对测试金额")).to_be_visible()
    expect(page.locator("[name=amount]")).to_have_value("123.45")
    page.get_by_text("保存流水").click()
    page.get_by_role("button", name="设置", exact=True).click()
    page.get_by_role("button", name="财务", exact=True).click()
    page.get_by_role("tab", name="现金").click()
    expect(page.get_by_text("记录资金或转仓")).to_be_disabled()
    first = held.pop()
    first.fulfill(status=408, json={"detail": "响应超时"})
    expect(page.get_by_text("重试原请求", exact=True)).to_be_visible()
    page.get_by_role("button", name="隐藏金额", exact=True).click()
    expect(page.locator("main")).not_to_contain_text("123.45")
    page.get_by_role("button", name="显示金额", exact=True).click()
    page.get_by_text("重试原请求", exact=True).click()
    expect(page.get_by_text("记录资金或转仓")).to_be_disabled()
    expect(page.get_by_text("重试原请求", exact=True)).to_have_count(0)
    second = held.pop()
    assert second.request.url == first.request.url
    assert second.request.post_data == first.request.post_data
    second.fulfill(status=422, json={"detail": "测试请求未写入"})
    expect(page.get_by_text("记录资金或转仓")).to_be_enabled()
    page.unroute("**/funds?request_id=*", intercept)
    page.set_viewport_size({"width": 360, "height": 800})
    page.get_by_role("tab", name="对账").click()
    page.get_by_text("新建对账").click()
    page.locator("[name=actual]").fill("471")
    page.get_by_text("计算差额并保存").click()
    expect(page.locator("main")).to_contain_text("差额 1 CNY")
    expect(page.locator("main")).to_contain_text("核对时")
    snap("funds")
    page.get_by_role("button", name="隐藏金额", exact=True).click()
    expect(page.locator("main")).not_to_contain_text("470.00")
    expect(page.locator("main")).not_to_contain_text("差额 1 CNY")
    page.get_by_role("button", name="显示金额", exact=True).click()
    page.get_by_role("button", name="设置", exact=True).click()
    snap("mobile-settings")
    page.locator(".preferences nav").get_by_text("数据与导出").click()
    with page.expect_download() as event:
        page.get_by_text("导出全部资金与对账 CSV").click()
    assert "资金与对账" in event.value.suggested_filename
    print("Funds and settings desktop/mobile passed")


if __name__ == "__main__":
    main(exercise)
