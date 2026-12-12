import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useRef, useState, type ReactNode } from 'react'
import { ledgerPath, query, type Account, type Auth, type Client, type Grant, type Invite, type Ledger, type Portfolio, type Product, type Trade, type TradeKind } from './api'
import { AccountSelect, field, Form, Input } from './forms'
import { errorText, money, numberText, sign, sourceLabel, tradeLabels } from './format'
import { useTrades } from './use-trades'
import { AssetTag, Metrics, Pnl, priceDigits, Status } from './portfolio'
import { BrandMark } from './icons'
import { Banner, Collapsible, EASE_QUINT, Segmented, SPRING_LAYOUT } from './motion-primitives'

export function useResource<T>(client: Client, path: string | null, version = 0): { data?: T; error?: string } {
  const [state, setState] = useState<{ path: string; version: number; data?: T; error?: string }>()
  const current = state?.path === path && state.version === version ? state : undefined
  useEffect(() => {
    if (path === null) return
    const controller = new AbortController()
    client.request<T>(path, 'GET', undefined, controller.signal).then(data => {
      if (!controller.signal.aborted) setState({ path, version, data })
    }).catch(error => {
      if (!controller.signal.aborted) setState({ path, version, error: errorText(error) })
    })
    return () => controller.abort()
  }, [client, path, version])
  return current ?? {}
}

export function Authentication({ client, onAuth, notice }: { client: Client; onAuth: (auth: Auth) => void; notice: string }) {
  const [register, setRegister] = useState(false)
  return (
    <main className="auth">
      <motion.section
        className="panel auth-card"
        initial={{ opacity: 0, y: 10 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.24, ease: EASE_QUINT }}
      >
        <BrandMark />
        <h1>维序 Vestio</h1><p className="muted">个人投资与资产管理平台</p>
        {notice && <Banner tone="info" role="status">{notice}</Banner>}
        <Segmented
          value={register}
          onChange={setRegister}
          options={[
            { value: false, label: '登录' },
            { value: true, label: '使用邀请码注册' },
          ]}
        />
        <motion.div
          key={String(register)}
          initial={{ opacity: 0, y: 4 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.16, ease: EASE_QUINT }}
        >
          <Form label={register ? '注册并登录' : '登录'} onSave={async data => {
            const credentials = { username: field(data, 'username'), password: String(data.get('password')) }
            onAuth(await client.request<Auth>('/auth/' + (register ? 'register' : 'login'), 'POST',
              register ? { ...credentials, invite: field(data, 'invite') } : credentials))
          }}>
            <Input name="username" label="用户名" required autoComplete="username" maxLength={100} />
            <Input name="password" label="密码" required type="password" minLength={8} maxLength={128} autoComplete={register ? 'new-password' : 'current-password'} />
            {register && <p>密码至少 8 位，需包含小写字母和数字。</p>}
            {register && <Input name="invite" label="邀请码" required autoComplete="off" maxLength={120} />}
          </Form>
        </motion.div>
        <Collapsible title="首次部署如何注册">
          <p>请管理员在部署根目录使用与 API 服务相同的数据库配置，运行以下命令签发首个邀请码。</p>
          <code>docker compose run --rm init python -m ledger.worker invite</code>
          <p>复制命令输出的邀请码，切换到「使用邀请码注册」。</p>
        </Collapsible>
      </motion.section>
    </main>
  )
}

function DateFilters({ start, end, onStart, onEnd }: { start: string; end: string; onStart: (s: string) => void; onEnd: (s: string) => void }) {
  return <><Input type="date" name="start" label="起始日期" value={start} onChange={e => onStart(e.target.value)} />
    <Input type="date" name="end" label="结束日期" value={end} onChange={e => onEnd(e.target.value)} /></>
}
function tradeTone(kind: TradeKind) {
  if (kind === 'sell' || kind === 'split') return 'badge warn'
  if (kind === 'dividend' || kind === 'reinvest') return 'badge info'
  return 'badge'
}
function TradeCard({ trade: t, account: a, product: p, owner, hidden, open, edit, remove }: {
  trade: Trade; account?: Account; product?: Product; owner: boolean; hidden: boolean
  open: (id: number) => void; edit: (trade: Trade) => void; remove: (trade: Trade) => void
}) {
  const [expanded, setExpanded] = useState(false)
  const note = t.note?.trim() ?? ''
  const longNote = note.length > 36
  const digits = p ? priceDigits(p.kind) : t.currency === 'HKD' ? 3 : t.currency === 'USD' ? 2 : 4
  const realizedDir = hidden ? 0 : sign(t.realized_cny)
  const headline = t.kind === 'sell'
    ? <span className={'return' + (realizedDir > 0 ? ' gain' : realizedDir < 0 ? ' loss' : '')}><small>人民币已实现盈亏</small>{money(t.realized_cny, hidden, 'CNY', true)}</span>
    : t.kind === 'split'
      ? <span className="badge">拆股 {numberText(t.ratio, hidden)}×</span>
      : t.kind === 'money_update'
        ? <strong className="trade-headline">{money(t.balance, hidden, t.currency)}</strong>
        : <strong className="trade-headline">{t.cash_cny != null ? money(t.cash_cny, hidden) : money(t.cash ?? t.amount, hidden, t.currency)}</strong>
  const metrics: [string, ReactNode][] = t.kind === 'split'
    ? [['拆股比例', numberText(t.ratio, hidden) + ' 倍'], ['币种', t.currency], ['业务日期', t.date]]
    : t.kind === 'money_update'
      ? [['平台余额', money(t.balance, hidden, t.currency)],
         [t.income_mode === 'incremental' ? '新增收益' : '累计收益', money(t.income, hidden, t.currency)],
         ['收益折算', money(t.cash_cny, hidden)]]
      : [
          [t.kind === 'reinvest' ? '净再投金额' : '原币发生额', <>{money(t.cash ?? t.amount, hidden, t.currency)}
            {t.quantity != null && <small>{numberText(t.quantity, hidden)} 份{t.price != null ? ' · ' + money(t.price, hidden, t.currency, false, digits) : ''}</small>}</>],
          ['人民币折算', money(t.cash_cny, hidden)],
          ['费用 / 税费', <>{money(t.fee, hidden, t.currency)}
            {t.currency !== 'CNY' && <small>{t.currency}/CNY {numberText(t.fx_rate, hidden, 4)}</small>}</>],
        ]
  const showFx = t.currency !== 'CNY' && t.kind !== 'split' && t.kind !== 'money_update'
  return (
    <motion.article
      layout="position"
      className="panel trade-card"
      initial={{ opacity: 0, scale: 0.985 }}
      animate={{ opacity: 1, scale: 1 }}
      exit={{ opacity: 0, scale: 0.97 }}
      transition={SPRING_LAYOUT}
    >
      <div className="split trade-header">
        <div>
          <div className="trade-title">
            <span className={tradeTone(t.kind)}>{tradeLabels[t.kind]}</span>
            <button type="button" className="link asset-name" onClick={() => open(t.product_id)}>{p?.name ?? ('标的 #' + t.product_id)}</button>
          </div>
          <small className="security-meta">
            {p && <AssetTag kind={p.kind} />}
            {p?.code && <span>{p.code}</span>}
            <span>· {t.date} · {a ? `${a.platform} / ${a.name}` : `账户 ${t.account_id}`}</span>
          </small>
        </div>
        {headline}
      </div>
      <Metrics items={metrics} />
      {(showFx || note || owner) && <div className="trade-footer">
        <div className="trade-meta">
          {showFx && <div className="quote-line">
            <Status quote={t.business_fx} />
            <span>{t.currency}/CNY {numberText(t.fx_rate, hidden, 4)} · {sourceLabel(t.business_fx)} · {t.business_fx.business_date ?? '—'}</span>
          </div>}
          {note && <motion.div layout="position" className="trade-note-row">
            <p className={'trade-note' + (longNote && !expanded ? ' clamped' : '')} title={longNote && !expanded ? note : undefined}>{note}</p>
            {longNote && <button type="button" className="link note-toggle" aria-expanded={expanded} onClick={() => setExpanded(v => !v)}>{expanded ? '收起' : '展开'}</button>}
          </motion.div>}
        </div>
        {owner && <div className="actions trade-actions">
          <button type="button" onClick={() => edit(t)}>更正</button>
          <button type="button" className="danger" onClick={() => remove(t)}>删除</button>
        </div>}
      </div>}
    </motion.article>
  )
}

export function Trades({ report, open, initialClosed = false, client, ledgers, accounts, products, owner, hidden, version, edit, remove }: {
  report?: Portfolio; open: (id: number) => void; initialClosed?: boolean
  client: Client; ledgers: Ledger[]; accounts: Account[]; products: Product[]; owner: boolean; hidden: boolean; version: number
  edit: (trade: Trade) => void; remove: (trade: Trade) => void
}) {
  const [account, setAccount] = useState('')
  const [kind, setKind] = useState('')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')
  const [product, setProduct] = useState('')
  const [showClosed, setShowClosed] = useState(initialClosed)
  const [compact, setCompact] = useState(() => !window.matchMedia('(max-width: 767px)').matches && localStorage.getItem('wealth.historyLayout') === 'table')
  const selector = useRef<HTMLSelectElement>(null)
  const closed = report?.closed_positions ?? []
  const held = new Set(report?.positions.map(p => p.product_id))
  const sold = new Set(closed.map(p => p.product_id))
  const filters = query({ account_id: account, product_id: product, kind, start, end })
  const paths = ledgers.filter(l => !account || accounts.some(a => a.ledger_id === l.id && String(a.id) === account)).map(l => ledgerPath(l.id) + '/trades' + filters)
  const current = useTrades(client, paths, version)
  return <>
    <div className="split history-bar">
      <Segmented
        value={showClosed}
        onChange={setShowClosed}
        options={[
          { value: false, label: '全部交易记录' },
          { value: true, label: '已清仓标的 · ' + closed.length },
        ]}
      />
      {!showClosed && (
        <Segmented
          ariaLabel="交易历史布局"
          value={compact}
          onChange={value => {
            setCompact(value)
            if (!window.matchMedia('(max-width: 767px)').matches) localStorage.setItem('wealth.historyLayout', value ? 'table' : 'cards')
          }}
          options={[
            { value: false, label: 'Bento 卡片', icon: 'grid' },
            { value: true, label: '紧凑对账表', icon: 'table' },
          ]}
        />
      )}
    </div>
    {showClosed ? (
      <motion.div
        key="closed-bento"
        className="bento"
        initial={{ opacity: 0, y: 4 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.16, ease: EASE_QUINT }}
      >
        {!closed.length && <p className="panel empty">暂无已清仓标的</p>}
        {closed.map(p => <article key={p.product_id} className="panel holding">
          <div className="split"><h3>{p.name} · {p.code}</h3><span className="badge">已清仓</span></div>
          <small className="security-meta"><AssetTag kind={p.kind} />{p.accounts.map(a => a.platform + ' / ' + a.account_name).join('、')}</small>
          <Metrics items={[
            ['已实现盈亏', <Pnl value={p.realized_cny} hidden={hidden} />],
            ['累计净分红', money(p.dividends_cny, hidden)],
            ['总盈亏', <Pnl value={p.total_pnl_cny} hidden={hidden} />],
          ]} />
          <small>{p.trade_count} 笔 · 最后交易 {p.last_trade_date}</small>
          <div className="actions"><button onClick={() => {
            setProduct(String(p.product_id))
            setAccount('')
            setStart('')
            setEnd('')
            setKind('')
            setShowClosed(false)
            requestAnimationFrame(() => {
              selector.current?.focus({ preventScroll: true })
              selector.current?.scrollIntoView({ behavior: 'smooth', block: 'center' })
            })
          }}>筛选交易</button><button className="link" onClick={() => open(p.product_id)}>查看详情</button></div>
        </article>)}
      </motion.div>
    ) : <>
    <section className="panel filters history-filters">
      <AccountSelect accounts={accounts} all value={account} onChange={setAccount} />
      <label>标的<select ref={selector} value={product} onChange={e => setProduct(e.target.value)}>
        <option value="">全部标的</option>
        {products.map(p => <option key={p.id} value={p.id}>{p.name} · {p.code}{sold.has(p.id) && (held.has(p.id) ? '（部分账户已清仓）' : '（已清仓）')}</option>)}
      </select></label>
      {product && <button className="link" onClick={() => setProduct('')}>清除标的</button>}
      <DateFilters start={start} end={end} onStart={setStart} onEnd={setEnd} />
      <label>交易类型<select value={kind} onChange={e => setKind(e.target.value)}>
        <option value="">全部类型</option>{Object.entries(tradeLabels).map(([value, text]) => <option key={value} value={value}>{text}</option>)}
      </select></label>
    </section>
    {current?.error ? <Banner tone="error" role="alert">{current.error}</Banner> : !current?.rows ? <p role="status">正在加载流水…</p> :
      !current.rows.length ? <div className="panel empty">没有符合筛选条件的交易</div> : compact ?
      <motion.div
        key="trades-table"
        className="table-wrap panel"
        initial={{ opacity: 0, y: 4 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.16, ease: EASE_QUINT }}
      >
        <table><thead><tr>
          <th>业务日期</th><th>账户 / 标的</th><th>交易类型</th><th>原币金额 / 费用</th><th>业务日汇率</th><th>人民币折算</th><th>人民币已实现盈亏</th>{owner && <th>操作</th>}
        </tr></thead><tbody>{current.rows.map(t => {
          const a = accounts.find(item => item.id === t.account_id)
          const p = products.find(item => item.id === t.product_id)
          return <tr key={t.id}><td className="date-cell">{t.date}</td>
            <td>{a?.name ?? t.account_id} / {p?.name ?? t.product_id}<small>{p?.code} {t.note}</small></td>
            <td>{tradeLabels[t.kind]}{t.quantity != null && <small>{numberText(t.quantity, hidden)} 份</small>}
              {t.ratio != null && <small>拆股 {numberText(t.ratio, hidden)} 倍</small>}</td>
            <td>{t.currency} {money(t.kind === 'money_update' ? t.balance : t.cash ?? t.amount, hidden, t.currency)}
              <small>费用 {money(t.fee, hidden, t.currency)}</small>
              {t.kind === 'money_update' && <small>{t.income_mode === 'incremental' ? '新增收益' : '累计收益'} {money(t.income, hidden, t.currency)}</small>}</td>
            <td>{numberText(t.fx_rate, hidden, 4)}<small>{t.business_fx.business_date ?? '—'} · {sourceLabel(t.business_fx)}</small><Status quote={t.business_fx} /></td>
            <td>{money(t.cash_cny, hidden)}</td>
            <td>{t.kind === 'sell' ? <Pnl value={t.realized_cny} hidden={hidden} /> : '—'}</td>
            {owner && <td><div className="actions"><button onClick={() => edit(t)}>更正</button><button className="danger" onClick={() => remove(t)}>删除</button></div></td>}
          </tr>
        })}</tbody></table>
      </motion.div> :
      <div className="bento">
        <AnimatePresence mode="popLayout" initial={false}>
          {current.rows.map(t => (
            <TradeCard
              key={t.id}
              trade={t}
              account={accounts.find(item => item.id === t.account_id)}
              product={products.find(item => item.id === t.product_id)}
              owner={owner}
              hidden={hidden}
              open={open}
              edit={edit}
              remove={remove}
            />
          ))}
        </AnimatePresence>
      </div>}
    </>}
  </>
}

export function Family({ dataOnly, openImport, client, ledger, owner, accounts, shared, selectLedger, onRedeem }: {
  dataOnly: boolean; openImport: () => void; client: Client; ledger?: Ledger; owner: boolean; accounts: Account[]; shared: Ledger[]; selectLedger: (id: number) => void; onRedeem: (ledgerId: number) => void
}) {
  const [version, setVersion] = useState(0)
  const [invite, setInvite] = useState<Invite>()
  const [account, setAccount] = useState('')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')
  const [status, setStatus] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const path = ledger ? ledgerPath(ledger.id) : ''
  const invites = useResource<{id: string; expires: string}[]>(client, owner && !dataOnly ? path + '/invites' : null, version)
  const grants = useResource<Grant[]>(client, owner && !dataOnly ? path + '/grants' : null, version)
  async function action(work: () => Promise<void>) {
    if (busy) return
    setBusy(true)
    setStatus('')
    setError('')
    try { await work() } catch (failure) { setError(errorText(failure)) }
    finally { setBusy(false) }
  }
  return <>
    {!dataOnly && <><section className="panel"><h2>兑换家庭邀请码</h2>
      <Form label="兑换邀请码" onSave={async data => {
        const result = await client.request<{ ledger_id: number }>('/auth/redeem', 'POST', { invite: field(data, 'invite') })
        onRedeem(result.ledger_id)
      }}><Input name="invite" label="邀请码" required maxLength={120} autoComplete="off" /></Form>
    </section>
    <div className="bento">
    <section className="panel"><h2>我获授权的家人账本</h2>
      {shared.length ? <ul className="grant-list">{shared.map(item => <li key={item.id}>{item.name}
        <span className="badge info">只读 · 已计入家庭总览</span>
        <button onClick={() => selectLedger(item.id)}>切换查看</button>
      </li>)}</ul> : <p className="muted">兑换家人发来的邀请码后，账本会显示在这里。</p>}
    </section>
    {owner && <>
      <section className="panel"><div className="split"><h2>我授权给家人的账本</h2>
        <button className="primary" disabled={busy} onClick={() => void action(async () => {
          setInvite(await client.request<Invite>(path + '/invites', 'POST'))
          setVersion(v => v + 1)
        })}>生成邀请码</button></div>
        {invite && <Banner tone="info"><label>一次性邀请码<input value={invite.invite} readOnly onFocus={e => e.target.select()} /></label>
          <p>有效期至 {new Date(invite.expires).toLocaleString('zh-CN')}</p>
          <button disabled={busy} onClick={() => void action(async () => { await navigator.clipboard.writeText(invite.invite); setStatus('邀请码已复制') })}>复制邀请码</button>
        </Banner>}
        <Collapsible title={`未使用的邀请（${invites.data?.length ?? '…'}）`}>
          {invites.error || (invites.data?.length === 0 && '暂无有效邀请')}
          {invites.data?.map(item => <div key={item.id} className="activity split">
            <span>{new Date(item.expires).toLocaleString('zh-CN')} 到期</span>
            <button disabled={busy} onClick={() => {
              if (window.confirm('撤销这份邀请？')) void action(async () => {
                await client.request(path + '/invites/' + item.id, 'DELETE')
                setInvite(undefined)
                setVersion(v => v + 1)
                setStatus('邀请已撤销')
              })
            }}>撤销邀请</button>
          </div>)}
        </Collapsible>
        <button disabled={busy} onClick={() => setVersion(v => v + 1)}>刷新共享状态</button>
        {grants.error ? <p role="alert">{grants.error}</p> : !grants.data ? <p role="status">正在加载授权…</p> : !grants.data.length ?
          <p className="muted">当前没有已授权的家庭成员</p> :
          <ul className="grant-list">{grants.data.map(grant => <li key={grant.user_id}>
            {grant.username} <span className="badge">只读</span>
            <button className="danger" disabled={busy} onClick={() => {
              if (window.confirm('撤销 ' + grant.username + ' 的只读授权？')) void action(async () => {
                await client.request(path + '/grants/' + grant.user_id, 'DELETE')
                setVersion(v => v + 1)
                setStatus('授权已撤销')
              })
            }}>撤销授权</button>
          </li>)}</ul>}
      </section>
    </>}</div></>}
    {dataOnly && owner && <>
      <section className="panel"><div className="split"><h2>数据管理</h2><button onClick={openImport}>批量导入</button></div>
        <div className="filters"><AccountSelect accounts={accounts} all value={account} onChange={setAccount} />
          <DateFilters start={start} end={end} onStart={setStart} onEnd={setEnd} /></div>
        <div className="actions">{(['csv', 'xlsx'] as const).map(format => <button disabled={busy} key={format} onClick={() => void action(async () => {
          if (start && end && start > end) throw new Error('起始日期不能晚于结束日期')
          const { blob, filename } = await client.download(path + '/export/' + format + query({ account_id: account, start, end }))
          const url = URL.createObjectURL(blob)
          const link = document.createElement('a')
          link.href = url
          link.download = filename ?? 'ledger.' + format
          document.body.append(link)
          link.click()
          link.remove()
          window.setTimeout(() => URL.revokeObjectURL(url), 1000)
          setStatus('下载已开始')
        })}>导出 {format === 'csv' ? 'CSV' : 'Excel'}</button>)}</div>
        <button disabled={busy} onClick={() => void action(async () => {
          const { blob } = await client.download(path + '/funds.csv')
          const link = document.createElement('a')
          link.href = URL.createObjectURL(blob)
          link.download = '资金与对账.csv'
          link.click()
          window.setTimeout(() => URL.revokeObjectURL(link.href), 1000)
        })}>导出全部资金与对账 CSV</button>
      </section>
    </>}
    {dataOnly && !owner && <section className="panel"><h2>导出账本</h2><p className="muted">请切换到本人名下的账本，导出 CSV 或 Excel。</p></section>}
    {status && <Banner tone="info" role="status">{status}</Banner>}
    {error && <Banner tone="error" role="alert">{error}</Banner>}
  </>
}
