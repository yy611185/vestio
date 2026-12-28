# 维序 Vestio REST API v1

服务路径前缀为 `/api/v1`。登录和注册返回 `access_token`、`token_type`、`user_id`、`username`。除健康检查、登录、注册及使用独立令牌的 MCP 握手和查询外，请求带 `Authorization: Bearer <access_token>`。开发服务的 `/docs` 和 `/openapi.json` 提供交互文档与请求定义。

业务日期使用 `YYYY-MM-DD`。行情时间和服务端获取时间使用带时区的 ISO 8601 字符串。金额、份额、价格、费用、比率全部以精确十进制字符串传输。待估值和缺汇率的派生值为 `null`。资源 ID 保持整数。

| 方法及路径 | 作用和主要字段 |
| --- | --- |
| GET `/health` | 匿名数据库连通与初始化检查，成功 200，数据库不可用 503 |
| POST `/auth/logout` | 注销当前 Bearer 会话，返回 204 |
| POST `/auth/register` | `username`、`password`、`invite`，注册后建立私有账本，账本邀请同时授予只读权限 |
| POST `/auth/login` | `username`、`password` |
| POST `/auth/redeem` | 已注册用户提交 `invite`，得到 `ledger_id`、`role` |
| GET / POST `/ledgers` | 可访问账本列表或用 `name` 创建，返回 `id`、`owner_id`、`name`、`role` |
| POST `/ledgers/{id}/valuations` | 仅所有者，无请求体，202 返回新任务或同账本进行中的任务 |
| GET `/ledgers/{id}/valuations/{job_id}` | 仅所有者，200 返回任务状态与统计。任务不存在或不属于该账本时返回 404 |
| GET / POST `/ledgers/{id}/accounts` | 投资账户列表或新增，字段 `id`、`ledger_id`、`name`、`platform` |
| GET `/fx?currency=HKD&day=2026-12-11` | 登录后查询不晚于业务日的最近参考汇率，支持 HKD、USD、CNY。未来日期返回 422，无记录时返回待估值 |
| GET `/products` | 全局标的目录，字段 `id`、`market`、`code`、`name`、`kind`、`currency` |
| POST `/ledgers/{id}/products` | 所有者登记标的，`kind` 为 `us_stock/hk_stock/fund/qdii/money`。美股指定市场和 USD，例如 NASDAQ，港股固定 HK 和 HKD，基金固定 FUND 和 CNY |
| GET / POST `/ledgers/{id}/trades` | 查看流水或新增。POST 需传查询参数 `request_id`（UUID）。GET 支持 `account_id`、`product_id`、`start`、`end`、`kind` |
| GET `/family/trades` | 按可访问账本汇总分页流水，只读。与单账本共用筛选参数 |
| PUT / DELETE `/ledgers/{id}/trades/{trade_id}` | 完整更正或删除，必传查询参数 `revision`。原、新账户与标的组合从最早受影响日期重算。重算中发现超卖时返回 422 并回滚 |
| GET `/ledgers/{id}/portfolio` | 账本持仓，可传 `account_id`、`product_id` |
| GET `/family/portfolio` | 本人和授权账本汇总，账本 ID 去重，返回只读角色 |
| GET `/ledgers/{id}/analysis` | 账本逐日收益分析，可选年化基准 `benchmark`（0–100，默认 3） |
| GET `/family/analysis` | 家庭汇总收益分析，按可访问账本去重，可选 `benchmark`（0–100，默认 3） |
| GET `/ledgers/{id}/snapshots?date=YYYY-MM-DD` | 返回按账户和标的保存的 `account_id`、`product_id`、`date`、`data` |
| POST `/ledgers/{id}/invites` | 生成七天有效的一次性邀请码，返回 `invite`、`expires` |
| GET `/ledgers/{id}/grants` | 所有者查授权名单，返回 `user_id`、`username`、`role` |
| DELETE `/ledgers/{id}/grants/{user_id}` | 所有者撤销查询权限，返回 204 |
| GET `/ledgers/{id}/export/{format}` | 所有者导出 `csv` 或 `xlsx`，支持 `account_id`、`start`、`end`。CSV 为带 BOM 的 UTF-8 流水，Excel 包含「持仓」和「交易」。日期筛选含起止日并用于流水，持仓采用当前估值 |
| GET `/ledgers/{ledger_id}/import/template` | 下载「维序Vestio_批量导入模板.xlsx」，包含空白录入页、说明与示例、本账本账户及系统标的字典 |
| POST `/ledgers/{ledger_id}/import/preview` | 预检不写业务流水，成功时保存预览凭据并返回 `preview_id` |
| POST `/ledgers/{ledger_id}/import/commit` | 重读文件并重新校验，整批写入和重算 |

## 流水分页和轻量曲线

单账本流水不传 `limit` 和 `cursor` 时仍返回原数组。传入 `limit`（1–200）后返回 `items` 和 `next_cursor`，第一页额外返回筛选后的总数 `total`。家庭流水默认每页 16 笔。每条分页记录包含 `ledger_id`，排序为业务日期降序、同日 ID 降序。筛选和分页只影响展示，成本回放包含前序历史。

下一页保留筛选条件和 `limit`，将上页的 `next_cursor` 原样传为 `cursor`。值为 null 表示已到末页。游标格式错误返回 422，账本范围、数据版本或筛选条件变化返回 409。遇到 409 时清空已读页并重新请求第一页。每次请求都重新鉴权。导出不使用分页。

家庭组合、流水分页、资金、收益分析和标的走势响应均包含 `ledger_ids`，表示本次读取实际覆盖的账本。家庭权限变化后仍可能返回 200。若账本集合与当前总览不同，应清除旧数据并重新读取，不能把两次结果拼接。旧服务端部分接口没有此字段，缺少字段不等同于空集合。

以下选项同时适用于单账本和家庭。省略 `compact` 或设为 false 仍返回完整响应。

- `/products/{product_id}/chart?compact=true` 仅返回 `points` 中最近至多 90 个点的 `price`，保留拆股调整及 null。
- `/analysis?compact=true` 仅返回逐日 `days`，字段为 `date`、`assets`、`gain`、`stale`，与完整分析共用逐日核算。

## 单标的走势与收益

- `GET /ledgers/{ledger_id}/products/{product_id}/chart` 供所有者和已授权只读成员查询。无权限或授权撤销后返回 403。
- `GET /family/products/{product_id}/chart` 按当前可访问的账本 ID 去重汇总。

两个接口均可传整数查询参数 `account_id`。账户不在查询范围内或标的不存在时返回 404。货币基金返回 422，提示「货币基金无净值走势，不支持走势图」。响应包含以下三部分，日期格式为 `YYYY-MM-DD`，金额、价格、份额及倍数均为十进制字符串。

| 字段 | 含义 |
|---|---|
| `product` | 包含 `product_id, market, code, name, kind, currency`。`first_trade_date` 为首笔交易日，`last_quote_date` 为首笔交易至今日间最后一个实际行情日。`closed` 表示当前已清仓，`closed_date` 为最近一次从有仓到空仓的日期，始终空仓时取末笔交易日，重新建仓后为 null。`post_close_tracking` 表示清仓后仍有新行情，`split_adjusted` 表示存在拆股前复权。 |
| `accounts[]` | 按 `account_id` 升序列出范围内有该标的交易的全部账户，包含 `ledger_id, account_name, platform, closed`。筛选账户后仍返回完整列表。 |
| `points[]` | 按 `date` 升序排列。`price` 为行情原币前复权价，按报价所属日计算。`avg_cost` 为原币剩余总成本除以逐账户前复权后的总份额，空仓时为 null。`quantity` 为当日实际份额。 |

每个点的 `pnl` 和 `pnl_cny` 分别为原币和人民币累计盈亏，包含已实现盈亏、浮盈亏和分红，人民币值含汇兑影响。`gain_cny` 为相邻输出点的人民币累计盈亏差，首点取自身累计盈亏。缺行情或汇率时受影响的值为 null，差值任一端缺失也为 null。有仓位且沿用过期行情或汇率时 `stale` 为 true。

各点的 `events[]` 按交易 ID 排序，包含 `trade_id, kind, account_id, account_name, quantity, price, amount, fee, ratio`。期初、买卖和再投资单价按该账户交易日之后的拆股前复权，其他事件单价为 null。份额与金额保留原始记录。范围内双方均可见的股票转仓隐藏成对事件，单账户可见对应的 `transfer_in` 或 `transfer_out`。

仅保留实际行情日、可见事件日、首笔交易日、清仓日及未清仓时的今日。清仓后行情延续至最后实际行情日。筛选范围内无交易时 `points` 为空，三个日期为 null，三个标记为 false。

## 收益分析

`GET /ledgers/{id}/analysis` 与 `GET /family/analysis` 返回账本或家庭去重汇总的逐日表现，仅允许账本所有者或已获只读授权成员查询，单账本权限撤销后返回 403，家庭分析按当前可访问范围重新汇总。`benchmark` 为年化目标收益率百分比（整数 0–100，默认 3），超范围返回 422。

响应包含 `days`、`months`、`years`、`allocation`、`twr`、`xirr`、`benchmark`、`excess`、`drawdown`、`dividend_total`、`fx_total`，全部金额与比率均为精确十进制字符串，待估值、缺汇率或不可计算时为 `null`：

- `days` 按业务日升序返回 `date`、`assets`（含现金总资产，人民币）、`pnl`（累计净盈亏，沿用总览口径）、`gain`（当日净收益）、`fx`（当日持仓汇兑贡献）、`dividend`（当日净分红）与 `stale`（是否沿用历史报价或汇率）。
- `months`（`YYYY-MM`）与 `years`（`YYYY`）按自然月和自然年汇总 `gain`、`fx`、`dividend`。
- `allocation` 按当前非零资产类别（`cash`、`us_stock`、`hk_stock`、`fund`、`qdii`、`money`）返回人民币市值 `value` 与权重 `weight`。
- `twr` 与 `drawdown` 基于含现金总资产扣除外部资金流（同日独立区分流入与流出）计算，`xirr` 按 ACT/365 求解外部现金流年化内部收益率，`benchmark` 与 `excess` 为按观察天数折算的同期目标收益率及超额收益。
- XIRR 要求首笔非零净现金流为负、末笔为正。多次变号时会检查正增长因子的唯一性。存在多个可行解，或在有限精度和细分次数内无法确认唯一解时，返回 null。

## 写入一致性

新增交易每次打开新表单生成一个 UUID。同一账本重试时保持相同的 `request_id` 与内容，服务端返回原始成功结果。相同编号提交不同内容返回 409。新建表单可录入另一笔金额相同的真实成交。

编辑或删除时，将最初读取的 `recorded_at` 原样 URL 编码后作为 `revision` 传递，保留微秒及偏移量。缺编号或版本返回 428，版本过旧返回 409。收到冲突应先刷新并人工核对，不能直接用新版本重试覆盖。

旧价所属日早于拆股业务日时，`valuation.value` 为调整后单价，`raw_value` 为原始单价，`split_factor` 为旧报价后至估值日各次拆股比例的乘积。行情来源、所属时间和获取时间不变。同日及以后的报价视为已反映当次拆股。计算市值时先乘份额再除比例。

## 资金、对账与归档

以下路径均相对于 `/api/v1`。账本所有者可写入及导出，授权成员仅可查询。所有金额、数量、汇率均用十进制字符串。写入资金和对账时使用独立的 UUID 请求编号，重试带同一编号及内容。

| 请求 | 用途 |
| --- | --- |
| GET `/ledgers/{id}/funds` 或 `/family/funds` | 返回分币种余额 `balances`、手工与交易联动流水 `entries`、对账记录 `checks` 和汇总 `totals` |
| POST `/ledgers/{id}/funds?request_id={uuid}` | 登记资金或转仓，返回 201 |
| GET `/ledgers/{id}/funds/{entry_id}/removal-preview?revision={recorded_at}` | 仅所有者，预览撤销手工现金流水的影响，返回 `token` 和 `changes`。股票转仓不参与现金预览 |
| DELETE `/ledgers/{id}/funds/{entry_id}?revision={recorded_at}&preview_token={token}` | 撤销手工记录。版本或预览失效返回 409，需重新核对。旧客户端可省略预览令牌。转仓撤销导致超卖时整笔回滚 |
| POST `/ledgers/{id}/checks?request_id={uuid}` | 保存日末对账结果与估值依据，返回 201 |
| GET `/ledgers/{id}/funds.csv` | 全部资金流水、转仓及对账记录，UTF-8 BOM，独立于原交易导出 |
| GET `/archived-ledgers` | 本人可恢复的账本 |
| POST `/ledgers/{id}/manage` | `action` 可为 rename、archive、restore、merge、delete。改名传 name，合并传 target_id |
| POST `/ledgers/{id}/accounts/{account_id}/manage` | 归档、恢复、合并或删除空账户。编辑资料使用原 PUT 端点 |

资金和对账共用 `account_id`、`date`、`currency`（CNY、USD、HKD）及可选 `note`。资金传 `kind` 和正数 `amount`，期初 opening 可为零。deposit 入金、withdrawal 出金、interest 利息、fee 费用、tax 税费。transfer 另传同账本目标账户 target_id。exchange 传 target_currency 及实际到账 received，rate 为到账除以付出。stock_transfer 传 target_id、product_id 和 quantity，省略 amount。转出和转入作为一笔转仓展示，原交易列表与交易导出不包含内部转仓分录。

现金统计从各账户各币种首笔资金流水当天起计入买卖净额及现金分红。期初为日初值，单币种仅允许一笔且不得晚于已有资金流水。总览增加 `cash_cny`、`cash_income_cny`（利息扣独立费用与税费，按业务日汇率）、`net_assets_cny`（市值加现金）、`net_pnl_cny`（投资盈亏加现金净收入，未计现金汇兑损益）。

撤销预览的 `changes` 按 `account_id` 和 `currency` 列出旧、新起算日 `old_start`、`new_start`，原币余额 `before`、`after` 以及退出自动结算的交易数 `excluded_trades`。当 `new_start` 为空时显示“未启用”。原交易保留。

对账传 `metric` 和 `actual`。cash 按原币，net_assets_cny 使用人民币。quantity、cost、market_value、dividends 须指定 product_id 及原币。返回 expected 和 difference（actual 减 expected）。依赖行情或汇率时，sources 保留来源、所属时间、获取时间及沿用状态。缺少必需数据返回 422。结果仅用于保留当时的核对依据。

`account_id` 表示当前归属。对账响应和资金 CSV 末尾的 `original_ledger_id`、`original_account_id`、`original_platform`、`original_account_name` 保留核对时的身份，改名和合并不会重写。旧记录各字段可空，缺少可信名称时显示“原账户待核实”。

## 安全、账户与运行状态

| 请求 | 用途 |
| --- | --- |
| POST `/auth/password` | 提交 `current_password` 与 `new_password`，成功 204 并撤销所有会话 |
| GET / DELETE `/auth/sessions` | 当前用户的有效会话，或注销全部设备 |
| DELETE `/auth/sessions/{id}` | 注销指定会话。列表中的设备信息来自客户端声明的 User-Agent |
| GET `/auth/events` | 最近 100 条个人登录与安全操作记录 |
| GET `/ledgers/{id}/events` | 仅所有者，最近 100 条账本操作记录 |
| GET `/ledgers/{id}/invites` | 仅所有者，列出未过期的待使用邀请，不回显邀请码 |
| DELETE `/ledgers/{id}/invites/{invite_id}` | 仅所有者，撤销邀请。已兑换的授权须从共享成员列表撤销 |
| PUT `/ledgers/{id}/accounts/{account_id}` | 仅所有者，提交 `platform` 和 `name`，同平台同名返回 409 |
| GET `/status` | 登录后查看数据库版本和各服务上次成功时间及是否超时 |

## 手动估值

任务字段包括整数 `id`、`ledger_id`、`requested_by`，状态 `status`，时间 `created_at`、`started_at`、`finished_at`（未发生时为 null）和面向用户的 `message`。客户端每 1.2 秒查询一次，`queued` 和 `running` 表示等待及执行中，`completed` 后刷新持仓，`failed` 时显示错误。90 秒停止等待不会取消服务端任务。

`targets_total` 统计去重后的现持仓行情和两种即期汇率目标，`updated_count` 统计新增或修正的目标，`missing_count` 统计未取得行情的目标。未变动的有效值不算更新。另以 `history_fx_count` 统计新增或修正的历史汇率条数。上游缺值时任务仍可完成，持仓按 `stale_fallback` 或 `pending_valuation` 提示。

只读账本和家庭总览（含 `/family/valuations` 及其任务查询）返回 403。排队满 5 分钟或运行中心跳中断满 5 分钟的任务可被标记为失败。完成后的冷却期内返回 429，`detail` 给出剩余秒数，默认冷却 30 秒。

## Web 批量导入

三条接口均要求账本所有者权限。家人只读账本、家庭总览（`/family/import/...`）返回 403。POST 使用 `multipart/form-data`，字段 `file` 为单个 .xlsx，`skip_duplicates` 为可选布尔值，默认 false。超过 5 MB 返回 413，超过 2,000 条非空数据、文件损坏或表头不匹配返回 422。工作簿解压后限 64 MB。

预检和提交均在解析文件前校验所有者权限，解析期间不持有账本写锁。进入写事务后再次校验，期间已归档的账本返回 404，不签发新凭据或写入交易。

提交时在表单中附带 `preview_id`，使用预检时的原文件和选项。可提交的预览有效期为一小时，绑定当前账本、文件内容、重复选项、预览结果和账本变更序号。失效或不匹配返回 409，重新校验发现业务错误返回 422。已提交批次按同一凭据和文件重试会返回初次结果。请勿在网络超时后自动重新预检并提交新批次。

保留「交易导入」的表头和列序，从第 2 行填写。支持中文和下方英文枚举，业务日期支持 Excel 日期、`YYYY-MM-DD`、`YYYY/MM/DD`。数量及金额等高精度值建议以文本填写，禁用公式。账户以当前账本的平台和名称匹配，多个同名匹配时拒绝。标的以市场和代码匹配，已有标的沿用系统名称，新标的必须填写名称。美股市场必填，默认 USD，港股默认 HK、HKD，基金默认 FUND、CNY。基金短数字代码补足六位并提示核对。

预检成功返回 200，包含 `can_commit`、`skip_duplicates`、`new_accounts`（platform、name）、`new_products`（kind、market、code、name、currency）及以下字段。

- `summary` 包括 total_rows、valid_rows、importable_rows、error_rows、duplicate_rows、warning_rows、new_account_count、new_product_count。有效行含跳过行，待导入行不含错误及跳过行。
- `rows` 按表格顺序返回 row_number、date、platform、account_name、kind、product_code、product_name、trade_kind、summary、status（ok / warning / error）、is_duplicate、will_skip、warnings、errors。
- 同账户、标的、日期、类型以及份额、单价、金额、费用、比例、余额、收益和口径均相同则提示疑似重复，备注不参与。选择跳过后排除与已有流水或表内前行重复的行，重新回放。按业务日期升序，同日已有流水先按 ID，新增流水再按原行号处理。

仅无错误且有待写入行时允许提交。提交时重新检查，未通过返回 422，`detail` 含预检结果。成功在同一事务内建档、写入并从每个账户和标的组合最早受影响日期重算，返回 `created_accounts`、`created_products`、`imported_trades`、`skipped_duplicates`。任一步失败整批回滚。

## 流水录入

股票的类别标识采用 `<市场>_stock`。旧请求和 Excel 中的 `stock` 仍可作为美股输入，响应统一为 `us_stock`。港股接受 HK、HKEX、SEHK、XHKG，代码为 1 至 5 位非零正整数，可带 .HK 后缀。市场及代码统一大写，港股固定返回 HK 和五位代码。同一标的跨账户复用 ID，每个账户各自核算 FIFO。

港股和美股都支持期初、买入、卖出、现金分红、分红再投和拆股。买入费用进入批次成本，卖出收入扣除费用，净分红扣税费，再投建立新批次，拆股保持总成本。人民币已实现盈亏使用卖出业务日净收入减对应批次历史人民币成本。当前市值使用最近行情与汇率。交易返回 `business_fx`、`fx_rate`、`cash`、`cash_cny`、`realized`、`realized_cny`，CSV 和 Excel 交易表保留币种及这些金额。历史更正或删除后重建受影响的账户持仓与每日快照。

业务日期限定为 1900-01-01 至上海当天。各类型共用 `account_id`、`product_id`、`date`、`kind`，可传 `note`。交易币种取标的币种。相同业务日期按服务器交易 ID 顺序处理。

| kind | 专属字段 |
| --- | --- |
| `opening` | `quantity`，`amount` 总成本或 `price` 均价二选一，可传 `fee` |
| `buy` / `sell` | `quantity`、`price`，可传 `fee` |
| `dividend` | `amount` 分红总额，可传 `fee` 税费 |
| `reinvest` | `amount` 分红额、`quantity` 再投份额，可传 `fee`。净分红用于新增买入成本 |
| `split` | `ratio`，例如每一旧股拆成两新股传 `"2"` |
| `money_update` | `balance`、`income`、`income_mode`，后者为 `cumulative` 或 `incremental` |

流水响应包含上述字段和 `id`、`currency`、`recorded_at`、`fx_rate`、`business_fx`、`cash`、`cash_cny`、`realized`、`realized_cny`。货基收益进入已实现收益，并单独显示 `money_income`。

## 持仓响应

顶层含 `role`、`ledger_ids`、`totals`、`usd_cny`、`hkd_cny`、`positions` 和 `closed_positions`。每个合并标的含身份字段、`quantity`、`cost`、`market_value`、`realized`、`unrealized`、`dividends`、`total_pnl`、对应的 `_cny` 金额以及 `accounts` 拆分。总市值缺分项时，`totals.market_value_cny` 为 `null`，`known_market_value_cny` 是已估值账户的部分和。

账本与家庭总览均按账户和标的回放。股票、公募和 QDII 份额大于零、货基平台余额大于零的切片属于 `positions`。其余有交易的切片进入同结构的 `closed_positions`，按最后交易日期、标的 ID 降序。两组可有相同标的，账户不重叠。标的和账户的 `trade_count` 与 `last_trade_date` 仅统计交易列表可见记录。转仓另计 `transfer_count` 与 `last_transfer_date`，同组双方按一次转仓汇总。没有对应记录时笔数为 0，日期为 null。总计汇总全部切片一次。已清仓成本、市值、未实现盈亏均为零，保留已实现盈亏和净分红。缺业务日汇率时相关人民币历史盈亏仍可能为空。Excel 持仓表只列现持仓，交易表和 CSV 保留筛选范围内全部交易。

账户明细额外返回 `account_id`、`account_name`、`ledger_id`、`platform`、`average_cost`、`cost_method`、`lots`、`reinvestments`、`valuation`、`fx`、`public_yield`、`snapshot_ready`。批次包含 `trade_id`、`date`、`kind`、`quantity`、`cost`、`unit_cost`、`cost_cny`、`fx_rate`。普通公募和 QDII 的成本批次为合并后的平均成本池。

`valuation` 和外币 `fx` 含 `value`、`source`、`currency`、`as_of`、`business_date`、`session`、`fetched_at`、`status`。货基公开指标采用 `public_yield.value` 万份收益及 `public_yield.annualized` 七日年化百分数。无同一业务日数据时采用最近一条有效历史记录，状态为 `stale_fallback`。当日探测失败也显示沿用。首次缺值为 `pending_valuation`。组合和家庭总览均以 `usd_cny` 和 `hkd_cny` 返回最新参考汇率。USD/CNY 和 HKD/CNY 采用业务日参考汇率，非报价日沿用最近历史参考值。

新注册密码 8–128 位，需包含小写字母和数字。兼容旧用户登录，最少 8 位。沿用输入首尾空白清理。会话有效期 30 天，邀请 7 天且一次有效，禁止兑换自己的账本邀请。登录和注册分别按用户名每自然分钟最多 10 次，生产入口另有来源限流。429 表示请求过频。导出提供 ASCII filename 和中文 UTF-8 filename*。手填余额跨日显示沿用前值。

401 表示登录无效，403 表示账本权限不足，404 表示资源缺失，409 表示数据冲突，422 表示参数或业务校验失败。错误响应包含 `detail`。

## 应用发布与 Android 下载

以下接口都要求有效的 Bearer 登录令牌，未登录返回 401。只读操作与账本角色无关。

- `GET /api/v1/app/releases` 返回 `server_version`、`latest` 和 `history`。服务版本取 `APP_VERSION`，未配置时取最新发布版本或 `dev`。清单缺失时最新版本为 null，历史为空数组。
- `latest` 和倒序的 `history` 使用同一记录格式，历史包含当前版本。字段包括 `version`（如 v1.0.1）、`version_code`（整数）、`released_at`（UTC ISO 8601）、`notes`（多行纯文本）、`min_supported_version`、`min_supported_version_code`（未指定均为 null）、`force_update`、`apk_available`、`apk_filename`、`apk_size`（字节）和 `apk_sha256`（十六进制）。无签名包时最后三项为 null。清理旧包后保留原元数据，客户端以 `apk_available` 判断能否下载。
- `GET /api/v1/app/releases/{version}/apk` 接受 `latest` 或 `v主.次.补丁`。版本无效、包被清理或文件不安全返回 404。成功返回 `application/vnd.android.package-archive`，带 Content-Disposition、Content-Length、X-Content-SHA256 和 Cache-Control: no-store。客户端应按清单中的具体版本下载并逐块校验摘要。

## MCP 查询与交易草稿

下列管理接口使用普通登录会话，只能管理本人签发的令牌。数据库版本 4 通过现有 `init` 新增 `mcp_tokens` 和 `mcp_logs` 两张表。

| 方法及路径 | 说明 |
| --- | --- |
| POST `/mcp/tokens` | 提交 `name`（1–80 字符）、`ledger_ids`（1–1000 个当前可读账本）、`scopes`（下表中的权限，至少一项，家庭汇总须搭配持仓或分析权限，trades:write 须搭配 portfolio:read、trades:read 且只能选本人账本）、`expires_days`（整数 1–365）。201 返回 `{token, grant}`，明文仅在创建时返回，服务端存储摘要 |
| GET `/mcp/tokens` | 返回授权数组，每项含 `id, name, ledger_ids, scopes, created_at, expires_at, last_used_at, revoked_at`。后两项未发生时为 null，账本列表显示签发时的选择 |
| DELETE `/mcp/tokens/{id}` | 撤销并返回 204，重复撤销仍返回 204。未知或他人的令牌返回 404 |
| GET `/mcp/logs` | 按记录编号倒序返回最近 100 次通过认证并进入工具分派的调用。字段为 `id, token_id, name, tool, created_at, status`，其中 status 为 HTTP 状态码。未知工具记为 unknown，不记录参数、结果或凭据 |

`GET /mcp/verify` 和 `POST /mcp/query/{tool}` 只接受 `Authorization: Bearer <MCP 令牌>`。普通登录凭据、无效、过期或已撤销的令牌返回 401。修改或重置密码会撤销全部 MCP 令牌。注销登录会话不影响独立签发的 MCP 令牌。握手返回 `{scopes, ledger_ids}`。每次查询重新求出授权账本与当前可读账本的交集，交集为空时仅能列出空账本列表。权限不足返回 403，未知工具返回 404，参数错误返回 422。

路径中的工具名省略 MCP 客户端的 `vestio_` 前缀。请求体为下表所列参数组成的 JSON 对象，无参数传 `{}`。`?` 表示可选，分页上限为 100。

| 工具 | 参数 | 所需权限与结果 |
| --- | --- | --- |
| `list_ledgers` | 无 | 任意有效授权，返回可读账本的 id、name、role |
| `list_accounts` | ledger_id | 任意有效授权，返回该账本账户列表 |
| `get_portfolio` | ledger_id, account_id?, product_id? | `portfolio:read`，持仓、已清仓标的及汇总 |
| `get_family_portfolio` | 无 | `portfolio:read` 和 `family:read`，仅汇总交集内账本 |
| `get_analysis` | ledger_id?, benchmark? | `analysis:read`，年化基准为 0–100 的整数，默认 3。省略账本时另需 `family:read`，返回交集内的家庭分析 |
| `get_product_performance` | ledger_id, product_id, account_id? | `analysis:read`，已交易标的走势图，去除逐笔事件 |
| `list_trades` | ledger_id, account_id?, product_id?, start?, end?, kind?, limit?, cursor? | `trades:read`，同交易流水分页，默认 30 笔，游标范围失效返回 409 |
| `get_snapshot` | ledger_id, date | `portfolio:read`，指定日期的账户标的快照 |
| `get_exchange_rate` | currency, day | `portfolio:read`，CNY、USD 或 HKD 对人民币的业务日汇率 |
| `search_products` | query, limit? | `portfolio:read`，按名称或代码查找交集账本内已交易标的，默认 20 项 |
| `list_products` | query, limit? | `trades:write`，搜索全局已登记标的，默认 20 项，供尚无流水的标的记账 |
| `preview_trade` | ledger_id, request_id, trade | `trades:write`，仅本人账本，新增待确认草稿 |
| `get_advanced_analysis` | ledger_id?, benchmark? | `portfolio:read` 和 `analysis:read`，全期分析，省略账本另需 `family:read` |
| `get_investment_report` | ledger_id?, benchmark? | 权限与高级分析相同，另附中文 `report` 文本 |

### 交易草稿与本人确认

数据库版本 5 新增 `mcp_drafts`。已签发的令牌不会自动增加权限。草稿使用新增交易的 `TradeInput`，金额、价格、份额等使用十进制字符串。每笔交易生成一个 UUID 作为 `request_id`。以下请求体用于 POST `/mcp/query/preview_trade`。

```json
{"ledger_id":1,"request_id":"f4a1275f-434e-4181-926d-16262c483ed5","trade":{"account_id":1,"product_id":2,"date":"2026-12-01","kind":"buy","quantity":"10","price":"180","fee":"1"}}
```

预览执行历史重算并回滚模拟写入。响应包括草稿编号、来源、交易原文、标的与账户、原币发生额 `cash`（分红再投为净再投金额，货基为录入收益，拆股为空）、折算发生额 `cash_cny`、交易日末份额 `quantity_after`、到期时间、状态和入账后的 `trade_id`。超时后使用同一令牌和原请求重试，返回同一草稿的当前状态。请求编号被复用到其他内容时返回 409。有效期为 15 分钟或令牌剩余有效期中较短者。

以下接口只接受普通登录会话，MCP 令牌无法执行。两个操作的请求体均为 `{}`，不可修改已预览的交易。重复同一决定返回原结果。

- GET `/mcp/drafts` 列出本人仍可见且未过期的待处理草稿。
- POST `/mcp/drafts/{id}/confirm` 复核所有者、令牌、有效期及账本版本，复用原交易防重编号入账，返回 `confirmed`。账本变化或草稿过期返回 409，先核对流水再生成新草稿。
- POST `/mcp/drafts/{id}/reject` 拒绝草稿，返回 `rejected`。相反决定冲突返回 409。

### 高级分析与报告

`benchmark` 是年化百分数整数，范围 0–100，默认 3。时间范围为首笔记录至今。返回 `currency_exposure`（计价币种，含现金）、`allocation`（资产类别）、`concentration`（最大类别和权重）、`pnl_contribution`（含清仓和现金净收入）、`twr`、`xirr`、`drawdown`、`benchmark`（同期基准收益）、`excess` 及 `stale`。权重和收益率按小数比例传输。净资产缺失或非正时权重为空，缺少估值或汇率时相关派生值保持 null。
