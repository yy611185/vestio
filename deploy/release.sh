#!/usr/bin/env bash
set -euo pipefail

# 维序 Vestio 生产环境安全发布脚本（配合 GHCR 预构建镜像使用）
# 必需环境变量：
#   IMAGE_PREFIX   例如 ghcr.io/your-user/vestio（全小写）
#   IMAGE_TAG      例如 sha-a1b2c3d4e5f6 或 latest
# 可选环境变量：
#   GHCR_USERNAME  拉取私有 GHCR 镜像时的用户名
#   GHCR_TOKEN     或通过 --ghcr-token-stdin 从标准输入传入（推荐，避免泄露到进程参数）
#   SKIP_BACKUP    设为 1 时跳过升级前备份（默认 0，强烈建议保持默认）

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${APP_DIR}"

READ_TOKEN_STDIN=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --ghcr-token-stdin)
      READ_TOKEN_STDIN=1
      shift
      ;;
    *)
      echo "未知参数: $1" >&2
      exit 2
      ;;
  esac
done

if [[ "${READ_TOKEN_STDIN}" -eq 1 ]]; then
  IFS= read -r GHCR_TOKEN || true
fi

: "${IMAGE_PREFIX:?请设置 IMAGE_PREFIX（例如 ghcr.io/owner/repo）}"
IMAGE_TAG="${IMAGE_TAG:-latest}"
SKIP_BACKUP="${SKIP_BACKUP:-0}"

export IMAGE_PREFIX IMAGE_TAG
PUBLISH_VERSION="${APP_VERSION:-}"
mkdir -p "$APP_DIR/releases"
chmod 755 "$APP_DIR/releases"
if [[ -n "$PUBLISH_VERSION" ]]; then
  command -v python3 >/dev/null
fi

if [[ ! -f ".env" ]]; then
  echo "错误：未在 ${APP_DIR} 找到 .env，请先参照 DEPLOY.md 完成首次初始化配置。" >&2
  exit 1
fi

if [[ ! -f "docker-compose.yml" || ! -f "docker-compose.prod.yml" ]]; then
  echo "错误：缺少 docker-compose.yml 或 docker-compose.prod.yml。" >&2
  exit 1
fi

if [[ ! -d "backups" ]]; then
  echo "错误：缺少 ${APP_DIR}/backups 目录。请先执行: sudo install -d -m 0700 -o 70 -g 70 ${APP_DIR}/backups" >&2
  exit 1
fi

COMPOSE=(docker compose -f docker-compose.yml -f docker-compose.prod.yml)
if grep -Eq '^OFFSITE_ENABLED=1[[:space:]]*$' .env; then
  COMPOSE+=(-f docker-compose.offsite.yml)
fi

cleanup() {
  if [[ -n "${TEMP_DOCKER_CONFIG:-}" ]]; then
    rm -f -- "${TEMP_DOCKER_CONFIG}/config.json"
    rmdir -- "${TEMP_DOCKER_CONFIG}" 2>/dev/null || true
  fi
  if [[ "${RESTORE_WRITERS_ON_ERROR:-0}" -eq 1 && ${#STOPPED_WRITERS[@]} -gt 0 ]]; then
    echo "警告：迁移前步骤失败，正在尝试恢复原运行中的服务 (${STOPPED_WRITERS[*]})..." >&2
    if ! "${COMPOSE[@]}" start "${STOPPED_WRITERS[@]}"; then
      echo "错误：自动恢复服务失败，请手工检查 ${STOPPED_WRITERS[*]} 状态。" >&2
    fi
  fi
}
STOPPED_WRITERS=()
trap cleanup EXIT

echo "[1/7] 校验 Compose 配置..."
"${COMPOSE[@]}" config --quiet

if [[ -n "${GHCR_TOKEN:-}" ]]; then
  : "${GHCR_USERNAME:?使用 GHCR_TOKEN 时必须同时提供 GHCR_USERNAME}"
  echo "[2/7] 登录 GHCR..."
  TEMP_DOCKER_CONFIG="$(mktemp -d)"
  chmod 700 "${TEMP_DOCKER_CONFIG}"
  export DOCKER_CONFIG="${TEMP_DOCKER_CONFIG}"
  printf '%s\n' "${GHCR_TOKEN}" | docker login ghcr.io -u "${GHCR_USERNAME}" --password-stdin >/dev/null
  unset GHCR_TOKEN
else
  echo "[2/7] 未传入 GHCR_TOKEN，将复用本机 Docker 凭据..."
fi

echo "[3/7] 拉取预构建镜像 (${IMAGE_PREFIX}-*:${IMAGE_TAG})..."
"${COMPOSE[@]}" pull init api mcp market backup web caddy

# Recover the baked-in version for a rollback, without publishing a new manifest.
if [[ -z "$PUBLISH_VERSION" ]]; then
  APP_VERSION="$(docker image inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "${IMAGE_PREFIX}-backend:${IMAGE_TAG}" | sed -n 's/^APP_VERSION=//p')"
  export APP_VERSION="${APP_VERSION:-$IMAGE_TAG}"
fi

echo "[4/7] 确保 PostgreSQL 就绪..."
"${COMPOSE[@]}" up -d --no-build --wait --wait-timeout 120 db

# Resolve effective business & backup connection targets strictly (reject ambiguous libpq overrides).
APP_TARGET="$("${COMPOSE[@]}" run --rm -T --no-deps --entrypoint python init -c '
import os, re
from urllib.parse import urlparse
if any(os.environ.get(k) for k in ("PGHOSTADDR", "PGSERVICE", "PGDATABASE")):
    raise SystemExit("UNSUPPORTED_APP_ENV")
url = os.environ.get("DATABASE_URL")
if url is not None:
    if not url or any(ch.isspace() for ch in url):
        raise SystemExit("INVALID_APP_URL")
    p = urlparse(url)
    if p.query or p.fragment or p.scheme not in ("postgresql", "postgres", "postgresql+psycopg"):
        raise SystemExit("UNSUPPORTED_APP_URL")
    host = p.hostname or ""
    port = str(p.port if p.port is not None else os.environ.get("PGPORT", "5432"))
    db = p.path.removeprefix("/")
else:
    host = os.environ.get("POSTGRES_HOST", "")
    port = os.environ.get("PGPORT", "5432")
    db = os.environ.get("POSTGRES_DB", "")
    if os.environ.get("POSTGRES_PORT", "5432") != "5432":
        raise SystemExit("UNSUPPORTED_APP_PORT")
if host != "db" or port != "5432":
    raise SystemExit("UNSUPPORTED_APP_TARGET")
if not re.fullmatch(r"[A-Za-z0-9_]+", db):
    raise SystemExit("INVALID_APP_DB")
print(f"{host}|{port}|{db}")
' | tr -d '\r\n')"
BACKUP_TARGET="$("${COMPOSE[@]}" run --rm -T --no-deps --entrypoint python3 backup -c '
import os, re
from urllib.parse import urlparse
for forbidden in ("PGHOSTADDR", "PGSERVICE", "PGDATABASE"):
    if os.environ.get(forbidden):
        raise SystemExit("UNSUPPORTED_BACKUP_ENV")
dsn = os.environ.get("POSTGRES_BACKUP_DSN", "")
host = os.environ.get("PGHOST", "")
port = os.environ.get("PGPORT", "5432")
db = ""
if re.fullmatch(r"[A-Za-z0-9_]+", dsn):
    db = dsn
elif dsn.startswith(("postgresql://", "postgres://")):
    if any(ch.isspace() for ch in dsn):
        raise SystemExit("INVALID_BACKUP_URI")
    p = urlparse(dsn)
    if p.query or p.fragment or p.scheme not in ("postgresql", "postgres"):
        raise SystemExit("UNSUPPORTED_BACKUP_URI")
    host = p.hostname or host
    port = str(p.port if p.port is not None else port)
    db = p.path.removeprefix("/")
elif "=" in dsn:
    allowed = {"host", "port", "dbname", "user", "password", "sslmode"}
    kv = {}
    # Only accept simple libpq assignments. Shell quoting has different semantics.
    if any(ch in dsn for ch in (chr(39), chr(34), chr(92))):
        raise SystemExit("UNSUPPORTED_BACKUP_QUOTING")
    for tok in dsn.split():
        if "=" not in tok:
            raise SystemExit("UNSUPPORTED_BACKUP_KV")
        k, v = tok.split("=", 1)
        if k not in allowed or k in kv:
            raise SystemExit("UNSUPPORTED_BACKUP_KEY")
        kv[k] = v
    host = kv.get("host", host)
    port = kv.get("port", port)
    db = kv.get("dbname", "")
else:
    raise SystemExit("UNSUPPORTED_BACKUP_DSN")
if host != "db" or port != "5432":
    raise SystemExit("UNSUPPORTED_BACKUP_TARGET")
if not re.fullmatch(r"[A-Za-z0-9_]+", db):
    raise SystemExit("INVALID_BACKUP_DB")
print(f"{host}|{port}|{db}")
' | tr -d '\r\n')"
IFS='|' read -r APP_HOST APP_PORT APP_DB <<< "${APP_TARGET}"
IFS='|' read -r BACKUP_HOST BACKUP_PORT BACKUP_DB <<< "${BACKUP_TARGET}"
if [[ "${APP_HOST}" != "db" || "${APP_PORT}" != "5432" || -z "${APP_DB}" || ! "${APP_DB}" =~ ^[A-Za-z0-9_]+$ ]]; then
  echo "错误：业务数据库连接目标不受本脚本支持或库名非法，请核对 Compose 配置后重试。" >&2
  exit 1
fi
if [[ "${BACKUP_HOST}" != "${APP_HOST}" || "${BACKUP_PORT}" != "${APP_PORT}" || "${BACKUP_DB}" != "${APP_DB}" ]]; then
  echo "错误：backup 目标实例或库名与业务数据库不一致，已停止发布。" >&2
  exit 1
fi

# A pre-migration image must not be started against a newer schema.
HAS_VERSION="$("${COMPOSE[@]}" exec -T db psql -v ON_ERROR_STOP=1 -U ledger -d "${APP_DB}" -tAc "SELECT to_regclass('public.schema_versions') IS NOT NULL")"
DB_VERSION=0
if [[ "$HAS_VERSION" == "t" ]]; then
  DB_VERSION="$("${COMPOSE[@]}" exec -T db psql -v ON_ERROR_STOP=1 -U ledger -d "${APP_DB}" -tAc "SELECT coalesce(max(version),0) FROM schema_versions")"
fi
TARGET_VERSION="$("${COMPOSE[@]}" run --rm -T --no-deps --entrypoint python init -c 'from ledger.migrations import CURRENT; print(CURRENT)')"
if [[ ! "$TARGET_VERSION" =~ ^[0-9]+$ || ! "$DB_VERSION" =~ ^[0-9]+$ ]] || (( TARGET_VERSION < DB_VERSION )); then
  echo "目标镜像与数据库版本不兼容，已停止发布。" >&2
  exit 1
fi
HAS_TRADES="$("${COMPOSE[@]}" exec -T db psql -v ON_ERROR_STOP=1 -U ledger -d "${APP_DB}" -tAc "SELECT COALESCE(to_regclass('public.trades')::text, '')" | tr -d '[:space:]')"
LEGACY_STOCK=f
# Old workers cannot replay us_stock. Quiesce them before changing existing rows.
HAS_PRODUCTS="$("${COMPOSE[@]}" exec -T db psql -v ON_ERROR_STOP=1 -U ledger -d "${APP_DB}" -tAc "SELECT to_regclass('public.products') IS NOT NULL")"
if [[ "${HAS_PRODUCTS}" == "t" ]]; then
  LEGACY_STOCK="$("${COMPOSE[@]}" exec -T db psql -v ON_ERROR_STOP=1 -U ledger -d "${APP_DB}" -tAc "SELECT EXISTS (SELECT 1 FROM public.products WHERE kind = 'stock')")"
fi
RESTORE_WRITERS_ON_ERROR=0
if [[ "$LEGACY_STOCK" == "t" ]] || { [[ -n "$HAS_TRADES" ]] && (( TARGET_VERSION > DB_VERSION )); }; then
  echo "迁移前暂停写入并强制备份"
  RUNNING_OUTPUT="$("${COMPOSE[@]}" ps --status running --services)"
  STOPPED_WRITERS=()
  for svc in api market; do
    if printf '%s\n' "${RUNNING_OUTPUT}" | grep -Fxq "$svc"; then
      STOPPED_WRITERS+=("$svc")
    fi
  done
  RESTORE_WRITERS_ON_ERROR=1
  "${COMPOSE[@]}" stop api market
  SKIP_BACKUP=0
fi

if [[ "${SKIP_BACKUP}" != "1" ]]; then
  if [[ -n "${HAS_TRADES}" ]]; then
    echo "[5/7] 检测到现有业务表，执行升级前数据库备份..."
    "${COMPOSE[@]}" run --rm --no-deps backup backup --out-dir /backups --keep-days 0
  else
    echo "[5/7] 检测到首次空库，跳过升级前备份..."
  fi
else
  echo "[5/7] 已按 SKIP_BACKUP=1 跳过升级前备份..."
fi

echo "[6/7] 执行初始化任务并更新服务..."
RESTORE_WRITERS_ON_ERROR=0
"${COMPOSE[@]}" run --rm --no-deps init
"${COMPOSE[@]}" up -d --no-build --no-deps --wait --wait-timeout 120 api mcp
"${COMPOSE[@]}" up -d --no-build --no-deps --wait --wait-timeout 120 web
"${COMPOSE[@]}" up -d --no-build --no-deps --wait --wait-timeout 120 caddy
"${COMPOSE[@]}" up -d --no-build --no-deps market backup

echo "[7/7] 核验服务健康状态..."
HEALTH_BODY="$("${COMPOSE[@]}" exec -T web wget -qO- http://127.0.0.1:8080/api/v1/health)"
if [[ "${HEALTH_BODY}" != *'"ok"'* ]]; then
  echo "错误：内部健康检查异常，返回内容: ${HEALTH_BODY}" >&2
  "${COMPOSE[@]}" logs --tail=60 init api web
  exit 1
fi
echo "内部健康检查通过: ${HEALTH_BODY}"

DOMAIN_VALUE="$(grep -E '^DOMAIN=' .env | tail -n 1 | cut -d '=' -f 2- | tr -d '\r"'\'' ' || true)"
if [[ -n "${DOMAIN_VALUE}" ]]; then
  if EXT_HEALTH="$(curl -fsS --max-time 15 "https://${DOMAIN_VALUE}/api/v1/health" 2>/dev/null)" && [[ "$EXT_HEALTH" == *'"ok"'* ]]; then
    echo "公网 HTTPS 健康检查通过 (https://${DOMAIN_VALUE}/api/v1/health): ${EXT_HEALTH}"
  else
    echo "提示：公网 HTTPS 检查暂未返回（若为首次部署、Caddy 仍在申请证书或主机未开启公网回环，请稍后手动复核）。"
  fi
fi

if [[ -n "$PUBLISH_VERSION" ]]; then
  python3 deploy/release_meta.py publish
fi

cat > .last-release <<EOF
IMAGE_PREFIX=${IMAGE_PREFIX}
IMAGE_TAG=${IMAGE_TAG}
APP_VERSION=${APP_VERSION:-$IMAGE_TAG}
DEPLOYED_AT=$(date -u +"%Y-%m-%dT%H:%M:%SZ")
EOF

"${COMPOSE[@]}" ps
echo "发布完成：${IMAGE_TAG}"
