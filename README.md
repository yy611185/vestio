# 维序 Vestio

**个人投资与资产管理平台** · Self-hosted Personal Investment & Asset Management Platform

![Python 3.13](https://img.shields.io/badge/Python-3.13-3776AB?logo=python&logoColor=white)
![FastAPI](https://img.shields.io/badge/FastAPI-0.115+-009688?logo=fastapi&logoColor=white)
![React 19](https://img.shields.io/badge/React-19%20%2B%20TypeScript-61DAFB?logo=react&logoColor=black)
![Kotlin Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-7F52FF?logo=kotlin&logoColor=white)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-4169E1?logo=postgresql&logoColor=white)
![Docker Compose](https://img.shields.io/badge/Docker-Compose%20v2-2496ED?logo=docker&logoColor=white)

**维序 Vestio** 是一款面向个人与家庭的自托管投资账本，用于统一记录并追踪分散在 **支付宝、长桥、IBKR、广发基金** 等多平台的持仓与交易流水。所有账本计算与权限校验均由云端后端统一处理，支持 **Web 端**与 **Android 原生客户端**双端同步，提供高精度多币种盈亏核算、自动行情净值追踪、Excel 批量导入与家庭只读共享。

---

## 本次升级须知

服务端、Web 和 Android 需要配套更新。旧客户端缺少防重复编号和交易版本，升级服务后无法新增、更正或删除交易。先按 [部署手册](DEPLOY.md) 暂停写入、备份、执行新版初始化。首次迁移会修复涉及拆股的历史快照，保留原始行情和流水。

- Web 和 Android 在线模式均可在「设置 → AI 与 MCP」管理令牌、审核交易草稿、查看接入指引和最近 100 条访问记录。修改密码会注销全部设备并撤销 MCP 令牌。同平台同名账户可按 ID 区分和改名。
- 预览后账本数据有变化时，Excel 导入须重新确认。网络异常时请在原表单重试，同一编号只写入一次。关闭表单或更换设备后，请先核对流水。
- 每日 PostgreSQL 备份会在新建的临时数据库中自动试恢复。加密异地备份需单独配置存储仓库与密钥。

## 设置入口

| 分类 | 可调整或查看的内容 |
| --- | --- |
| 显示与隐私 | 主题、涨跌颜色、金额和份额隐藏、恢复已忽略提示、网页桌面默认布局 |
| 登录与安全 | 修改密码、登录设备、注销、安全记录、Android 数据源 |
| 账本与账户 | 创建、编辑、归档、恢复、合并、删除空账本或空账户、登记标的 |
| 家庭共享 | 生成、撤销或兑换邀请，管理家人只读权限 |
| 数据与导出 | 网页 Excel 导入、按账户和日期导出交易、单独导出全账本资金与对账 CSV、账本操作记录 |
| 系统状态 | 定时估值、备份、异地加密备份、恢复演练的最近成功时间 |

归档账户保留资产和历史，暂停新增交易与资金流水。归档账本移出家庭汇总，同时撤销共享与邀请，恢复后需重新授权。合并不可撤销。仅可合并本人账本，目标账本须先取消共享和有效邀请。同一账本中，涉及资金或转仓流水、重叠货基余额或拆股记录的账户合并受限。其他账户合并后按历史日期重算成本和盈亏。

## 连接 Hermes 和 Meta Muse

在 Web 或 Android「设置 → AI 与 MCP」中为每个客户端单独创建令牌（默认只读），选择账本、读取权限和有效期。令牌只显示一次。账本和账户名称对获授权的客户端可见，家庭汇总只包含已选且当前仍可访问的账本。

- 在 Hermes 的 `~/.hermes/.env` 中设置 `VESTIO_MCP_TOKEN`，将页面生成的 YAML 合并到 `~/.hermes/config.yaml`，重启后请求列出授权账本。远程入口为同域 `/mcp`。
- 在 Meta Muse 中发送页面生成的自定义连接器指令，通过安全凭据输入令牌。连接器使用同域 [OpenAPI 文件](web/public/vestio-muse.json) 调用授权 API。Muse 需能访问该 HTTPS 站点，实际可用性取决于账户的自定义连接器功能。
- 在「最近访问记录」查看工具名和调用结果。修改授权范围时，先撤销旧令牌，再按新范围签发。

**辅助记账**。勾选「持仓与估值」「交易流水」「提交待确认交易草稿」，仅选择本人账本。助手能搜索已登记标的并提交新增交易预览。打开 Web 或 Android「设置 → AI 与 MCP → 待确认交易」，核对后确认或拒绝。预览最长有效 15 分钟，助手不能自行入账、更正或删除。已有令牌不会自动获得新权限。

**高级分析和投资报告**。勾选「持仓与估值」「收益分析」。可请求按计价币种查看敞口，按资产类别查看集中度和盈亏贡献，或生成首笔记录至今的中文报告。家庭报告另需「家庭汇总」。

详见 [MCP 服务说明](mcp-server/README.md) 和 [工具权限表](backend/API.md)。

## 资金与对账

Web 在「财务」中提供「现金」和「对账」，Android 在线模式可从「账务」进入「资金与对账」。选择本人账本后，按投资账户和币种登记日初现金，也可从首笔资金变动开始。支持人民币、美元和港元。旧账户未启用现金时，已有交易不会凭空形成欠款。

- 启用当天及之后的买入、卖出与现金分红自动结算。期初持仓、再投、拆股和货基余额更新不产生额外现金。允许负余额，便于补录。交易已含的费用和税费不要再次登记。
- 入金、出金、换汇、同账本转账按实际金额记录。股票转仓保留原始买入批次、成本和历史汇率。转仓无需另记买卖。撤销手工流水会重算，交易联动记录需到交易历史更正。
- 含现金总资产等于持仓市值加现金。总盈亏包含投资盈亏、现金利息减独立费用与税费，未计现金汇兑损益。缺少必要行情或汇率时显示待估值。
- 在「新建对账」中手工输入对账单数值，核对指定日末的现金、份额、剩余成本、市值、累计净分红或账户人民币总资产。差额等于输入值减系统值，保存不会改账。历史对账保留当时结果和用到的估值依据，补录流水后请重新核对。

## 核心特性

- **跨平台多资产管理**：支持 **美股、港股、普通公募基金、QDII 基金与货币基金**；覆盖期初持仓、买入、卖出、分红、分红再投、拆股、货基更新 7 类交易记录，按「总览 → 标的 → 账户明细」清晰对账。
- **高精度财务核算**：金额、份额与汇率全链路采用十进制定点精度（Python `Decimal` + PostgreSQL `NUMERIC` + API 字符串传输 + 前端 `decimal.js`），杜绝浮点误差。
  - 美股和港股卖出采用 **FIFO（先进先出）** 批次核算，普通公募与 QDII 采用 **加权平均成本**。
  - 明细保留原币便于与券商对账，汇总默认按业务日历史汇率及最新汇率折算人民币，独立列示 **已实现盈亏、未实现盈亏与净分红**。
  - 更正或删除历史流水时，自动从受影响日期回放重算持仓成本与每日快照。
- **云端行情与估值溯源**：独立行情进程定时拉取美股和港股成交价、正式基金单位净值、货基披露指标与 USD/CNY、HKD/CNY 汇率，生成每日估值快照；界面明示价格来源、所属业务日与获取时间，上游暂不可用时自动沿用最近有效值并标明状态。
- **Web Excel 批量导入**：账本所有者可在「交易历史」或「设置 → 数据与导出」页下载动态生成的 3 工作表专属模板（内附当前账本账户与标的字典参考）；支持自动匹配复用或新建缺失账户/标的、两步式预检预览（沙盒持仓回放防超卖 + 疑似重复预警与跳过开关）以及单事务原子入库（单文件上限 `5 MB` / `2,000` 行）。
- **持仓排序与置顶**。在总览的「持仓」旁选择标的名称、持仓金额、收益率、收益金额或最近交易日期，每项都能切换方向。点图钉可置顶或取消置顶。浏览器和 Android 分别按用户、账本在本地记住这些偏好。
- **收益分析与可视化**：Web 从「收益」进入，Android 在线模式从「分析」进入，支持含现金总资产与累计净盈亏曲线、日/月/年净收益统计、持仓汇兑贡献、净分红统计、当前资产配置占比、TWR、XIRR、最大回撤及可调年化基准比较，隐私模式隐藏金额时同步隐藏分析内容。
- **家庭只读共享与导出**：采用邀请码注册机制，个人账本默认私有；所有者可签发一次性邀请码授予家人特定账本的只读查看权限，**家庭总览**自动汇总授权账本并严格去重；所有者支持按账户与日期范围导出 **CSV** 及双工作表（持仓 + 交易）**Excel**。
- **安全自托管与自动部署**：Docker Compose 一键编排 PostgreSQL 17、FastAPI、独立行情进程、每日 `pg_dump` 校验备份、Nginx 与 Caddy 自动 HTTPS；配套 GitHub Actions + GHCR 自动测试与低内存云端发布流水线。

---

## 系统架构

```mermaid
flowchart LR
    Web["Web 端 (React 19 + Vite)"] --> Caddy["Caddy (自动 HTTPS)"]
    Android["Android 端 (Kotlin + Compose)"] --> Caddy
    Caddy --> Nginx["Nginx (SPA + /api 代理)"]
    Nginx --> API["FastAPI 后端 (计算与鉴权)"]
    API --> DB["PostgreSQL 17"]
    Market["Market Worker (定时行情与每日快照)"] --> DB
    Market --> Upstream["外部行情 / 净值 / 汇率源"]
    Backup["Backup Worker (每日 pg_dump + SHA-256)"] --> DB
```

---

## 技术栈

| 模块 | 技术选型 | 说明 |
| --- | --- | --- |
| 后端服务 | Python 3.13 · FastAPI · SQLAlchemy 2 · Uvicorn · openpyxl | 统一承载账本计算、权限控制、行情轮询、Excel 模板/批量导入与导出 |
| Web 前端 | Node.js 24 · React 19 · TypeScript · Vite 7 · decimal.js | 极简金融风格双主题（浅色/暗色）与红绿涨跌切换，含批量导入体验 |
| Android 端 | Kotlin · Jetpack Compose · Material 3 · Gradle | 根目录完整 Android 工程，支持线上同步与本地离线演示模式 |
| 数据库 | PostgreSQL 17（生产）/ SQLite（本地开发与自动化测试） | 业务角色最小权限隔离，每日自动逻辑备份与校验和归档 |
| 部署与 CI/CD | Docker Compose v2 · Nginx · Caddy 2 · GitHub Actions · GHCR | 推送 `main` 自动测试、云端构建镜像并平滑发布到云服务器 |

---

## 项目结构

```text
.
├── app/                         # Android 原生工程（Kotlin / Jetpack Compose）
├── backend/                     # FastAPI 后端、计算引擎、行情进程与备份脚本
│   ├── ledger/                  # 核心模块：api / calc / db / imports / market / workbook / worker
│   ├── scripts/                 # 备份恢复、行情探测与 Playwright 浏览器导入验收脚本
│   └── tests/                   # pytest 自动化测试（核算、权限、导出、批量导入）
├── web/                         # React + TypeScript 前端工程与 Nginx 配置
├── deploy/                      # Caddyfile、数据库角色初始化、生产发布脚本与 CI/CD 指南
├── .github/workflows/           # GitHub Actions 自动测试、GHCR 构建与 SSH 发布流水线
├── docker-compose.yml           # 完整 Docker Compose 编排（支持本地构建）
├── docker-compose.prod.yml      # 生产预构建镜像覆盖配置（配合 GHCR 使用）
├── DEPLOY.md                    # 生产部署、升级迁移、备份与隔离恢复手册
├── UI_UX_DESIGN.md              # 双端设计规范与视觉 Token
└── DEVELOPMENT_PLAN.md          # 架构选型与核算口径说明
```

---

## 快速开始（本地开发）

### 1. 启动后端（Python 3.13）

在 `backend` 目录执行：

```powershell
cd backend
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r requirements.txt
.venv/Scripts/python.exe -m ledger.worker init
.venv/Scripts/python.exe -m ledger.worker invite
.venv/Scripts/python.exe -m uvicorn ledger.main:app
```

> 默认使用本地 SQLite 数据库；记录终端打印的一次性 `invite` 邀请码，用于注册首个用户。

### 2. 启动 Web 前端（Node.js 24）

新开终端在 `web` 目录执行：

```powershell
cd web
npm ci
npm run dev
```

打开 Vite 输出的地址即可访问（开发服务器自动将 `/api/` 代理至 `http://127.0.0.1:8000`）。

### 3. 构建 Android 客户端（JDK 17 + Android SDK 37）

在项目根目录执行：

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

Release 签名打包与环境变量要求见 [DEPLOY.md](DEPLOY.md#android-完整工程构建)。

### 4. 运行自动化测试

```powershell
# 后端单元测试与接口精度验收
cd backend && .venv/Scripts/python.exe -m pytest -q

# Web 类型检查、生产构建与全链路冒烟测试（自动拉起临时 FastAPI + SQLite）
cd web && npm run build && npm test
```

---

## 股票分类与升级

美股使用 `us_stock` 和 USD，港股使用 `hk_stock` 和 HKD。港股的 `00700`、`0700.HK`、`700` 都按 `HK / 00700` 核对。Web Excel 模板可直接选择「港股」，市场和币种可留空。交易和费用填港元，人民币折算由服务端完成。

从旧版升级前请备份数据库，暂停旧 API 和行情任务。执行 `python -m ledger.worker init` 后同步更新服务端、Web 和 Android。旧版 Android 无法识别新枚举，需更新 APK。具体迁移和回滚说明见 [后端说明](backend/README.md)。

## 生产部署与自动更新

本项目提供两种部署方式：

1. **GitHub Actions 自动部署（推荐，尤其适合 2GB RAM 等轻量云主机）**
   推送到 `main` 分支后自动完成测试、云端构建并推送 4 个私有 GHCR 镜像，再由云服务器直接拉取镜像、执行升级前备份并平滑重启，支持在数据库版本兼容的前提下按历史标签回滚。完整配置步骤见 **[deploy/CI_CD_GUIDE.md](deploy/CI_CD_GUIDE.md)**。
2. **服务器手动 Docker Compose 部署**
   包含环境初始化、`.env` 密钥生成、Caddy HTTPS、PostgreSQL 17 旧卷升级、每日备份检查与隔离库恢复演练。完整操作与验收清单见 **[DEPLOY.md](DEPLOY.md)**。

> 上线接入真实资产数据前，请先按部署手册完成 HTTPS、权限隔离及备份恢复演练验收。

---

## 当前范围与边界

- **纳入范围**：美股、港股、普通公募、QDII、货币基金持仓与 7 类交易流水；Web 与 Android 端 Excel 模板批量导入（单次 ≤ 5 MB / 2,000 行）；云端自动行情/净值估值与每日快照；收益分析与可视化（总资产与盈亏曲线、日/月/年收益、持仓汇兑与分红统计、资产配置、TWR/XIRR、最大回撤及年化基准比较）；多账本与家庭只读共享、多币种现金、转账转仓与手工对账；CSV 与双工作表 Excel 导出；Web 与签名 Android APK 交付。
- **暂未纳入（后续迭代）**：券商 API 自动同步、券商原始对账单直导与家庭代记规划在后续版本。

---

## 文档导航

| 文档 | 内容说明 |
| --- | --- |
| [DEPLOY.md](DEPLOY.md) | 生产环境部署、旧库迁移、每日备份、隔离恢复与 Android 签名打包 |
| [deploy/CI_CD_GUIDE.md](deploy/CI_CD_GUIDE.md) | GitHub Actions + GHCR 自动部署与一键回滚指南 |
| [backend/README.md](backend/README.md) | 后端本地运行、行情轮询策略与批量导入实现说明 |
| [backend/API.md](backend/API.md) | REST API 契约与 Web 批量导入接口规范 |
| [backend/MARKET_DATA_VERIFICATION.md](backend/MARKET_DATA_VERIFICATION.md) | 行情、基金净值与汇率实测验证记录 |
| [web/README.md](web/README.md) | Web 本地开发、构建、冒烟测试与 Playwright 浏览器导入验收 |
| [UI_UX_DESIGN.md](UI_UX_DESIGN.md) | 双端界面结构、色彩 Token 与交互规范 |
| [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md) | 架构方案、开源对标与盈亏核算口径详解 |
