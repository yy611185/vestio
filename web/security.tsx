import { useState } from 'react'
import type { Client } from './api'
import { Form, Input, field } from './forms'
import { useResource } from './pages'
import { errorText } from './format'
import { AppIcon } from './icons'
import { Banner, Collapsible } from './motion-primitives'

interface Device { id: string; device: string; created_at: string; current: boolean }
interface Event { id: number; action: string; created_at: string; user_id: number; details: Record<string, string | number> }
interface Health { schema_version: number; services: Record<string, { ok: boolean; last_success: string | null }> }
const time = (s: string) => new Date(s).toLocaleString('zh-CN', { hour12: false })
const actions: Record<string, string> = {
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
    {data?.map(e => <div className="activity" key={e.id}>
      <strong>{actions[e.action] ?? e.action}</strong>
      {e.details.trade && ' · 交易 #' + e.details.trade}
      {e.details.account && ' · 账户 #' + e.details.account}
      {e.details.imported_trades && ' · ' + e.details.imported_trades + ' 笔'}
      <small>{time(e.created_at)} · 用户 #{e.user_id}</small>
    </div>)}
  </Collapsible>
}

export function Security({ group, client, path, signOut }: {
  group: number; client: Client; path: string; signOut: (s: string) => void
}) {
  const [version, refresh] = useState(0)
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)
  const sessions = useResource<Device[]>(client, group === 1 ? '/auth/sessions' : null, version)
  const health = useResource<Health>(client, group === 5 ? '/status' : null, version)

  async function remove(url: string, text: string, all = false) {
    if (busy || !window.confirm(text + '？')) return
    setBusy(true)
    try {
      await client.request(url, 'DELETE')
      if (all) return signOut('已注销所有设备，请重新登录。')
      setMessage('操作成功')
      refresh(v => v + 1)
    } catch (e) { setMessage(errorText(e)) }
    finally { setBusy(false) }
  }

  return <section className="security">
    <div className="actions">
      <button type="button" className="icon-btn" disabled={busy} onClick={() => refresh(v => v + 1)}>
        <AppIcon name="refresh" tier="sm" className={busy ? 'spin' : undefined} />
        <span>刷新状态</span>
      </button>
    </div>
    {message && <Banner tone="info" role="status">{message}</Banner>}
    {group === 1 && <><Collapsible title="修改密码">
      <Form label="修改密码并注销全部设备" onSave={async data => {
        const next = field(data, 'new')
        if (next !== field(data, 'repeat')) throw new Error('两次输入的新密码不一致')
        await client.request('/auth/password', 'POST', { current_password: field(data, 'old'), new_password: next })
        signOut('密码已更新，请使用新密码登录。')
      }}>
        <Input label="当前密码" type="password" name="old" required autoComplete="current-password" />
        <Input label="新密码（8–128 位，含小写字母和数字）" type="password" name="new" minLength={8} maxLength={128} required autoComplete="new-password" />
        <Input label="确认新密码" type="password" name="repeat" required autoComplete="new-password" />
      </Form>
    </Collapsible>
    <Collapsible title={`登录设备（${sessions.data?.length ?? '…'}）`}>
      {sessions.error}
      {sessions.data?.map(d => <div key={d.id} className="activity">
        <strong>{d.current ? '当前设备' : '其他会话'} · {time(d.created_at)}</strong><small>{d.device}</small>
        {!d.current && <button disabled={busy} onClick={() => remove('/auth/sessions/' + d.id, '注销此会话')}>注销此设备</button>}
      </div>)}
      <button className="danger" disabled={busy} onClick={() => remove('/auth/sessions', '注销全部设备（包括本机）', true)}>注销全部设备</button>
    </Collapsible>
    <Activity client={client} path="/auth" version={version} />
    </>}
    {path && group === 4 && <>
      <Activity client={client} path={path} version={version} />
    </>}
    {group === 5 && <Collapsible defaultOpen title="服务运行状态">
      {health.error || <small>数据库版本 {health.data?.schema_version} · 显示最近一次成功时间</small>}
      {Object.entries(health.data?.services ?? {}).map(([key, status]) => <div className="activity" key={key}>
        <strong>{services[key]} · {status.ok ? '正常' : status.last_success ? '已超时' : '未收到记录'}</strong>
        {status.last_success && <small>{time(status.last_success)}</small>}
      </div>)}
    </Collapsible>}
  </section>
}
