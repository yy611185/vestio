# 维序 Vestio 部署与运维

以下为 Linux 服务器操作步骤和验收标准，尚未在本版执行。服务端压缩包包含构建源码，不含镜像、生产数据、Android 工程或签名密钥。

## 数据库版本 3 与客户端升级

1. 在隔离环境验收。正式升级时先停止旧 api、market，执行并校验 PostgreSQL 备份。不要同时运行新旧写入端。
2. 使用新版 `init`。版本记录位于 `schema_versions`。迁移增加设备信息、审计、写入凭据及服务心跳，按账户与标的从首笔拆股日起重建快照。版本 2 增加账本和账户归档标记、资金流水及对账记录表。已有账本和账户保持启用，现金统计按账户和币种由用户录入后开启。大账本请预留维护时间和磁盘空间。
   版本 3 新增估值任务心跳和对账原始身份。旧对账只根据可匹配的写入凭据回填账本与账户 ID，历史名称和平台留空。检查升级前后的对账笔数、系统值与差额，确认重复执行 `init` 结果一致。
3. 升级 Web 和 Android 后开放写入。旧版提交缺少请求编号或交易版本时返回 428。原有同平台同名账户保留，所有者在设置中按 ID 逐个改名，处理完再运行一次 init 建立唯一索引。存在冲突期间，服务端仍会拒绝新增重复账户。
4. 检查 `/api/v1/health` 与 Web 设置中的服务状态，核对交易笔数、拆股日前后市值、家庭只读与导出。发布脚本拒绝无法报告数据库版本的旧镜像和不兼容的降级。回退时先冻结写入、保留新增记录，在隔离库恢复并核对旧备份，再切换到匹配的镜像。

忘记密码时，由有权管理服务器的人员在可信终端执行 `docker compose exec api python -m ledger.worker reset-password`。按提示输入用户名和两次新密码，所有旧会话立即失效，系统会写入密码重置记录。不要将密码作为命令行参数或写入日志。

## 自动演练及可选异地存储

默认 daily 在备份容器中按日保存 dump 和 SHA-256，随后在私有临时目录启动关闭 TCP 的新 PostgreSQL 实例。恢复后读取用户、流水、快照计数，检查交易账户、标的和币种关联，结束时销毁临时实例。请为恢复副本预留磁盘空间。演练不代替对真实资产金额和恢复时间的人工验收。手工复验可用 `docker compose run --rm --no-deps backup drill --backup /backups/实际文件.dump`。

本地 dump 仍为明文，请保护宿主机目录和磁盘。启用异地备份需要预先准备独立 S3 兼容存储。密钥或仓库丢失会导致无法解密，密钥须另行离线保管。

1. 将 restic 仓库密码保存在部署目录的 `secrets/restic_password`，仅允许管理员及备份容器的 postgres 用户读取（Alpine 镜像通常为 UID 70）。不要纳入 Git。
2. 在服务器 .env 填写 `RESTIC_REPOSITORY=s3:https://存储域名/专用桶/vestio`、`BACKUP_S3_KEY`、`BACKUP_S3_SECRET`、`BACKUP_S3_REGION` 和 `OFFSITE_ENABLED=1`。仅给专用仓库授权。自动发布按开关追加覆盖清单。手工部署时也必须追加 `-f docker-compose.offsite.yml`。以下命令用于已配置 GHCR 生产镜像的环境，本地构建省略 prod 清单。
3. 全新仓库只执行一次 init。已有仓库先用 snapshots 核对。确认目标无误后再启动 daily。

```bash
dc=(docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.offsite.yml)
"${dc[@]}" run --rm --no-deps --entrypoint restic backup --no-cache init
"${dc[@]}" up -d --no-deps backup
"${dc[@]}" run --rm --no-deps --entrypoint restic backup --no-cache snapshots
```

恢复时在空目录中执行 `restic --no-cache restore 快照ID --target 隔离目录`，取得同一批次的 dump 与校验文件后，按下文执行隔离恢复。异地仓库不自动删除快照，请单独制定容量和保留策略。

设置页显示最近一次成功时间。行情任务超过两个周期加两分钟、备份或演练超过 26 小时标为超时。未启用异地仓库时异地状态为未收到记录。查看 `docker compose logs market backup` 排查失败。备份和恢复验证独立记录成功时间，异地上传失败不会删除本地副本。

## 美股与港股升级

自动发布脚本检测到旧美股记录时会在 init 前短暂停止 api 和 market，数据库保持运行。若 init 失败，排查并重新发布成功后再开放写入。旧版 `stock` 改为 `us_stock`，港股使用 `hk_stock`。首次升级先备份，暂停旧版 api 和 market，执行新版 init，再启动同一版本的服务并更新 Android。初始化会重复安全地更新旧类别，不会更改产品 ID 或重写交易。升级后核对历史股票 FIFO 批次、交易笔数和快照。旧客户端不能解析新类别，回滚需先核对是否已有港股数据，详见 [后端升级说明](backend/README.md)。

## Excel 导入升级

同步重建后端与 Web 镜像。后端通过 requirements.txt 安装 python-multipart、defusedxml 和 openpyxl，Web 镜像包含 nginx.conf 及 api-proxy.inc。额外配置反向代理时，为预检和入库路径预留至少 6 MB 请求体空间以容纳表单边界。文件上限由 API 校验，单个 .xlsx 不超过 5 MB。使用测试账本从「交易流水」下载模板、预检和确认，核对持仓与导出结果，再检查家人只读账本隐藏导入入口。

## 手动估值升级与验收

备份数据库后先运行新版 init 创建 `valuation_jobs` 与索引，同步升级 api、market、Web 和 Android。生产使用 PostgreSQL 默认 worker 模式。api 仅连接 database、application，market 连接 database、outbound，行情凭据仅交给 market。保持 `ledger.worker poll` 常驻，队列空闲时每 1.5 秒检查一次，全量周期仍由 `MARKET_INTERVAL_SECONDS` 控制。可在 .env 设置 `MANUAL_VALUATION_COOLDOWN_SECONDS`，默认 30，0 关闭冷却。修改后重新创建 api 容器。

用所有者账本新增交易后点击「立即估值」，核对结果、持仓与快照，冷却期内再试应看到剩余秒数。若长期排队，检查 market 日志、数据库连接与 init 版本。客户端等待 90 秒后停止查询，服务端继续运行。创建满 5 分钟的未完成任务会在重新发起时标记失败。切换到家庭总览与家人账本，确认只有提示中心可查看估值异常及溯源。

## 新装

1. 准备已安装 Docker Engine 和 Compose v2 的 Linux 主机，允许拉取镜像、安装依赖和访问行情源。域名 A 记录指向主机，有 AAAA 时确保 IPv6 也可达。开放 TCP 80、443，限制 SSH 来源，不发布 5432、8000、8080。使用独立主机目录和固定 Compose 项目名，避免误连其他卷。
2. 解压到空目录，在含 docker-compose.yml 的目录执行以下命令。仅新装时复制模板。

```sh
umask 077
cp .env.example .env
chmod 600 .env
openssl rand -hex 32
openssl rand -hex 32
vi .env
sudo install -d -m 0700 -o 70 -g 70 backups
docker compose config --quiet
docker compose build --pull
docker compose up -d
docker compose ps -a
docker compose logs --tail=60 init api mcp web caddy market backup
```

分别将两次随机值填入 POSTGRES_PASSWORD（数据库管理员 ledger）和 LEDGER_DB_PASSWORD（业务角色 ledger_app）。DOMAIN 只填真实域名。备份镜像使用 postgres:17-alpine 的 postgres 用户，默认 UID/GID 为 70，启用用户映射时按实际映射调整宿主目录。db 使用官方镜像内的 postgres 用户和 Docker 命名卷。若使用旧卷，须确认 postgres 对数据目录拥有读写权限。常驻服务均配置为非 root 运行。

WEB_CONCURRENCY 默认 2，MARKET_INTERVAL_SECONDS 默认 900，BACKUP_KEEP_DAYS 默认 14 且必须为正。APCA_API_KEY_ID 和 APCA_API_SECRET_KEY 可成对提供给行情进程。CORS_ORIGINS 同源留空，跨域填逗号分隔的完整 HTTPS 来源，Web 单独构建时可设 VITE_API_BASE=https://域名/api/v1。不要公开 .env、完整 compose config 输出、邀请码、备份或签名资料。

Caddy 自动申请与续期证书，证书保存在 certificates 卷。公网只经 Caddy → web:8080 → api:8000。转发头仅适用于当前隔离网络，禁止将 api 直接暴露或接入不受信的容器。init 正常结束应为退出码 0。替换下方示例域名后检查 HTTPS 和重定向。

```sh
curl -I http://ledger.example.com/
curl -fsS https://ledger.example.com/api/v1/health
docker compose exec web nginx -t
docker compose run --rm init python -m ledger.worker invite
```

期望跳转到同域 HTTPS，健康响应为 {"status":"ok"}。在网页选择邀请注册，输入输出中的 invite。首个用户拥有自己的账本，系统没有跨账本超级管理员。后续家人使用账本所有者生成的一次性邀请。

## 旧版 PostgreSQL 17 升级

旧版由 ledger 超级用户建表，已有卷不会再执行 db-init.sh。保留旧密码、原目录与项目名。先在旧环境暂停写入并保存独立备份。以下适用于原项目独占的 ledger 数据库，其他结构需先核对所有权。

```sh
umask 077
docker compose stop api market
docker compose exec -T db pg_dump -U ledger -d ledger -Fc > before-upgrade.dump
docker compose exec -T db pg_restore --list < before-upgrade.dump > /dev/null
```

切换文件并补齐 .env 和备份目录。以下仅在旧版尚无 ledger_app 角色时执行一次。迁移限定为应用表，关联自增序列随表转移。

```sh
docker compose up -d --wait db
docker compose exec -T db sh /docker-entrypoint-initdb.d/10-ledger.sh
docker compose exec -T db psql -U ledger -d ledger -v ON_ERROR_STOP=1 <<'SQL'
BEGIN;
SELECT format('ALTER TABLE public.%I OWNER TO ledger_app', tablename)
FROM pg_tables WHERE schemaname='public' AND tableowner='ledger'
AND tablename IN ('users','login_sessions','ledgers','grants','invites','accounts','products','trades','quotes','quote_probes','daily_snapshots','auth_windows')
\gexec
COMMIT;
SQL
docker compose up -d --build
```

日常升级先备份，保留上一版文件、镜像和卷。执行 docker compose config --quiet 和 docker compose up -d --build，复核 init、健康、日志及持仓。初始化补表和索引，并迁移旧美股类别，不负责任意列迁移。失败时暂停写入，兼容时恢复上一版镜像，否则先恢复到独立库核对。禁止 down -v。修改已有数据库密码需先在 PostgreSQL 中同步轮换角色密码，再更新 .env 并重建相关容器。

## 每日备份及隔离恢复

backup 启动立即备份，完成后间隔 24 小时。每日任务仅在新归档通过目录检查、SHA-256 校验和隔离试恢复后清理过期归档。试恢复失败时保留旧副本，及时检查日志和磁盘余量。监控 backup 健康及日志，每日将 dump 和同名 .sha256 成对加密复制到异地，定期演练。备份含会话、授权和金融数据，限制访问。校验和只能检测损坏，须确保备份来自可信来源。

```sh
docker compose logs --tail=10 backup
docker compose exec backup ls -lt /backups
docker compose run --rm --no-deps backup backup --out-dir /backups
```

从输出选择完整文件名，替换下方示例。使用未存在的空库，建库失败立即停止。恢复使用单事务，成功后打印用户、交易、快照行数。与备份时记录及样本持仓对账。不要对在线库执行恢复。

```sh
set -e
FILE=ledger_pg_YYYYMMDDTHHMMSSffffffZ.dump
DRILL=ledger_drill_$(date +%s)
docker compose exec -T db createdb -U ledger -O ledger_app "$DRILL"
docker compose run --rm --no-deps backup restore --pg-dsn "$DRILL" --backup "/backups/$FILE"
docker compose exec -T db psql -U ledger -d "$DRILL" -c 'SELECT count(*),max(date) FROM trades'
```

演练库核验后按数据保留制度清理。灾难恢复切换前停止 api、market、backup，确认恢复目标，清除恢复库的 login_sessions 与 invites，防止恢复已注销会话或已消费邀请码。统一修改 Compose 中业务连接 POSTGRES_DB 和 POSTGRES_BACKUP_DSN 指向已核对的恢复库，确认 ledger_app 可建表，再启动并复查健康、权限和备份。

自动发布脚本只支持 Compose 内的 db:5432。建议让 POSTGRES_DB 和 POSTGRES_BACKUP_DSN 使用相同的裸库名（字母、数字、下划线），保留 POSTGRES_HOST=db 和 PGHOST=db。脚本拒绝空目标、带查询参数或片段的连接 URI、PGHOSTADDR、PGSERVICE、PGDATABASE 等覆盖设置。备份的键值连接串仅支持无引号、无转义、键不重复的简单写法，凭据可通过 Compose 中的 PGPASSWORD 提供。目标无法确认时会在停服前退出。

## 故障处理及验收

- 502 或健康异常时检查 docker compose logs --tail=100 db init api web，确认数据库角色、应用密码和初始化结果。证书失败查看 caddy 日志、DNS 和端口。备份失败检查 UID、磁盘、密码及归档目录。
- 行情沿用时核对来源、业务日期、获取时间及 market 日志。在服务器执行 docker compose run --rm --no-deps market python scripts/verify_market_data.py 单独探测，不写业务库。历史长区间重算可能占用数据库锁，超时先查流水是否已写入再重试。
- 在独立验收环境执行以下命令。pytest 默认使用隔离 SQLite，生产同版本 PostgreSQL 需另用测试部署检查注册、同时写入、超卖回滚和快照一致性。

```sh
(cd backend && python3.13 -m venv .venv && .venv/bin/python -m pip install -r requirements.txt && .venv/bin/python -m pytest -q)
(cd web && npm ci && npm run build && npm test)
```

Web 使用 Node 24。检查七种流水、FIFO 与平均成本、汇率和货基收益。用两个测试账号核对只读授权、家庭去重、撤销、注销后 401、导出日期边界和双工作表。确认 HTTPS 和隔离恢复后再接入真实数据。

## Android 完整工程构建

在含 gradlew.bat 的完整工程设置 JDK 17、Android SDK 37、local.properties 和 Python 3.13 后端虚拟环境。用安全凭证系统注入 LEDGER_KEYSTORE_FILE（绝对路径）、LEDGER_KEYSTORE_PASSWORD、LEDGER_KEY_ALIAS、LEDGER_KEY_PASSWORD。缺少全部签名参数时只生成未签名包，部分缺失会终止配置。密钥库和密码分开保管，后续升级沿用原签名。

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
backend\.venv\Scripts\python.exe app\src\test\run_fastapi_integration.py
apksigner verify --verbose --print-certs app\build\outputs\apk\release\app-release.apk
```

将 SDK build-tools 所在目录加入 PATH 并核对证书指纹。Release 仅用 HTTPS。可在打包时通过环境变量 `LEDGER_SERVER_URL` 或本地不入库的 `local.properties`（`ledger.serverUrl=https://ledger.example.com`）预填默认后端地址，也可在 App 顶栏或「设置 → 登录与安全 → 切换数据源」填写 https://ledger.example.com，不加 /api/v1。离线演示记录不会上传。真机验收登录、邀请兑换、只读隔离、导出保存与主动分享。

## MCP 与自定义连接器

此版本需要数据库版本 5。按上文流程备份并运行新版 init，版本 4 新增令牌和访问记录表，版本 5 新增交易草稿表。生产部署需要同一版本的 backend、mcp、web、backup 和 caddy 镜像。升级后不能直接回滚到只支持旧数据库版本的服务。

Compose 将 mcp 限制在 application 网络中，无需映射宿主机端口或配置数据库密码。Web 的 Nginx 将精确路径 /mcp 代理到 mcp:8001。上游反代须保留 Authorization、Accept 和 MCP 协议头。默认拒绝带 Origin 的 MCP 请求。若可信客户端发送 Origin，可为 mcp 服务设置 VESTIO_MCP_ALLOWED_ORIGINS，按逗号列出完整来源。

验收时先检查 `docker compose ps mcp` 显示 healthy，再检查以下两个地址。第一条不带令牌，应返回 401。第二条应返回含 13 个查询操作和 1 个草稿操作的 OpenAPI JSON。

```sh
curl -i "https://${DOMAIN}/mcp"
curl -fsS "https://${DOMAIN}/vestio-muse.json"
```

本地联调在 backend 和 mcp-server 分别安装依赖后，从 mcp-server 目录用其虚拟环境执行 `python check_integration.py`。脚本创建临时 SQLite 账本并启动两个回环服务。工具参数变更后加 `--generate` 更新 web/public/vestio-muse.json，再构建 Web。
