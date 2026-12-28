import { AnimatePresence } from 'motion/react'
import { useEffect, useState } from 'react'
import type { AppReleases, Client } from './api'
import { Form, Input, field } from './forms'
import { useResource } from './resources'
import { errorText, passwordChecks } from './format'
import { Banner, Collapsible, ConfirmDialog, SpinIcon } from './motion-primitives'

interface Device { id: string; device: string; created_at: string; current: boolean }
interface Event { id: number; action: string; created_at: string; user_id: number; details: Record<string, string | number> }
interface Health { schema_version: number; services: Record<string, { ok: boolean; last_success: string | null }> }
const time = (s: string) => {
  const value = new Date(s)
  return Number.isNaN(value.getTime()) ? '—' : value.toLocaleString('zh-CN', { hour12: false })
}
const actions: Record<string, string> = {
  'mcp.create': '创建 MCP 令牌', 'mcp.revoke': '撤销 MCP 令牌',
  'mcp.preview': '提交交易草稿', 'mcp.confirmed': '确认交易草稿', 'mcp.rejected': '拒绝交易草稿',
  'ledger.manage': '账本维护', 'account.manage': '账户维护', 'movement.create': '记录资金变动',
  'movement.delete': '撤销资金变动', 'check.create': '完成对账', 'export.funds': '导出资金与对账',
  login: '登录' , logout: '退出登录', 'logout.all': '注销全部设备', 'logout.device': '注销设备',
  'password.reset': '管理员重置密码', 'password.change': '修改密码', 'ledger.create': '创建账本',
  'account.create': '新增投资账户', 'account.edit': '编辑投资账户', 'product.create': '新增标的',
  'trade.create': '新增交易', 'trade.edit': '更正交易', 'trade.delete': '删除交易',
  'invite.create': '签发邀请', 'invite.cancel': '撤销邀请', 'grant.accept': '接受共享', 'grant.revoke': '取消共享',
  'import.commit': '导入流水', 'export.csv': '导出 CSV', 'export.xlsx': '导出 Excel',
}
const services: Record<string, string> = { market: '定时估值', backup: '本地备份', offsite: '加密异地备份', drill: '隔离恢复演练' }

function Activity({ client, path, version }: { client: Client; path: string; version: number }) {
  const { data, error } = useResource<Event[]>(client, path + '/events', version)
  return <Collapsible title={path === '/auth' ? '登录与安全记录' : '账本操作记录'}>
    <small>{error || '最近 100 条，按操作时间倒序排列'}</small>
    {!error && data && !data.length && <small>暂无操作记录</small>}
    {data?.map(e => <div className="activity" key={e.id}>
      <strong>{actions[e.action] ?? e.action}</strong>
      {e.details.trade && ' · 交易 #' + e.details.trade}
      {e.details.account && ' · 账户 #' + e.details.account}
      {e.details.imported_trades && ' · ' + e.details.imported_trades + ' 笔'}
      <small>{time(e.created_at)}</small>
    </div>)}
  </Collapsible>
}

export function Security({ group, client, path, signOut }: {
  group: number; client: Client; path: string; signOut: (s: string) => void
}) {
  const [version, refresh] = useState(0)
  const [message, setMessage] = useState('')
  const [messageTone, setMessageTone] = useState<'info' | 'error'>('info')
  const [busy, setBusy] = useState(false)
  const [newPass, setNewPass] = useState('')
  const [repeatPass, setRepeatPass] = useState('')
  const [confirmRemove, setConfirmRemove] = useState<{ url: string; title: string; body: string; label: string; all: boolean } | null>(null)
  const sessions = useResource<Device[]>(client, group === 1 ? '/auth/sessions' : null, version)
  const releases = useResource<AppReleases>(client, group === 5 ? '/app/releases' : null, version)
  const health = useResource<Health>(client, group === 5 ? '/status' : null, version)
  const checks = passwordChecks(newPass)
  const refreshing = Boolean(sessions.loading || releases.loading || health.loading)
  useEffect(() => { setMessage('') }, [group])

  async function executeRemove(target: { url: string; all: boolean }) {
    if (busy) return
    setBusy(true)
    try {
      await client.request(target.url, 'DELETE')
      if (target.all) return signOut('已注销所有设备，请重新登录。')
      setConfirmRemove(null)
      setMessageTone('info')
      setMessage('已注销该设备')
      refresh(v => v + 1)
    } catch (e) {
      setConfirmRemove(null)
      setMessageTone('error')
      setMessage(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  return <section className="security">
    {group !== 4 && <div className="actions">
      <button type="button" className="icon-btn" disabled={busy || refreshing} onClick={() => { setMessage(''); refresh(v => v + 1) }}>
        <SpinIcon trigger={version} spinning={refreshing} tier="sm" />
        <span>{refreshing ? '刷新中…' : '刷新状态'}</span>
      </button>
    </div>}
    <AnimatePresence initial={false}>
      {message && <Banner key="sec-msg" tone={messageTone} role={messageTone === 'error' ? 'alert' : 'status'} onDismiss={() => setMessage('')}>{message}</Banner>}
    </AnimatePresence>
    {group === 1 && <><Collapsible title="修改密码">
      <Form label="修改密码并注销全部设备" onSave={async data => {
        const next = field(data, 'new')
        if (next !== field(data, 'repeat')) throw new Error('两次输入的新密码不一致')
        await client.request('/auth/password', 'POST', { current_password: field(data, 'old'), new_password: next })
        signOut('密码已更新，请使用新密码登录。')
      }}>
        <Input label="当前密码" type="password" name="old" required autoComplete="current-password" />
        <Input label="新密码（8–128 位，含小写字母和数字）" type="password" name="new" minLength={8} maxLength={128} required
          value={newPass} onChange={e => setNewPass(e.target.value)} autoComplete="new-password" />
        <div className="password-rules" aria-live="polite">
          <span className={checks.length ? 'ok' : ''}>{checks.length ? '✓' : '·'} 至少 8 位</span>
          <span className={checks.lower ? 'ok' : ''}>{checks.lower ? '✓' : '·'} 含小写字母</span>
          <span className={checks.digit ? 'ok' : ''}>{checks.digit ? '✓' : '·'} 含数字</span>
        </div>
        <Input label="确认新密码" type="password" name="repeat" required value={repeatPass} onChange={e => setRepeatPass(e.target.value)} autoComplete="new-password" />
        {repeatPass && repeatPass.trim() !== newPass.trim() && <small className="error">两次输入的新密码不一致</small>}
      </Form>
    </Collapsible>
    <Collapsible title={`登录设备（${sessions.data?.length ?? '…'}）`}>
      {sessions.error && <small className="error" role="alert">{sessions.error}</small>}
      {sessions.data?.map(d => <div key={d.id} className="activity">
        <strong>{d.current ? '当前设备' : '其他会话'} · {time(d.created_at)}</strong><small>{d.device}</small>
        {!d.current && <button type="button" disabled={busy} onClick={() => setConfirmRemove({
          url: '/auth/sessions/' + d.id, title: '注销此设备？', body: '该设备将被强制退出登录，需要重新输入密码才能访问。', label: '确认注销', all: false,
        })}>注销此设备</button>}
      </div>)}
      <button type="button" className="danger-subtle" disabled={busy} onClick={() => setConfirmRemove({
        url: '/auth/sessions', title: '注销全部设备（包括本机）？', body: '所有已登录的网页和手机端都会立即退出，本机也需要重新登录。', label: '确认全部注销', all: true,
      })}>注销全部设备</button>
    </Collapsible>
    <Activity client={client} path="/auth" version={version} />
    </>}
    {path && group === 4 && <>
      <Activity client={client} path={path} version={version} />
    </>}
    {group === 5 && <Collapsible defaultOpen title="服务运行状态">
      {health.error ? <small className="error" role="alert">{health.error}</small> : <small>{health.data ? `数据库版本 ${health.data.schema_version} · ` : ''}显示定时估值、备份与恢复演练的最近成功时间</small>}
      {Object.entries(health.data?.services ?? {}).map(([key, status]) => <div className="activity" key={key}>
        <strong>{services[key]} · {status.ok ? '正常' : status.last_success ? '已超时' : '未收到记录'}</strong>
        {status.last_success && <small>{time(status.last_success)}</small>}
      </div>)}
    </Collapsible>}
    {group === 5 && <Collapsible title="版本与更新记录">
      <strong>当前 Web 版本 {import.meta.env.VITE_APP_VERSION || 'dev'}</strong>
      {releases.error ? <small className="error" role="alert">{releases.error}</small> : (releases.data ? <>
        <small>服务端 {releases.data.server_version} · 云端最新版本 {releases.data.latest?.version ?? '暂无发布'}</small>
        {releases.data.history.map(item => <div className="activity" key={item.version}>
          <strong>{item.version} · {time(item.released_at)}</strong>
          <small style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{item.notes}</small>
        </div>)}
      </> : <small>正在读取更新记录…</small>)}
    </Collapsible>}
    <ConfirmDialog
      open={Boolean(confirmRemove)}
      title={confirmRemove?.title ?? ''}
      message={confirmRemove?.body}
      confirmLabel={confirmRemove?.label ?? '确认'}
      busy={busy}
      onCancel={() => setConfirmRemove(null)}
      onConfirm={() => { if (confirmRemove) void executeRemove(confirmRemove) }}
    />
  </section>
}
