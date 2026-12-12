# 维序 Vestio 开发方案

建议沿用现有 Kotlin / Jetpack Compose 工程，自建网页和统一后端。Ghostfolio 用来参考自托管和多账户结构，Wealthfolio 用来参考交易与持仓流程，Portfolio Performance 用来设计盈亏对账样例，AKShare 作为基金取数候选。首版边界以 [README.md](README.md) 为准。

## 开源项目对照

| 项目 | 值得借鉴 | 在本项目中的用法 |
| --- | --- | --- |
| Ghostfolio | 独立部署、多投资账户、行情提供方与组合计算分开 | 用单独的行情任务按标的取价，再由账本根据各账户份额估值。可用其 Docker 版体验流程。项目采用 AGPL-3.0，方案选用自行实现的账本服务。 [仓库及部署说明](https://github.com/ghostfolio/ghostfolio) |
| Wealthfolio | 交易类型各自有明确字段，支持多币种和多种成本法。已有 Android、iOS 和 Web 形态 | 参考交易录入表单和「总览 → 持仓 → 账户明细」结构。以它的活动类型清单梳理分红、再投资和普通买卖。项目采用 AGPL-3.0，方案参考其行为与文档。 [仓库](https://github.com/wealthfolio/wealthfolio) · [交易类型](https://github.com/wealthfolio/wealthfolio/blob/main/docs/activities/activity-types.md) |
| Portfolio Performance | FIFO、投资表现和历史汇率的对账场景 | 用公开案例设计独立测试，同时用 IBKR 报表作美股口径依据。特别验证部分卖出时，历史买入汇率和卖出汇率各自应用到哪一笔金额。 [仓库](https://github.com/portfolio-performance/portfolio) · [FIFO 汇率案例](https://github.com/portfolio-performance/portfolio/issues/5908) · [IBKR 盈亏说明](https://www.ibkrguides.com/reportingreference/reportguide/realized_unrealizedperformancesummary_default.htm) |
| AKShare | 开放式基金净值、货币基金收益和 QDII 数据接口 | 用 Python 在云服务器试跑，可通过后再把相关接口接入行情任务。用广发官网核对正式净值和日期。 [源码入口](https://github.com/akfamily/akshare/blob/main/akshare/__init__.py) · [广发净值列表](https://gfwx.gffunds.com.cn/funds/) |

家庭共享参考 Sharesight 的按账本邀请和只读授权。产品明细参考 Monarch 的跨账户持仓拆分。 [Sharesight 分享说明](https://help.sharesight.com/eu/memberships_index/) · [Monarch 持仓页](https://help.monarch.com/hc/en-us/articles/41855507661076-Investments-in-Monarch)

## 技术方案

- **Android**：沿用 `app/` 中的 Kotlin / Jetpack Compose 工程，首版交付签名 APK。网页用 React + TypeScript。两端共用版本化 REST API，后续 iOS 也可接入。
- **服务端**：建议 FastAPI + PostgreSQL。Python 方便直接试用 AKShare，账本计算集中在服务端，金额用 Python `Decimal` 和 PostgreSQL `NUMERIC`。API 用字符串传精确金额和份额。
- **部署**：一台服务器用 Docker Compose 运行 API、网页、行情任务和 PostgreSQL。行情任务用同一后端代码的独立进程，负责定时拉取及每日估值快照。反向代理提供 HTTPS，数据库每日备份。
- **数据关系**：登录用户拥有账本，账本包含投资账户和交易。共享授权关联账本与查看者。按市场区分的资产类别采用小写 `<市场>_<品类>`，如 `us_stock`、`hk_stock`。新增类别时同步检查代码归一化、成本法、行情、汇率、导入导出和双端枚举。证券按交易市场及代码区分，基金按份额类别代码区分。行情和汇率独立保存，同一标的被多个账户持有时共用行情。
- **权限**：账本所有者可录入、修改、授权和导出。家人只读查看已获授权的账本，家庭总览按可访问账本汇总。同一个账本在汇总中只计算一次。

## 关键规则

**交易与盈亏。** 期初份额和成本记为一个期初批次。美股和港股卖出按 FIFO 消耗成本批次，买入费用计入成本，卖出费用从收入扣除。未实现盈亏按当前市值减剩余成本，累计盈亏汇总已实现盈亏、未实现盈亏和净分红。分红再投同时记录分红和买入，拆股调整份额和每股成本。普通公募和 QDII 首版建议按加权平均成本处理。更正历史交易时，从受影响日期重算该账户该产品的结果。

**原币与人民币。** 原币可直接与券商明细核对。人民币成本、卖出收入和分红分别用对应业务日汇率折算，当前市值用最近可用汇率。已实现盈亏按人民币卖出净收入减对应人民币买入成本，持仓盈亏按人民币市值减人民币剩余成本。

**行情与净值。** 港股使用香港本地业务日和 HKD 成交价，按 HKD/CNY 参考汇率折算。美股用带时间戳的最新可用成交价，标记交易时段和来源。有可靠的盘前盘后数据时纳入估值。可试跑 Alpaca 免费行情，其实时股票覆盖为 IEX，需实测具体标的、时段、配额和家庭使用条件。普通公募和 QDII 只用正式单位净值，分别记录净值所属日和取到日期。常见披露时段加密轮询，按标的、数据类型、来源和所属时间去重。上游暂时无新值时沿用上次有效值并标记日期，首次缺值显示待估值。货币基金使用手填余额及收益，公开万份收益和七日年化供查看。 [Alpaca 行情说明](https://docs.alpaca.markets/us/docs/about-market-data-api)

## 开发顺序与验收

| 阶段 | 开发内容 | 完成标准 |
| --- | --- | --- |
| 1. 行情验证 | 在目标服务器试跑美股、港股、普通公募、QDII、货币基金及美元、港元兑人民币汇率 | 用 AAPL、00700、广发稳健增长 270002、广发纯债 270048、广发美国房地产指数 000179 和天弘余额宝 000198 实测。记录来源、时效、盘前盘后覆盖和中断后的表现 |
| 2. 账本和计算 | 账户、产品、交易、盈亏、每日快照及基础 API | 手工账与 API 结果一致。覆盖期初、部分卖出、分红再投、拆股、汇率变动和历史更正。同一产品跨账户持有时能逐账户核对 |
| 3. 网页、安卓和共享 | 实现总览、持仓明细、交易表单和切换账本。接入邀请、只读共享、CSV 和 Excel 导出 | 两端可录入和查看同一账本。家人可查获授权持仓，写入和导出仅所有者可用。导出按账户与交易日期筛选，Excel 分持仓和交易工作表 |
| 4. 部署交付 | 部署 HTTPS 服务、定时任务和备份，打包签名 APK | 在真机安装 APK 并连线上服务。验证行情更新、每日快照、家庭总览，以及一次数据库备份恢复 |

技术栈、基金平均成本法和股票行情候选属于本方案建议。免费行情的实际覆盖和轮询频率由第一阶段实测确定。Web 支持按专属 Excel 模板批量导入。收益分析在独立页面展示历史曲线。券商 API、券商原始账单导入、Agent 录入和家庭代记放在后续迭代。
