# 维序 MCP 服务

使用官方 Python MCP SDK，将查询转交维序 API。服务不连接数据库，账本可见性、令牌权限、计算和审计均由后端处理。每个客户端使用单独签发的维序 MCP 令牌。

## 本地运行

在本目录使用 Python 3.13，以下示例假设维序 API 已监听本机 8000 端口。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
$env:VESTIO_API_URL = "http://127.0.0.1:8000/api/v1"
.\.venv\Scripts\python.exe server.py --transport http
```

客户端选择 Streamable HTTP，地址填 `http://127.0.0.1:8001/mcp`，每次请求带 `Authorization: Bearer <维序 MCP 令牌>`。HTTP 模式不使用环境里的令牌。默认拒绝带 Origin 的请求。如客户端发送 Origin，在启动服务前设置 `VESTIO_MCP_ALLOWED_ORIGINS`，按逗号分隔完整来源，例如 `https://client.example.com,http://localhost:6274`。该选项只校验来源，不提供跨域预检支持。

默认只监听本机。容器内启动命令绑定 `0.0.0.0:8001`，默认上游为 `http://api:8000/api/v1`。反向代理应保留 Authorization。无需认证的 `GET /health` 只检查 MCP 进程，调用 `vestio_list_ledgers` 可验证令牌和上游连通性。

## stdio 客户端

让客户端直接启动虚拟环境中的 Python，参数为 server.py 的绝对路径，默认使用 stdio。将以下示例的目录换成本机路径，通过客户端的密钥配置向子进程注入 `VESTIO_MCP_TOKEN`。启动时会先验证令牌。

```json
{
  "mcpServers": {
    "vestio": {
      "command": "E:/Projects/mcp-server/.venv/Scripts/python.exe",
      "args": ["E:/Projects/mcp-server/server.py"],
      "env": {
        "VESTIO_API_URL": "http://127.0.0.1:8000/api/v1",
        "VESTIO_MCP_TOKEN": "<维序 MCP 令牌>"
      }
    }
  }
}
```

## 工具及权限

工具统一使用 `vestio_` 前缀。先用 `vestio_list_ledgers` 选账本，再用 `vestio_list_accounts` 获取账户编号。

| 工具（省略前缀） | 所需权限 |
| --- | --- |
| list_ledgers、list_accounts | 有效令牌，仅限授权范围 |
| get_portfolio、get_snapshot、get_exchange_rate、search_products | portfolio:read |
| get_family_portfolio | portfolio:read 和 family:read |
| get_product_performance、get_analysis | analysis:read，get_analysis 省略 ledger_id 时还需 family:read |
| list_trades | trades:read |
| get_advanced_analysis、get_investment_report | portfolio:read 和 analysis:read，省略 ledger_id 时还需 family:read |
| list_products、preview_trade | trades:write，签发时须同时选择 trades:read、portfolio:read 且仅限本人账本 |

家庭汇总仅包含令牌获准读取且当前仍可访问的账本。search_products 仅检索这些账本中已交易的标的。日期用 YYYY-MM-DD。金额、份额和汇率保留十进制字符串，缺值保留 null。列表结果在 structuredContent 中放入 items，文本内容仍是 JSON 数组。

进阶分析和投资报告的 `benchmark` 是 0 到 100 的整数年化百分比，默认 3。投资报告同时返回结构化数据和 `report` 文本。

## 辅助记账

按名称或代码调用 `vestio_list_products` 搜索已登记的全部标的，默认返回 20 条。核对账本、账户、标的和交易内容后调用 `vestio_preview_trade`。例如买入时传入以下参数。

```json
{
  "ledger_id": 1,
  "request_id": "bc041115-dcee-4410-b2c5-303c88031512",
  "trade": {
    "account_id": 1, "product_id": 2, "date": "2026-01-01",
    "kind": "buy", "quantity": "100", "price": "1.2345", "fee": "0.10"
  }
}
```

每笔新交易生成独立 UUID。超时或重试时复用原 `request_id` 和完整交易内容。草稿处于 `pending` 时尚未入账，须由本人在 15 分钟内登录 Web 核对并确认。MCP 和 Muse 均无确认工具。重试时检查返回状态，`confirmed` 对应已入账的 `trade_id`，`rejected` 或 `expired` 表示草稿已失效。

## 验证

```powershell
.\.venv\Scripts\python.exe -m pip install pytest
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe check_integration.py
```

单元测试使用模拟 API。联调脚本需先安装 backend 虚拟环境，使用临时 SQLite 和本机服务验证 MCP、Muse 接口及本人会话确认流程。工具变更后运行 `check_integration.py --generate` 同步 `web/public/vestio-muse.json`。
