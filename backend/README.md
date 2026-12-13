# 维序 Vestio 后端

Python 3.13 本地运行示例，下面命令在 `backend` 下执行。

```powershell
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r requirements.txt
.venv/Scripts/python.exe -m ledger.worker init
.venv/Scripts/python.exe -m ledger.worker invite
.venv/Scripts/python.exe -m uvicorn ledger.main:app
```

启动后可使用打印的一次性邀请码注册首个用户。运行测试用 `.venv/Scripts/python.exe -m pytest`，测试通过独立 SQLite 文件验证 API 与 Decimal 保存精度。运行行情探测用 `.venv/Scripts/python.exe scripts/verify_market_data.py`。API 对接见 [API.md](API.md)，行情记录见 [MARKET_DATA_VERIFICATION.md](MARKET_DATA_VERIFICATION.md)。

生产配置与旧卷迁移见 [DEPLOY.md](../DEPLOY.md)。API 仅在容器网络内监听 8000。生产由 init 执行建表与补索引，SQLite 启动自动初始化。独立运行可设置 DATABASE_URL 或 POSTGRES_HOST、POSTGRES_USER、POSTGRES_PASSWORD、POSTGRES_DB。测试环境可设 LEDGER_AUTO_CREATE=1。不要将测试连接指向生产库。

行情单轮运行用 python -m ledger.worker once。常驻 poll 默认间隔 900 秒，上海时间 19 时至次日 1 时最多间隔 300 秒，最低 60 秒。每轮清除已过期会话、邀请码及认证计数，更新当日快照，补录历史行情、单位净值和汇率并重算受影响快照。

历史扫描覆盖已清仓标的，持有中的标的和非零外币现金检查至昨日，当日由实时任务覆盖。标的向前多取 14 天，汇率多取 7 天。首日无前值、标的间隔超过 12 天、汇率间隔超过 5 天或交易与资金日缺汇率时触发补录。全局成功探测当日复用，新增或更正记录会重新检查。货币基金使用手工余额。Yahoo 日线按后续拆股事件还原实际价格，Nasdaq 备选仅使用能核实无后续拆股的日期。

## 手动估值

`initialize` 自动创建 `valuation_jobs` 表和索引。提交时以账本行锁（SQLite 使用 `BEGIN IMMEDIATE`）串行检查重复任务和冷却时间。执行者原子认领，先在事务外抓取当前账本仍持有的标的、USD/CNY、HKD/CNY 和该账本的历史缺口（含已清仓标的），再按原有写锁更新共享报价、探测状态与快照。抓取失败保留有效值。接口与计数见 [手动估值](API.md#手动估值)。

- SQLite 默认 `MANUAL_VALUATION_MODE=inline`，仅启动 uvicorn 即可，后台线程使用独立数据库会话。测试可注入 `app.state.valuation_runner(sessions, ledger_id)`，依次返回目标、更新、缺值和历史汇率更新数。
- PostgreSQL 默认 `MANUAL_VALUATION_MODE=worker`，API 只排队，另启动 `python -m ledger.worker poll`。空闲时每 1.5 秒检查队列，与定时全量任务独立。`once` 只执行全量估值。SQLite 也可显式设置 worker 模式联调。
- `MANUAL_VALUATION_COOLDOWN_SECONDS` 默认 30，设为 0 可关闭。再次提交可复用未超时任务，创建满 5 分钟仍未完成时允许重新排队。

## 批量导入

接口与校验顺序见 [Web 批量导入](API.md#web-批量导入)。模板生成和数字读取在 ledger/workbook.py，预检与提交共用 ledger/imports.py。为避免二进制浮点转换，读取器在 openpyxl 解析数值前保留原始十进制文本，依赖其 3.1 系列的流式解析接口。升级时请运行完整 pytest，尤其检查原生数字、文本高精度金额、日期与空行的回归用例。

## 旧版本验收记录（不覆盖本次改动）

2026-12-09 在 Python 3.13.13、pytest 9.2.0 下运行 API 验收。SQLite 9 项通过，使用临时 PostgreSQL 17.12 实例和隔离 schema 复跑同样 9 项均通过。测试覆盖 FIFO 与历史汇率、分红与再投、拆股、普通公募和 QDII 平均成本、估值降级、货基、跨账户合并、历史更正回滚与快照重算、只读权限、家庭防重复以及 CSV 和 Excel 双工作表导出。

真实行情还通过独立 SQLite 试跑了定时任务入口。AAPL 单股期初持仓原币成本为 USD 100，股票行情和历史 USD/CNY 汇率加载后，人民币成本为 667.0600，当前人民币市值为 2349.138735，当日快照已生成。本机未运行 Docker Compose 容器。

## 股票类别升级

SQLite 开发服务启动或 PostgreSQL 部署的 `ledger.worker init` 在初始化事务里将 products.kind 从 `stock` 更新为 `us_stock`，可重复运行。原列为 VARCHAR，无需删表或修改类型。标的 ID、账户、交易、汇率和快照关联保持不变。SQLite 使用十进制文本，PostgreSQL 使用 NUMERIC。旧数据若把港股误记为 USD 美股，应先核对原币和交易明细，系统不会自动换币。

升级前先备份并暂停旧 api、market，待 init 完成后使用同一版本服务和客户端。已有港股记录时旧版无法解释新类别，回滚需恢复升级前备份并核对升级后的新增记录。
