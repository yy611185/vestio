"""Run python -m scripts.web_hk_e2e after building web/dist."""
from playwright.sync_api import expect

from scripts.web_import_e2e import choose, main


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 1280, "height": 900})
    page.set_default_timeout(7000)
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="hktest", password="test12345", invite=invite)).json()
    headers = {"Authorization": "Bearer " + auth["access_token"]}
    account = page.request.post(api + "/ledgers/1/accounts", headers=headers,
                                data=dict(name="港股账户", platform="长桥")).json()
    page.goto(origin)
    page.evaluate("auth => sessionStorage.setItem('wealth.auth', JSON.stringify(auth))", auth)
    page.reload(wait_until="networkidle")
    dialog = page.locator("dialog")
    page.get_by_role("button", name="＋ 新增", exact=True).click()
    page.get_by_role("menuitem", name="新增标的").click()
    expect(dialog.get_by_role("tab", name="新增标的")).to_have_attribute("aria-selected", "true")
    dialog.get_by_label("标的名称").fill("腾讯控股")
    dialog.get_by_role("tab", name="新增账户").click()
    discard = page.locator("dialog.confirm-dialog")
    discard.get_by_role("button", name="取消").click()
    expect(discard).to_have_count(0)
    expect(dialog.get_by_label("标的名称")).to_have_value("腾讯控股")
    choose(dialog.get_by_label("资产类别"), "hk_stock")
    dialog.locator("[name=code]").fill("0700.HK")
    dialog.locator("[type=submit]").click()
    expect(dialog).not_to_be_visible()
    page.wait_for_load_state("networkidle")
    page.get_by_role("button", name="＋ 新增", exact=True).click()
    page.get_by_role("menuitem", name="记一笔").click()
    choose(dialog.get_by_label("投资账户"), str(account["id"]))
    dialog.get_by_label("标的", exact=True).click()
    dialog.get_by_role("option", name="腾讯控股").click()
    expect(dialog).to_contain_text("交易原币 HKD")
    dialog.get_by_role("button", name="买入").click()
    dialog.locator("[name=quantity]").fill("2")
    dialog.locator("[name=price]").fill("100.125")
    expect(dialog).to_contain_text("HK$200.25")
    dialog.locator("[type=submit]").click()
    expect(dialog).not_to_be_visible()
    # A missing FX rate stays visible as a missing value, never as zero.
    expect(page.locator(".header-fx-strip")).to_contain_text("HKD")
    expect(page.locator(".hero")).to_contain_text("待估值")
    expect(page.locator(".band")).to_have_count(0)
    expect(page.locator(".band-legend")).to_contain_text("待估值")
    expect(page.locator(".holding")).to_contain_text("待估值")
    expect(page.locator(".holding")).not_to_contain_text("¥0.00")
    expect(page.locator(".holding .asset-tag.hk_stock")).to_have_text("港股")
    page.get_by_role("button", name="腾讯控股", exact=True).click()
    expect(page.locator(".history")).to_contain_text("HKD/CNY")
    expect(page.locator(".history")).to_contain_text("100.125")
    expect(page.locator("main")).to_contain_text("00700")
    expect(page.locator("main")).to_contain_text("FIFO 剩余成本批次")
    page.set_viewport_size({"width": 360, "height": 800})
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    page.locator(".mobile-nav").get_by_text("历史").click()
    expect(page.locator(".trade-card")).to_contain_text("HK$100.125")
    page.get_by_role("button", name="更正").click()
    expect(dialog.get_by_role("tab")).to_have_count(0)
    expect(dialog.get_by_role("heading", name="更正交易")).to_be_visible()
    expect(dialog.locator("[name=price]")).to_have_value("100.125")
    dialog.locator("[name=price]").fill("111.125")
    dialog.locator("[type=submit]").click()
    expect(dialog).not_to_be_visible()
    expect(page.locator("main")).to_contain_text("HK$222.25")
    print("Hong Kong product, trade, history, correction and mobile layout passed")


if __name__ == "__main__":
    main(exercise)
