import { useState, type FormEvent } from 'react'
import type { Client, Ledger } from './api'
import { errorText } from './format'
import { AppIcon } from './icons'
import { Collapsible, ConfirmDialog } from './motion-primitives'
import { useResource } from './resources'
import './mcp.css'

interface Grant {
  id: number; name: string; ledger_ids: number[]; scopes: string[]
  created_at: string; expires_at: string; last_used_at: string | null; revoked_at: string | null
}
interface AccessLog {
  id: number; token_id: number; name: string; tool: string; created_at: string; status: number
}
interface Props { client: Client; ledgers: Ledger[]; names: Record<number, string> }

const permissions: Record<string, string> = {
  'portfolio:read': '持仓与估值', 'analysis:read': '收益分析',
  'trades:read': '交易流水', 'family:read': '家庭汇总',
}
const time = (s: string) => new Date(s).toLocaleString('zh-CN', { dateStyle: 'short', timeStyle: 'short', hour12: false })
const endpoint = location.origin + '/mcp'
const yaml = [
  'mcp_servers:', '  vestio:', '    url: "' + endpoint + '"',
  '    headers:', '      Authorization: "Bearer ${VESTIO_MCP_TOKEN}"',
].join('\n')
const muse = `请根据 ${location.origin}/vestio-muse.json 的 OpenAPI 定义创建 Vestio 只读连接器。通过安全凭据输入框向我索取令牌，使用 HTTP Bearer 认证。仅查询我指定的账本，保留币种、估值日期和缺失值。`

function Copy({ value, label }: { value: string; label: string }) {
  const [status, setStatus] = useState('')
  async function copy() {
    try {
      await navigator.clipboard.writeText(value)
      setStatus('已复制')
    } catch { setStatus('请手动复制') }
  }
  return <button className="icon-btn" type="button" onClick={copy} onBlur={() => setStatus('')} aria-live="polite">
    <AppIcon name={status === '已复制' ? 'check' : 'copy'} tier="xs" /> {status || label}
  </button>
}

function ConnectionGuide() {
  return <>
    <div className="split"><code>{endpoint}</code><Copy value={endpoint} label="复制 MCP 地址" /></div>
    <Collapsible title="Hermes 配置">
      <small>将令牌保存到 Hermes 的环境变量 VESTIO_MCP_TOKEN，在 config.yaml 中合并以下配置并重启 Hermes。</small>
      <pre>{yaml}</pre>
      <Copy value={yaml} label="复制 YAML" />
    </Collapsible>
    <Collapsible title="Meta Muse 与其他客户端">
      <small>如果 Muse 提供自定义 API 连接器，可尝试发送以下指令。仅在安全凭据栏输入令牌，请勿粘贴到对话中。</small>
      <pre>{muse}</pre>
      <Copy value={muse} label="复制 Muse 指令" />
      <small>支持远程 MCP 的客户端可使用上方地址，选择 Streamable HTTP 和 Bearer 认证。直接调用 REST 时使用以下地址和请求头。</small>
      <pre>{'POST ' + location.origin + '/api/v1/mcp/query/{tool}\nAuthorization: Bearer <令牌>'}</pre>
    </Collapsible>
  </>
}

export function McpSettings({ client, ledgers, names }: Props) {
  const [version, setVersion] = useState(0)
  const grants = useResource<Grant[]>(client, '/mcp/tokens', version)
  const logs = useResource<AccessLog[]>(client, '/mcp/logs', version)
  const [creating, setCreating] = useState(false)
  const [secret, setSecret] = useState<{ token: string; grant: Grant }>()
  const [revoke, setRevoke] = useState<Grant>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [scopes, setScopes] = useState<string[]>([])
  const canAggregate = (values: string[]) => values.includes('portfolio:read') || values.includes('analysis:read')
  function toggle(scope: string) {
    const next = scopes.includes(scope) ? scopes.filter(s => s !== scope) : [...scopes, scope]
    setScopes(canAggregate(next) ? next : next.filter(s => s !== 'family:read'))
  }
  const refresh = () => setVersion(v => v + 1)
  async function create(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const data = new FormData(event.currentTarget)
    const ledger_ids = data.getAll('ledger').map(Number)
    if (!ledger_ids.length) { setError('请至少选择一个账本'); return }
    setBusy(true)
    setError('')
    try {
      const result = await client.request<{ token: string; grant: Grant }>('/mcp/tokens', 'POST', {
        name: String(data.get('name')).trim(), ledger_ids, scopes, expires_days: Number(data.get('days')),
      })
      setSecret(result)
      setCreating(false)
    } catch (e) { setError(errorText(e)) }
    finally { setBusy(false); refresh() }
  }
  async function remove() {
    if (!revoke || busy) return
    setBusy(true)
    setError('')
    try {
      await client.request('/mcp/tokens/' + revoke.id, 'DELETE')
      if (secret?.grant.id === revoke.id) setSecret(undefined)
    } catch (e) { setError(errorText(e)) }
    finally { setRevoke(undefined); setBusy(false); refresh() }
  }
  return <section className="mcp-settings">
    <div className="split">
      <div><h3>只读令牌</h3><small>为每个客户端单独创建令牌，按需开放账本和数据。</small></div>
      {!creating && !secret && <button className="primary icon-btn" disabled={busy || !ledgers.length} onClick={() => {
        setError(''); setScopes(['portfolio:read']); setCreating(true)
      }}><AppIcon name="plus" tier="sm" /> 创建令牌</button>}
    </div>
    {creating && <form onSubmit={create}>
      <fieldset disabled={busy}>
        <div className="mcp-fields">
          <label>令牌名称<input name="name" placeholder="例如 Hermes" required pattern=".*\S.*" maxLength={80} autoComplete="off" /></label>
          <label>有效天数（1–365）<input name="days" type="number" min={1} max={365} defaultValue={30} required /></label>
        </div>
        <strong>允许访问的账本</strong>
        <div className="mcp-checks">{ledgers.map(l => <label key={l.id}>
          <input type="checkbox" name="ledger" value={l.id} />{names[l.id]}{l.role === 'viewer' && '（共享）'}
        </label>)}</div>
        <strong>读取权限</strong>
        <div className="mcp-checks">{Object.entries(permissions).map(([scope, label]) => <label key={scope}>
          <input type="checkbox" checked={scopes.includes(scope)} onChange={() => toggle(scope)}
            disabled={scope === 'family:read' && !canAggregate(scopes)} />{label}
        </label>)}</div>
        <small>所有令牌都能列出所选账本及其账户。家庭汇总仅包含所选账本，需同时授权持仓或分析。</small>
        <div className="actions">
          <button className="primary" disabled={!scopes.length}>{busy ? '创建中…' : '生成只读令牌'}</button>
          <button type="button" onClick={() => { setCreating(false); setError('') }}>取消</button>
        </div>
      </fieldset>
    </form>}
    {error && <div role="alert">{error}</div>}
    {secret && <div className="mcp-secret">
      <strong>「{secret.grant.name}」令牌仅显示一次</strong>
      <small>请立即保存。离开此页或关闭后无法再次查看。</small>
      <code>{secret.token}</code>
      <div className="actions"><Copy value={secret.token} label="复制令牌" />
        <button className="primary" onClick={() => setSecret(undefined)}>已保存，关闭</button></div>
    </div>}
    <a href="/mcp-guide.html" target="_blank" rel="noopener">查看 Hermes 和 Muse 接入教程 ↗</a>
    <ConnectionGuide />
    <div className="split"><h3>授权列表</h3><button className="link icon-btn" disabled={busy || grants.loading || logs.loading}
      onClick={refresh}><AppIcon name="refresh" tier="xs" /> 刷新列表和记录</button></div>
    {grants.error && <small role="alert">{grants.error}</small>}
    {grants.data?.length === 0 && <small>尚未创建令牌</small>}
    {grants.data?.map(g => {
      const state = g.revoked_at ? '已撤销' : Date.parse(g.expires_at) <= Date.now() ? '已过期' : '有效'
      return <article key={g.id}>
        <div className="split"><div className="actions"><strong>{g.name}</strong>
          <span className="badge" data-active={state === '有效'}>{state}</span></div>
          {state === '有效' && <button className="danger-subtle" disabled={busy || grants.loading}
            onClick={() => setRevoke(g)}>撤销</button>}</div>
        <div>{g.ledger_ids.map(id => names[id] ?? '账本 #' + id).join('、')} · {g.scopes.map(s => permissions[s] ?? s).join('、')}</div>
        <small>{g.revoked_at ? time(g.revoked_at) + ' 撤销' : time(g.expires_at) + ' 到期'} · {g.last_used_at ? '最近使用 ' + time(g.last_used_at) : '从未使用'}</small>
      </article>
    })}
    <Collapsible title="最近访问记录（最多 100 条）">
      {logs.error && <small role="alert">{logs.error}</small>}
      {logs.data?.length === 0 && <small>暂无访问记录</small>}
      {logs.data?.map(log => <div key={log.id} className="split activity">
        <span>{log.name} · <code>{log.tool}</code></span>
        <small>{time(log.created_at)} · HTTP {log.status}</small>
      </div>)}
    </Collapsible>
    <ConfirmDialog open={!!revoke} title="撤销只读令牌？" message={`使用「${revoke?.name}」的客户端将立即失去访问权限。`}
      confirmLabel="撤销" busy={busy} onCancel={() => setRevoke(undefined)} onConfirm={remove} />
  </section>
}
