"""Exercise the Web entry dialog against a temporary ledger and the built client."""
import os
from datetime import timedelta
from decimal import Decimal
from pathlib import Path
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today
from ledger.market import daily, record
from scripts.web_import_e2e import choose, main


def seed(db):
    for code in ("270002", "040046", "270048"):
        for offset, value in ((15, "1"), (10, "1.1"), (9, "1.06"), (1, "1.18"), (0, "1.21")):
            day = today() - timedelta(days=offset)
            record(db, ("FUND", code, "nav", "CNY"), dict(
                market="FUND", code=code, kind="nav", currency="CNY", value=Decimal(value),
                as_of=daily(str(day)), session="nav", fetched_at=daily(str(day)), business_date=day,
                source="fixture", status="fresh"))


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 1366, "height": 850})
    page.set_default_timeout(7000)
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="entry", password="test12345", invite=invite)).json()

    def post(path, **data):
        response = page.request.post(api + "/ledgers/1/" + path, data=data,
                                     headers={"Authorization": "Bearer " + auth["access_token"]})
        assert response.ok, response.text()
        return response.json()["id"]

    def snap(name):
        if os.getenv("VESTIO_SHOTS"):
            page.wait_for_load_state("networkidle")
            page.evaluate("() => Promise.all(document.getAnimations().filter(a => a.effect.getTiming().iterations !== Infinity).map(a => a.finished.catch(() => {})))")
            page.screenshot(path=Path(os.environ["VESTIO_SHOTS"]) / (name + ".png"), full_page=name == "overview")

    a = post("accounts", name="长期", platform="支付宝")
    b = post("accounts", name="定投", platform="广发基金")
    for code, name, kind, account, qty in [
        ("270002", "广发稳健增长混合A", "fund", a, "75000"),
        ("040046", "华安纳斯达克100联接A", "qdii", a, "35000"),
        ("270048", "广发纯债债券A", "fund", b, "54000"),
    ]:
        product = post("products", kind=kind, name=name, market="FUND", currency="CNY", code=code)
        post("trades?request_id=" + str(uuid4()), product_id=product, account_id=account,
             date=str(today()-timedelta(days=15)), kind="buy", quantity=qty, price="1")
    post("products", kind="money", name="天弘余额宝", market="FUND", currency="CNY", code="000198")
    page.goto(origin)
    page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
    page.reload(wait_until="networkidle")
    snap("overview")
    page.get_by_label("平台筛选").get_by_text("广发基金", exact=True).click()
    page.get_by_role("button", name="广发纯债债券A", exact=True).click()
    page.get_by_role("button", name="返回总览").click()
    expect(page.locator(".holding")).to_have_count(1)
    page.get_by_label("平台筛选").get_by_text("全部", exact=True).click()

    add = page.get_by_role("button", name="＋ 新增", exact=True)
    add.click()
    dialog = page.locator("dialog.trade-dialog")
    lookup = dialog.get_by_role("combobox", name="标的", exact=True)
    lookup.fill("广发基金")
    expect(dialog.get_by_role("option")).to_have_count(1)
    lookup.press("Enter")
    expect(dialog.locator("[name=account_id]")).to_have_value(str(b))
    dialog.locator("[name=quantity]").fill("100")
    dialog.locator("[name=price]").fill("1.2345")
    dialog.locator("[name=fee]").fill("1")
    expect(dialog.locator(".trade-preview")).to_contain_text("¥124.45")
    snap("trade")
    lookup.click()
    snap("search")
    lookup.press("Escape")
    dialog.get_by_role("tab", name="资金").click()
    confirm = page.locator("dialog.confirm-dialog")
    confirm.get_by_role("button", name="取消").click()
    expect(dialog.locator("[name=price]")).to_have_value("1.2345")
    dialog.get_by_role("tab", name="资金").click()
    confirm.get_by_role("button", name="放弃并切换").click()
    expect(confirm).to_have_count(0)
    dialog.locator("[name=amount]").fill("6000.01")
    snap("funds-modal")
    dialog.get_by_role("button", name="保存流水").click()
    expect(dialog).to_have_count(0)
    expect(page.locator(".cash-row")).to_contain_text("6,000.01")

    page.set_viewport_size({"width": 360, "height": 800})
    expect(page.get_by_role("navigation", name="移动端导航")).to_be_visible()
    expect(add).to_have_count(1)
    add.click()
    dialog.get_by_role("tab", name="货基余额").click()
    expect(dialog.get_by_role("button", name="保存交易")).to_be_disabled()
    choose(dialog.get_by_label("投资账户"), str(a))
    dialog.locator("[name=balance]").fill("1999.45")
    dialog.locator("[name=income]").fill("9.45")
    assert dialog.evaluate("e => e.scrollWidth <= e.clientWidth")
    snap("money-mobile")
    dialog.get_by_role("button", name="保存交易").click()
    expect(dialog).to_have_count(0)
    expect(page.locator(".holding").filter(has_text="天弘余额宝")).to_contain_text("1,999.45")
    page.get_by_role("button", name="更新余额").click()
    expect(dialog.get_by_role("tab", name="货基余额")).to_have_attribute("aria-selected", "true")
    page.keyboard.press("Escape")
    expect(dialog).to_have_count(0)
    page.set_viewport_size({"width": 1366, "height": 850})
    for label in ("收益", "财务", "设置"):
        page.get_by_role("button", name=label, exact=True).click()
        snap(label)
    assert not errors, errors
    print("Web entry tabs, platform search, preview, discard, cash and money fund passed")


if __name__ == "__main__":
    main(exercise, seed)
