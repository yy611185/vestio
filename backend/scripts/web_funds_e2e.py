"""Run after building web/dist. Uses only a temporary fixture."""
import os
from pathlib import Path
from playwright.sync_api import expect
from scripts.web_import_e2e import main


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
    page.get_by_role("button", name="资金与对账").click()
    def record(kind, amount):
        page.get_by_text("记录资金或转仓").click()
        page.get_by_label("变动类型").select_option(kind)
        page.locator("[name=amount]").fill(amount)
        if kind == "transfer":
            page.locator("[name=target]").select_option("2")
        page.get_by_text("保存流水").click()
        expect(page.locator(".entry-grid")).to_have_count(0)
        page.wait_for_load_state("networkidle")
    record("opening", "500")
    record("transfer", "30")
    expect(page.locator("main")).to_contain_text("¥470.00")
    page.set_viewport_size({"width": 360, "height": 800})
    page.get_by_text("新建对账").click()
    page.locator("[name=actual]").fill("471")
    page.get_by_text("计算差额并保存").click()
    expect(page.locator("main")).to_contain_text("差额 1 CNY")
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
