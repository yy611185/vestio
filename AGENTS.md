# 维序 Vestio 项目协作

- 面向用户默认使用简体中文。首版功能范围及暂未纳入项以 `README.md` 为准。

## 架构与核心不变量

- **三端分工**：在根目录现有 Android Gradle 工程的 `app/` 模块开发 APK。Web（`web/`）与 Android 共用 `backend/`，真实账本的盈亏计算、汇率折算与权限校验由服务端统一处理。
- **财务精度与溯源**：交易、费用、分红和估值保留原币及业务日期。金额、份额、价格和汇率使用精确十进制类型，API 以十进制字符串传输（后端 `Decimal`、PostgreSQL `NUMERIC`、SQLite 十进制文本、Web `decimal.js`、Android `BigDecimal`）。
- **估值与缺值语义**：估值记录保留来源、行情或净值所属时间及获取时间；上游暂不可用时沿用最近一次有效值并显示状态；待估值或缺汇率的派生值保留 `null`，不得按零处理。
- **权限边界**：共享账本与家庭总览只读；导入、导出和手动估值须校验账本所有者权限。
- **幂等与并发保护**：新增交易重试复用 `request_id`；更正或删除携带原始 `revision`，版本冲突不得自动覆盖；批量导入重试复用原 `preview_id`、文件和选项，超时后禁止自动重新预检并提交新批次。
- **跨端兼容与环境隔离**：修改共享 API、业务枚举或数据格式时，同步检查服务端、Web 与 Android 兼容性；自动化测试仅使用临时 SQLite 或隔离库，严禁连接生产库。

## 按需查阅

- 架构与核算口径：`DEVELOPMENT_PLAN.md`
- 后端运行、行情任务与导入实现：`backend/README.md`
- API 契约、权限与重试规则：`backend/API.md`
- Web 开发、冒烟测试与导入浏览器验收：`web/README.md`
- 双端视觉与交互规范：`UI_UX_DESIGN.md`
- 部署、数据库升级、备份恢复与 Android 签名：`DEPLOY.md`
- 自动部署与回滚：`deploy/CI_CD_GUIDE.md`

## 验证

按改动影响范围在对应工作目录执行（Windows PowerShell；依赖安装见各自 README）：

- **后端**（工作目录 `backend/`）：
  ```powershell
  .\.venv\Scripts\python.exe -m pytest -q
  ```
- **Web**（工作目录 `web/`；冒烟测试默认调用 `backend/.venv` 的 Python，可用 `LEDGER_TEST_PYTHON` 覆盖）：
  ```powershell
  npm run build
  npm test
  ```
- **Android**（工作目录：仓库根目录；需 JDK 17 与 Android SDK 37）：
  ```powershell
  .\gradlew.bat testDebugUnitTest assembleDebug
  ```
- **Web Excel 导入 E2E**（涉及模板、预检、提交、权限或相关交互时执行；需 Playwright 与 Chrome，用 Edge 时设 `$env:VESTIO_BROWSER = 'msedge'`）：先在 `web/` 执行 `npm run build`，再在 `backend/` 执行：
  ```powershell
  .\.venv\Scripts\python.exe -m scripts.web_import_e2e
  ```

涉及盈亏计算、账本权限、导出或批量导入的改动，同时核对计算结果与实际使用流程（覆盖精度、权限隔离、防超卖、重复提交及历史重算场景）。交付时说明已执行的验证、结果及未验证项。

## 执行边界

- 对用户已明确授权的工作直接推进，完成实现与对应验证，无需中途反复确认。
- 未获授权时，不自行扩大首版范围、改变核心核算口径或破坏已有数据与跨端接口兼容性。
- 涉及生产数据写入、不可逆删除、发布或生产环境升级迁移时，先确认目标、影响范围与授权；若用户已明确授权则不再重复询问。
