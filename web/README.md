# 维序 Vestio Web

需要 Node.js 24。后端配置和首个邀请码签发见 [后端 README](../backend/README.md)。

```powershell
cd web
npm ci
npm run dev
```

打开终端显示的 Vite 地址。开发代理将 `/api/` 路径前缀转发到 `http://127.0.0.1:8000`。生产默认同源访问 `/api/v1`。可在 `.env.local` 中设置 `VITE_API_BASE`，值包含 `/api/v1` 前缀。覆盖为不同源地址时，那个服务需要允许网页源的跨域访问及导出响应头读取。生产也可在构建时传入同名 Docker build arg。

```powershell
npm run build
npm test
```

`npm test` 使用与网页相同的 API 客户端。它在随机端口启动真实 Uvicorn 服务，使用一次性 SQLite 数据库并在结束时清理进程与文件。默认使用 `backend/.venv` 的 Python，可通过 `LEDGER_TEST_PYTHON` 指定其他已安装后端依赖的解释器。

生产镜像通过 `docker build -t vestio-web ./web` 构建。Nginx 提供 SPA 回退，并将 `/api/` 转发至同一 Docker 网络中名为 `api` 的服务（8000 端口）。Web 容器监听 8080，生产由 Caddy 提供 HTTPS，见 [部署手册](../DEPLOY.md)。登录凭证保存在当前标签页 sessionStorage，退出时请求注销当前会话。

## Web 入口

- 总览展示净资产走势、收益构成、配置和持仓。可从持仓进入标的详情，从页面顶部查看估值提示，在总览和收益页更新估值。
- 财务包含交易、现金和对账。桌面交易默认按月分组，也可切换为卡片或紧凑对账表。
- 所有者点击「＋ 新增」录入交易、资金或货基余额。旁边的菜单保留批量导入、登记标的、账户和账本入口。窄屏使用底部中央加号记账，其他操作在顶部更多菜单中。

## 浏览器验收

先在 web 目录执行 `npm run build`。以下命令从项目根目录运行，需要已安装后端依赖与 Chrome。脚本启动临时 SQLite 和本地 FastAPI，挂载生产构建，使用独立浏览器会话验证品牌、模板下载、上传预检、异常筛选、跳过重复后的超卖拦截、入库刷新和只读权限。

```powershell
backend/.venv/Scripts/python.exe -m pip install playwright
Set-Location backend
.venv/Scripts/python.exe -m scripts.web_import_e2e
.venv/Scripts/python.exe -m scripts.web_security_e2e
.venv/Scripts/python.exe -m scripts.web_alerts_e2e
.venv/Scripts/python.exe -m scripts.web_funds_e2e
.venv/Scripts/python.exe -m scripts.web_analysis_e2e
.venv/Scripts/python.exe -m scripts.web_history_e2e
.venv/Scripts/python.exe -m scripts.web_filter_e2e
.venv/Scripts/python.exe -m scripts.web_entry_e2e
.venv/Scripts/python.exe -m scripts.web_hk_e2e
.venv/Scripts/python.exe -m scripts.web_consistency_e2e
.venv/Scripts/python.exe -m scripts.web_paging_e2e
```

记账验收覆盖平台搜索、账户匹配、原币预览、未保存确认、资金和货基录入。总览验收覆盖持仓筛选、排序和长序列读图。收益分析验收覆盖独立导航、键盘读图、年化基准、分页、家庭只读和隐私模式。

一致性验收覆盖跨会话首次买入、部分和全部清仓、删除最后一笔交易、丢失提交响应后重试、共享撤权和家庭视角切换。

分页验收覆盖个人与家庭流水、总览轻量曲线、日期更正、游标失效、临时失败重试和切换后的迟到响应。财务页每页读取 16 笔，标的详情每页读取 5 笔。筛选条件或流水版本变化后从第一页重新读取。

可通过 `VESTIO_BROWSER=msedge` 使用 Edge。生产部署须同时更新 API 和 Web 镜像，Nginx 仅为预检与入库路径预留 6 MB 请求空间，后端文件限额为 5 MB。
