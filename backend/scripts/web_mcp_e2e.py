"""Check the Web authorization flow with an isolated SQLite account."""
from playwright.sync_api import expect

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
    print("Web MCP token lifecycle passed")


if __name__ == "__main__":
    main(exercise)
