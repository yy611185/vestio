"""Run with python -m scripts.web_security_e2e after building web/dist."""
from playwright.sync_api import expect

from scripts.web_import_e2e import choose, main


def exercise(browser, origin, root, invite):
    page = browser.new_page(viewport={"width": 360, "height": 800})
    page.set_default_timeout(9000)
    api = origin + "/api/v1"
    auth = page.request.post(api + "/auth/register", data=dict(
        username="tester", password="pass1234", invite=invite)).json()
    headers = {"Authorization": "Bearer " + auth["access_token"]}
    path = api + "/ledgers/1/"
    assert page.request.post(path + "accounts", headers=headers, data={
        "platform": "IBKR", "name": "old"}).ok
    assert page.request.post(path + "invites", headers=headers).ok
    page.goto(origin)
    page.evaluate("a => sessionStorage.setItem('wealth.auth', JSON.stringify(a))", auth)
    page.reload(wait_until="networkidle")
    page.on("dialog", lambda dialog: dialog.accept())
    settings = page.get_by_role("button", name="设置", exact=True)
    settings.click()
    nav = page.locator(".preferences nav")
    nav.get_by_text("账本与账户").click()
    choose(page.get_by_label("管理对象"), "1")
    page.locator(".settings [name=name]").fill("长期")
    page.get_by_role("button", name="保存账户").click()
    expect(page.get_by_text("账户资料已更新")).to_be_visible()
    page.wait_for_load_state("networkidle")
    nav.get_by_text("家庭共享").click()
    page.get_by_text("未使用的邀请（1）").click()
    page.get_by_role("button", name="撤销邀请").click()
    page.locator("dialog.confirm-dialog").get_by_role("button", name="取消").click()
    expect(page.get_by_text("未使用的邀请（1）")).to_be_visible()
    page.get_by_role("button", name="撤销邀请").click()
    page.locator("dialog.confirm-dialog").get_by_role("button", name="确认撤销").click()
    expect(page.get_by_text("未使用的邀请（0）")).to_be_visible()
    nav.get_by_text("系统状态").click()
    expect(page.get_by_text("数据库版本", exact=False)).to_be_visible()
    nav.get_by_text("数据与导出").click()
    page.get_by_text("账本操作记录").click()
    expect(page.locator(".activity strong").filter(has_text="编辑投资账户")).to_be_visible()
    nav.get_by_text("登录与安全").click()
    page.get_by_text("登录设备（1）").click()
    expect(page.locator(".security").get_by_text("当前设备", exact=False)).to_be_visible()
    page.get_by_text("修改密码", exact=True).first.click()
    for key, value in [("old", "pass1234"), ("new", "pass2345"), ("repeat", "pass2345")]:
        page.locator(f".security [name={key}]").fill(value)
    assert page.evaluate("document.documentElement.scrollWidth <= document.documentElement.clientWidth")
    page.get_by_role("button", name="修改密码并注销全部设备").click()
    expect(page.get_by_text("密码已更新，请使用新密码登录。")).to_be_visible()
    assert page.request.get(path + "accounts", headers=headers).status == 401
    print("Security E2E passed")


if __name__ == "__main__":
    main(exercise)
