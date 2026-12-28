"""Check the Web authorization flow with an isolated SQLite account."""
from uuid import uuid4

from playwright.sync_api import expect

from ledger.calc import today

from .web_import_e2e import main


def exercise(browser, origin, root, invite):
    page = browser.new_page()
    page.set_default_timeout(9000)
    page.goto(origin)
    page.get_by_role("button", name="使用邀请码注册").click()
    page.locator("[name=username]").fill("mcpowner")
    page.locator("[name=password]").fill("test12345")
    page.locator("[name=invite]").fill(invite)
    page.get_by_text("注册并登录").click()
    page.locator(".topbar nav").get_by_text("设置").click()
    page.locator(".preferences nav").get_by_text("AI 与 MCP").click()
    panel = page.locator(".mcp-settings")
    panel.get_by_role("button", name="创建令牌").click()
    panel.locator("[name=name]").fill("Hermes")
    panel.locator("[name=ledger]").first.check()
    panel.get_by_text("生成只读令牌").click()
    token = panel.locator(".mcp-secret code").inner_text()
    assert token.startswith("vestio_mcp_")
    panel.get_by_text("已保存，关闭").click()
    expect(panel.locator(".mcp-secret")).to_have_count(0)
    assert not page.evaluate("t => [sessionStorage, localStorage].some(s => JSON.stringify(s).includes(t))", token)
    query = origin + "/api/v1/mcp/query/"
    headers = {"Authorization": "Bearer " + token}
    assert page.request.post(query + "list_ledgers", data={}, headers=headers).ok
    assert page.request.post(query + "list_trades", data={"ledger_id": 1}, headers=headers).status == 403
    panel.get_by_text("刷新列表和记录").click()
    panel.get_by_text("最近访问记录", exact=False).first.click()
    expect(panel).to_contain_text("HTTP 403")
    panel.locator("article").get_by_text("撤销", exact=True).click()
    page.locator("dialog").get_by_role("button", name="撤销", exact=True).click()
    expect(panel.locator("article")).to_contain_text("已撤销")
    assert page.request.post(query + "list_ledgers", data={}, headers=headers).status == 401
    panel.get_by_role("button", name="创建令牌").click()
    panel.locator("[name=name]").fill("助手")
    panel.locator("[name=ledger]").first.check()
    write = panel.get_by_label("提交待确认交易草稿")
    expect(write).to_be_disabled()
    panel.get_by_label("交易流水").check()
    write.check()
    panel.get_by_label("持仓与估值").uncheck()
    expect(write).not_to_be_checked()
    expect(write).to_be_disabled()
    panel.get_by_label("持仓与估值").check()
    write.check()
    panel.get_by_text("生成可提交草稿的令牌").click()
    headers = {"Authorization": "Bearer " + panel.locator(".mcp-secret code").inner_text()}
    panel.get_by_text("已保存，关闭").click()
    owner = page.evaluate("JSON.parse(sessionStorage.getItem('wealth.auth')).access_token")
    session = {"Authorization": "Bearer " + owner}
    ledger = origin + "/api/v1/ledgers/1/"
    account = page.request.post(ledger + "accounts", headers=session, data=dict(platform="券商", name="长期"))
    product = page.request.post(ledger + "products", headers=session, data=dict(
        market="NASDAQ", kind="us_stock", code="AAPL", name="苹果", currency="USD"))
    trade = dict(account_id=account.json()["id"], product_id=product.json()["id"], kind="buy",
                 date=str(today()), quantity="2", price="10.123456789", fee="0.03", note="交易复核")

    def trades():
        return page.request.post(query + "list_trades", data={"ledger_id": 1}, headers=headers).json()["items"]

    for button, action in [("拒绝", "确认拒绝"), ("确认新增", "确认入账")]:
        payload = dict(ledger_id=1, request_id=str(uuid4()), trade=trade)
        for _ in range(2):
            response = page.request.post(query + "preview_trade", data=payload, headers=headers)
            assert response.ok, response.text()
        assert not trades()
        panel.get_by_text("刷新草稿").click()
        expect(panel.locator(".mcp-preview")).to_have_count(1)
        panel.get_by_role("button", name=button, exact=True).click()
        dialog = page.locator("dialog.confirm-dialog")
        for label in ["券商 / 长期", "苹果", "NASDAQ AAPL", "金额 20.246913578 USD", "费用 0.03", "交易复核", "来源令牌 助手"]:
            expect(dialog).to_contain_text(label)
        dialog.get_by_text("取消").click()
        expect(dialog).to_have_count(0)
        assert not trades()
        panel.get_by_role("button", name=button, exact=True).click()
        dialog.get_by_text(action).click()
        expect(panel.get_by_text("暂无待确认交易")).to_be_visible()
        expect(dialog).to_have_count(0)
        if button == "拒绝":
            assert not trades()
    records = trades()
    assert len(records) == 1 and records[0]["price"] == trade["price"]
    print("Web MCP token lifecycle and trade draft review passed")


if __name__ == "__main__":
    main(exercise)
