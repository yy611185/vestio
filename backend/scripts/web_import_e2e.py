"""Run from backend with python -m scripts.web_import_e2e after building web/dist."""
import os
import socket
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
from time import sleep

import uvicorn
from fastapi.staticfiles import StaticFiles
from openpyxl import load_workbook
from playwright.sync_api import expect, sync_playwright

from ledger.api import create_app, issue
from ledger.calc import today
from ledger.db import write


def choose(trigger, value):
    # Scrolling closes an open list, so let the click's auto-scroll settle first.
    trigger.scroll_into_view_if_needed()
    trigger.evaluate("() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))")
    trigger.click()
    list_id = trigger.get_attribute("aria-controls")
    trigger.page.locator(f'[id="{list_id}"] [role="option"][data-value="{value}"]').click()


def exercise(browser, origin, root, invite):
    page = browser.new_page()
    page.set_default_timeout(9000)
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(origin, wait_until="networkidle")
    expect(page).to_have_title("维序 Vestio")
    expect(page.locator("h1")).to_have_text("维序 Vestio")
    expect(page.get_by_text("个人投资与资产管理平台")).to_be_visible()
    page.get_by_role("button", name="使用邀请码注册").click()
    page.locator("[name=username]").fill("owner")
    page.locator("[name=password]").fill("test12345")
    page.locator("[name=invite]").fill(invite)
    page.get_by_text("注册并登录").click()
    expect(page.locator(".topbar .brand")).to_contain_text("维序")
    expect(page.locator(".topbar .brand small")).to_have_text("Vestio")
    page.locator(".topbar nav").get_by_text("财务").click()
    add_btn = page.get_by_role("button", name="更多新增操作", exact=True)
    add_btn.click()
    page.get_by_role("menuitem", name="批量导入").click()
    with page.expect_download() as event:
        page.get_by_text("下载专属 Excel 模板").click()
    download = event.value
    assert download.suggested_filename == "维序Vestio_批量导入模板.xlsx"
    path = root / download.suggested_filename
    download.save_as(path)
    book = load_workbook(path)
    for n in (2, 3):
        for col, value in enumerate(["测试平台", "长期", "QDII", "", "014978", "海外基金", "",
                                     today(), "买入", 10, "1.123456789"], 1):
            book.active.cell(n, col, value)
    book.save(path)
    page.locator("input[type=file]").set_input_files(path)
    expect(page.locator("footer")).to_contain_text("待导入 2 笔")
    expect(page.locator(".import-table")).to_contain_text("与表格第 2 行重复")
    page.get_by_text("仅看异常行").click()
    expect(page.locator(".import-table tbody tr")).to_have_count(1)
    with page.expect_response("**/import/preview") as response:
        page.get_by_role("switch").click()
    assert response.value.json()["skip_duplicates"]
    expect(page.locator("footer")).to_contain_text("待导入 1 笔")
    expect(page.locator(".import-new")).to_contain_text("海外基金")
    if os.getenv("VESTIO_SCREENSHOT"):
        page.screenshot(path=os.environ["VESTIO_SCREENSHOT"])
    # Lose the first success response after the real server commits. A manual
    # retry must reuse the preview, file and duplicate policy and write only once.
    page.evaluate("""() => {
        const original = window.fetch
        window.fetch = async (...args) => {
            const result = await original(...args)
            if (String(args[0]).endsWith('/import/commit') && result.ok) {
                window.fetch = original
                await new Promise(resolve => { window.dropResponse = resolve })
                throw new TypeError('Connection lost')
            }
            return result
        }
    }""")
    page.get_by_text("确认导入").click()
    page.wait_for_function("typeof window.dropResponse === 'function'")
    expect(page.locator(".hub-tabs button:disabled")).to_have_count(5)
    expect(page.locator(".dialog-header button")).to_be_disabled()
    page.keyboard.press("Escape")
    expect(page.locator("dialog.create-hub")).to_be_visible()
    page.evaluate("window.dropResponse()")
    expect(page.get_by_text("可在此重试同一批次", exact=False)).to_be_visible()
    page.get_by_text("确认导入").click()
    expect(page.get_by_text("已导入 1 笔交易", exact=False)).to_be_visible()
    page.get_by_role("button", name="卡片", exact=True).click()
    expect(page.locator(".trade-card")).to_have_count(1)
    expect(page.locator(".trade-card")).to_contain_text("海外基金")
    expect(page.locator(".trade-card")).to_contain_text("长期")
    page.get_by_role("button", name="紧凑对账表", exact=True).click()
    expect(page.locator("tbody tr")).to_have_count(1)
    expect(page.locator("tbody")).to_contain_text("长期 / 海外基金")
    page.get_by_role("button", name="卡片", exact=True).click()
    page.locator(".topbar nav").get_by_text("总览").click()
    expect(page.locator("main")).to_contain_text("海外基金")
    page.locator(".topbar nav").get_by_text("设置").click()
    page.locator(".preferences nav").get_by_text("数据与导出").click()
    entry = page.get_by_role("button", name="批量导入")
    entry.click()
    # Importing both buys again would cover this sale. Skipping them must block it.
    for col, value in enumerate(["测试平台", "长期", "QDII", "", "014978", "海外基金", "",
                                 today(), "卖出", 20, "2"], 1):
        book.active.cell(4, col, value)
    book.save(path)
    page.locator("input[type=file]").set_input_files(path)
    expect(page.get_by_text("确认导入")).to_be_enabled()
    page.get_by_role("switch").click()
    expect(page.locator(".import-table")).to_contain_text("卖出份额超过可用持仓")
    expect(page.get_by_text("确认导入")).to_be_disabled()
    page.get_by_role("button", name="关闭", exact=True).click()
    page.get_by_role("button", name="放弃并关闭").click()
    page.set_viewport_size({"width": 390, "height": 844})
    expect(page.locator(".topbar .brand")).to_contain_text("维序")
    expect(page.locator(".topbar .brand small")).to_have_text("Vestio")
    choose(page.get_by_label("切换账本"), "family")
    expect(page.locator("main")).to_contain_text("当前为只读视角")
    expect(entry).to_have_count(0)
    expect(add_btn).to_have_count(0)
    expect(page.get_by_role("button", name="＋ 新增", exact=True)).to_have_count(0)
    page.locator(".mobile-nav").get_by_text("财务").click()
    expect(entry).to_have_count(0)
    expect(add_btn).to_have_count(0)
    expect(page.get_by_role("button", name="＋ 新增", exact=True)).to_have_count(0)
    expect(page.locator(".trade-card")).to_have_count(1)
    expect(page.locator(".trade-actions")).to_have_count(0)

    token = page.evaluate("JSON.parse(sessionStorage.getItem('wealth.auth')).access_token")
    api = origin + "/api/v1"
    headers = {"Authorization": "Bearer " + token}
    code = page.request.post(api + "/ledgers/1/invites", headers=headers).json()["invite"]
    viewer = page.request.post(api + "/auth/register", data=dict(username="viewer", password="test12345", invite=code))
    assert viewer.ok
    page.evaluate("auth => sessionStorage.setItem('wealth.auth', JSON.stringify(auth))", viewer.json())
    page.reload(wait_until="networkidle")
    choose(page.get_by_label("切换账本"), "1")
    expect(page.locator("main")).to_contain_text("你拥有只读查看权限")
    for label in ("财务", "设置"):
        page.locator(".mobile-nav").get_by_text(label).click()
        expect(entry).to_have_count(0)
        expect(add_btn).to_have_count(0)
        expect(page.get_by_role("button", name="＋ 新增", exact=True)).to_have_count(0)
        if label == "财务":
            expect(page.locator(".trade-card")).to_have_count(1)
            expect(page.locator(".trade-actions")).to_have_count(0)
    page.locator(".preferences nav").get_by_text("账本与账户").click()
    page.get_by_role("button", name="创建账本").click()
    hub = page.locator("dialog.create-hub")
    expect(hub.get_by_role("tab")).to_have_count(1)
    expect(hub.get_by_role("tab")).to_have_text("新增账本")
    expect(hub.locator(".reference-list")).to_contain_text("只读共享")
    assert not errors, errors
    print("Vestio Chrome E2E passed: brand, template, preview, duplicate skip, commit, refresh, permissions")


def main(exercise=exercise, seed=None):
    with TemporaryDirectory() as directory, socket.socket() as sock:
        root = Path(directory)
        app = create_app("sqlite:///" + (root / "ledger.db").as_posix())
        with app.state.sessions() as db, write(db):
            invite = issue(db, None)["invite"]
            if seed:
                seed(db)
        app.mount("/", StaticFiles(directory=Path(__file__).resolve().parents[2] / "web/dist", html=True))
        sock.bind(("127.0.0.1", 0))
        origin = "http://127.0.0.1:" + str(sock.getsockname()[1])
        server = uvicorn.Server(uvicorn.Config(app, log_level="warning"))
        thread = Thread(target=server.run, kwargs={"sockets": [sock]}, daemon=True)
        thread.start()
        try:
            while not server.started and thread.is_alive():
                sleep(0.05)
            with sync_playwright() as playwright:
                browser = playwright.chromium.launch(channel=os.getenv("VESTIO_BROWSER", "chrome"))
                exercise(browser, origin, root, invite)
                browser.close()
        finally:
            server.should_exit = True
            thread.join()
            app.state.engine.dispose()


if __name__ == "__main__":
    main()
