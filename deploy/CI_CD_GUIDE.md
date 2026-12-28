# 维序 Vestio 自动部署指南（GitHub Actions + GHCR + 香港 2G2C 云服务器）

本方案采用 **CI 构建并推送私有 GHCR 镜像 → 云服务器仅拉取预构建镜像并平滑更新** 的架构：
- **零编译内存占用**：Node 24 / Vite / Python 依赖全部在 GitHub Actions 云端构建，香港 2G RAM / 2 vCPU 服务器只负责拉取增量镜像并重启容器，杜绝本地编译 OOM。
- **测试门禁**　面向 `main` 的拉取请求、推送及手动正常发布都会执行后端、备份、Web 与 Android 验收。拉取请求只验收。正常发布须等两组验收全部通过才生成版本计划。
- **数据安全**：发布脚本永远不执行 `down -v`，不覆盖服务器 `.env` 和 `backups/`，每次升级已有库前自动触发一次 `pg_dump` 备份。
- **Web 自动跟随最新**：Nginx 对 `/` 禁用缓存（`expires -1`）、对带哈希的 `/assets/` 长期缓存，发版后刷新页面即刻切到最新版。

---

## 一、本地电脑一次性接入 GitHub 私有仓库

1. 在 GitHub 新建一个 **Private（私有）** 仓库（例如 `vestio`，先不要勾选初始化 README / .gitignore）。
2. 在本地项目根目录 `D:\Projects` 打开 PowerShell，初始化仓库并推送到 `main`：

```powershell
cd D:\Projects
git init -b main
git status   # 确认没有 .env、*.jks、backups/、ledger-server.tar.gz 等敏感文件
git add .
git commit -m "chore: init vestio project with ci-cd"
git remote add origin https://github.com/<你的用户名>/<你的仓库名>.git
git push -u origin main
```

> 首次推送前若尚未配置 GitHub Secrets，Actions 仍会完成自动测试与 4 个镜像推送到私有 GHCR，并在部署步骤友好跳过。

---

## 二、香港 2G2C 服务器一次性准备

登录你的香港 Linux 服务器，按顺序完成以下 4 项配置（只需执行一次）：

### 1. 开启 2GB Swap（2G 内存主机强烈建议）

```sh
if [ ! -f /swapfile ]; then
  sudo fallocate -l 2G /swapfile
  sudo chmod 600 /swapfile
  sudo mkswap /swapfile
  sudo swapon /swapfile
  echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
fi
free -h
```

### 2. 确认 Docker Engine 与 Compose v2 可用

```sh
docker --version
docker compose version
```

> 若后续部署使用非 root 运维账号（推荐），确保该用户已加入 `docker` 用户组：`sudo usermod -aG docker <部署用户名>`（重新登录后生效）。

### 3. 创建固定部署目录、`.env` 与 `backups/`

假设部署目录为 `/opt/vestio`（如果服务器已按 `DEPLOY.md` 部署在旧目录，直接使用原目录即可，**切勿更换目录名或 Compose 项目名以免找不到原数据库卷**）：

```sh
sudo mkdir -p /opt/vestio/deploy
sudo chown -R "$USER:$USER" /opt/vestio
cd /opt/vestio

# 创建备份目录（postgres:17-alpine 内 postgres 用户 UID/GID 默认为 70）
sudo install -d -m 0700 -o 70 -g 70 /opt/vestio/backups

# 仅首次新装时创建 .env（已有 .env 请保留不动！）
umask 077
cat > /opt/vestio/.env <<'EOF'
POSTGRES_PASSWORD=替换为_openssl_rand_-hex_32_生成的密码1
LEDGER_DB_PASSWORD=替换为_openssl_rand_-hex_32_生成的密码2
DOMAIN=ledger.example.com
CORS_ORIGINS=
WEB_CONCURRENCY=2
MARKET_INTERVAL_SECONDS=900
APCA_API_KEY_ID=
APCA_API_SECRET_KEY=
BACKUP_KEEP_DAYS=14
EOF
chmod 600 /opt/vestio/.env
```

> 2G 内存小主机若同时运行其他服务，可将 `.env` 中的 `WEB_CONCURRENCY` 调为 `1`（个人/家庭使用完全够用且更省内存）。

### 4. 生成部署专用 SSH 密钥对

在本地或服务器上生成一对专门给 GitHub Actions 用的 ed25519 密钥（**不要设密码短语**）：

```sh
ssh-keygen -t ed25519 -C "github-actions-vestio-deploy" -f ~/.ssh/vestio_ci_deploy -N ""
```

- 将**公钥** `~/.ssh/vestio_ci_deploy.pub` 的内容追加到服务器的 `~/.ssh/authorized_keys`（权限 `600`）。
- 记下**私钥** `~/.ssh/vestio_ci_deploy` 的完整内容，下一步填入 GitHub Secret `SERVER_SSH_KEY`。
- （可选但更安全）在服务器或本机获取服务器指纹用于固定主机校验：
  ```sh
  ssh-keyscan -p 22 -H <你的服务器IP>
  ```

---

## 三、在 GitHub 仓库配置 Secrets

打开你的 GitHub 仓库 → **Settings → Secrets and variables → Actions → Repository secrets**，添加：

| Secret 名称 | 必填 | 说明 / 示例 |
| --- | --- | --- |
| `SERVER_HOST` | 必填 | 香港服务器公网 IP 或管理域名 |
| `SERVER_USER` | 必填 | SSH 登录用户名（需有 `docker` 权限及 `/opt/vestio` 写权限） |
| `SERVER_SSH_KEY` | 必填 | 部署专用 SSH **私钥**完整内容（含 `BEGIN/END OPENSSH PRIVATE KEY`） |
| `SERVER_DEPLOY_DIR` | 选填 | 服务器部署目录绝对路径，默认 `/opt/vestio` |
| `SERVER_PORT` | 选填 | SSH 端口，默认 `22` |
| `SERVER_SSH_KNOWN_HOSTS` | 推荐 | `ssh-keyscan` 输出结果，用于严格校验服务器指纹 |

> **ARM64 服务器注意**：如果香港 VPS 是 ARM 架构（运行 `uname -m` 输出 `aarch64`），请在仓库 **Settings → Secrets and variables → Actions → Variables** 中新建变量 `DOCKER_PLATFORM`，值填 `linux/arm64`（默认 `linux/amd64` 适用于常规 x86_64 服务器）。

> **GHCR 权限**：流水线直接使用 GitHub 内置短效 `GITHUB_TOKEN` 推送并在部署时以标准输入方式临时登录拉取镜像，结束后立即 `docker logout`，**无需额外配置长期 PAT**。

---

## 四、日常开发与一键自动更新

完成以上一次性配置后，日常只需在电脑上正常开发并推送：

```powershell
git add .
git commit -m "feat: 你的改动说明"
git push
```

### 主流程与验收范围

[主工作流](../.github/workflows/ci-deploy.yml) 并行执行两组检查。

| 检查 | 执行内容 |
| --- | --- |
| 后端、备份与 Android | 临时 SQLite 全套测试。独立 PostgreSQL 17 服务按用例创建隔离 schema，覆盖迁移、读快照与并发写入、任务恢复及账本核算。备份镜像在禁用网络的容器内演练恢复。Android 使用 `app/src/test/run_fastapi_integration.py` 启动本机临时 FastAPI 并运行 `testDebugUnitTest`，检查真实 HTTP 生命周期用例未跳过，再执行 `assembleDebug`。 |
| Web | Node 24 执行 `npm ci`、构建和冒烟测试。Playwright 使用 Chromium 逐个运行 `backend/scripts/web_*_e2e.py`，覆盖导入、记账、收益、撤权和丢响应重试。每个脚本启动本机 API 和独立的临时 SQLite 账本。 |

[Web 工作流](../.github/workflows/web-v3.yml) 保留独立手动验收入口 **Vestio Web verification**，同时由主流程直接调用。测试构建使用当前提交的 `ci-<SHA>` 和同源 `/api/v1`，只读检出源码，无需服务器凭据。旧入口依赖固定镜像和站点，现已移除独立上传与替换生产容器的步骤。

### 发布路径

Web 生产发布统一走主工作流。Web 镜像的 `VITE_APP_VERSION` 来自 `deploy/release_meta.py` 生成的版本计划，站点由服务器 `.env` 的 `DOMAIN` 配置。默认同源访问 API，独立 API 地址可通过仓库变量 `VITE_API_BASE` 配置，需包含 `/api/v1` 前缀。

验收成功后构建并推送 `backend`、`backup`、`mcp`、`web`、`caddy` 五个镜像到私有 GHCR，同步 Compose 清单和 `deploy/release.sh`。服务器校验配置、拉取镜像、升级前执行 `pg_dump` 备份，随后初始化数据库并检查 `api`、`mcp` 和 `web` 的健康状态，再启动 `market` 和 `backup`。脚本不会自动清理全机镜像。

### 首次新装完成后的初始化邀请码
如果是全新空库首次通过 CI 部署成功，登录服务器执行一次以下命令生成首个注册邀请码：

```sh
cd /opt/vestio
source .last-release
IMAGE_PREFIX="$IMAGE_PREFIX" IMAGE_TAG="$IMAGE_TAG" \
  docker compose -f docker-compose.yml -f docker-compose.prod.yml run --rm init python -m ledger.worker invite
```

---

## 五、一键版本回滚与运维红线

### 1. 在 GitHub 网页上一键回滚
如果某次发布后发现异常：
1. 在服务器查看上次版本记录：`cat /opt/vestio/.last-release`，或在 GitHub 仓库右侧 **Packages** 中找到之前的稳定标签（如 `sha-a1b2c3d4e5f6`）。
2. 打开 GitHub 仓库 → **Actions → CI & Deploy (Vestio) → Run workflow**，在 `rollback_tag` 中填入该标签并点击运行，将跳过构建并检查数据库兼容性。旧镜像未声明版本或目标版本过低会中止发布。

### 2. 数据库表结构变更提醒
数据库使用 `backend/ledger/migrations.py` 顺序升级。版本上升时暂停写入并强制备份，禁止直接降级。迁移失败或需恢复旧版本时，按 [部署手册](../DEPLOY.md) 在隔离库恢复并重新核对升级后写入的流水。异地备份也在该手册中配置。

## 版本发布与 Android 自动更新

服务器需有 Python 3 与可写的部署目录（`releases/` 目录权限为 `755`，以便非 root 的 `api` 容器只读读取清单与安装包）。确认 GitHub Actions 的部署令牌可创建 `v*` 标签，标签保护规则允许该工作流。测试门禁包含 JDK 17、SDK 37（`platforms;android-37.0`）与 Android 单元测试。部署用 SHA 镜像，五个镜像同时附加版本标签。内网健康检查通过且服务器清单更新成功后才推送 Git 标签，不提交到 main。若推标签失败，先核对已部署 SHA、`.last-release` 和清单并补齐对应标签，再发下一版，避免版本号复用。

### 日常版本与说明

- 推送 main 默认从最高正式 Git 标签递增补丁号。无标签默认 v1.0.1。Android 使用 major × 10000 + minor × 100 + patch，后两段逢 100 进位。
- 从 v1.0.x 升到 v1.1.0，可在 Actions 手动运行时将 `bump_type` 选为 `minor` 并留空 `rollback_tag`，也可在提交标题或正文写 `[bump:minor]`。大版本用 `major` 或 `[bump:major]`。手动非 patch 选择优先，否则检查上一标签至 HEAD 的全部提交，major 优先。首次只检查 HEAD。
- 替换根目录 `RELEASE_NOTES.md` 正文，每行写一项用户可见变化。未改动或仅有注释时使用提交标题。可在正文前按文件注释加入元信息。手动输入非空 `min_supported_version`（带 v）覆盖文件值，勾选 `force_update` 可开启强制升级。未勾选时沿用本次说明头。需要持续执行最低版本时，每次发布都要在本次说明或手动输入中指定。
- 在根目录用 `python deploy/release_meta.py plan` 检查发布计划。正式发版依据已提交的内容。

### 签名与分发

沿用已安装正式版的同一密钥，在仓库 Settings → Secrets and variables → Actions 添加 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`。可选 `ANDROID_DEFAULT_SERVER_URL` 填 HTTPS 站点根地址。不要提交密钥、Base64 或密码。PowerShell 可直接复制到剪贴板。

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path .\vestio.jks).Path)) | Set-Clipboard
```

Bash 配合已登录的 GitHub CLI 可直接写入 Secret。

```bash
base64 < vestio.jks | tr -d '\n' | gh secret set ANDROID_KEYSTORE_BASE64
```

签名配置缺项会告警，仅发布服务与说明。配置齐全时验签失败会阻止上线。签名包经 SCP 暂存后由服务器复核 SHA-256，原子替换安装包与清单；推送 `v*` 标签后同步创建 GitHub Release 并附带 `vestio-vX.Y.Z.apk` 与本次更新说明，方便首次装机与长期归档。备份时请包含 `releases/manifest.json`，历史永久保留，服务器侧保留最近五个有包的版本供客户端直连下载。Android 仅在远程登录时提示，暂无包时仅显示状态。首次安装可直接在 GitHub Releases 页面下载签名 APK，Debug 签名通常无法直接覆盖正式版。

回滚时填写 `rollback_tag`（优先使用历史 SHA 标签），跳过升版、打包、写清单与推 Git 标签。回滚只切换服务镜像，不撤回已分发的 Android 包，修复客户端需再发布更高版本。
