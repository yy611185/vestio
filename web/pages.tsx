import { CustomSelect, labelOptions } from './select'
import { AnimatePresence, motion, useReducedMotion } from 'motion/react'
import { useEffect, useRef, useState, type ReactNode } from 'react'
import { ApiError, ledgerPath, query, type Account, type Auth, type Client, type Grant, type Invite, type Ledger, type Portfolio, type Product, type Trade, type TradeKind } from './api'
import { AccountSelect, field, Form, Input } from './forms'
import { errorText, money, numberText, passwordChecks, sign, sourceLabel, tradeLabels } from './format'
import { useTrades } from './use-trades'
import { AssetMonogram, AssetTag, Metrics, Pnl, priceDigits, Status } from './portfolio'
import { AppIcon, BrandMark } from './icons'
import { Banner, Collapsible, ConfirmDialog, EASE_EXIT, ExpandSection, IconSwap, Segmented, TRANSITION_ENTER, TRANSITION_EXIT, TRANSITION_MICRO, TRANSITION_SWITCH, useMediaQuery } from './motion-primitives'
import './finance.css'

export function useResource<T>(client: Client, path: string | null, version = 0): { data?: T; error?: string; loading?: boolean } {
  const [state, setState] = useState<{ path: string; version: number; data?: T; error?: string }>()
  const current = state?.path === path ? state : undefined
  const loading = path !== null && (!current || current.version !== version)
  useEffect(() => {
    if (path === null) return
    const controller = new AbortController()
    client.request<T>(path, 'GET', undefined, controller.signal).then(data => {
      if (!controller.signal.aborted) setState({ path, version, data })
    }).catch(error => {
      if (!controller.signal.aborted) {
        const lostAccess = error instanceof ApiError && (error.status === 403 || error.status === 404)
        setState(prev => ({ path, version, data: !lostAccess && prev?.path === path ? prev.data : undefined, error: errorText(error) }))
      }
    })
    return () => controller.abort()
  }, [client, path, version])
  return { data: current?.data, error: current?.error, loading }
}

export function Authentication({ client, onAuth, notice }: { client: Client; onAuth: (auth: Auth) => void; notice: string }) {
  const [register, setRegister] = useState(false)
  const [password, setPassword] = useState('')
  const checks = passwordChecks(password)
  return (
    <main className="auth">
      <motion.section
        className="panel auth-card"
        initial={{ opacity: 0, y: 10 }}
        animate={{ opacity: 1, y: 0 }}
        transition={TRANSITION_ENTER}
      >
        <BrandMark />
        <h1>维序 Vestio</h1><p className="muted">个人投资与资产管理平台</p>
        <AnimatePresence initial={false}>
          {notice && <Banner key="auth-notice" tone="info" role="status">{notice}</Banner>}
        </AnimatePresence>
        <Segmented
          value={register}
          onChange={next => { setRegister(next); setPassword('') }}
          options={[
            { value: false, label: '登录' },
            { value: true, label: '使用邀请码注册' },
          ]}
        />
        <Form key={register ? 'register' : 'login'} label={register ? '注册并登录' : '登录'} onSave={async data => {
          const credentials = { username: field(data, 'username'), password: String(data.get('password')) }
          onAuth(await client.request<Auth>('/auth/' + (register ? 'register' : 'login'), 'POST',
            register ? { ...credentials, invite: field(data, 'invite') } : credentials))
        }}>
          <Input name="username" label="用户名" required autoComplete="username" maxLength={100} placeholder="输入用户名" />
          <Input name="password" label="密码" required type="password" minLength={8} maxLength={128}
            value={password} onChange={e => setPassword(e.target.value)}
            placeholder={register ? '至少 8 位，含小写字母和数字' : '输入密码'}
            autoComplete={register ? 'new-password' : 'current-password'} />
          <ExpandSection open={register}>
            <div style={{ display: 'grid', gap: 12 }}>
              <div className="password-rules" aria-live="polite">
                <span className={checks.length ? 'ok' : ''}>{checks.length ? '✓' : '·'} 至少 8 位</span>
                <span className={checks.lower ? 'ok' : ''}>{checks.lower ? '✓' : '·'} 含小写字母</span>
                <span className={checks.digit ? 'ok' : ''}>{checks.digit ? '✓' : '·'} 含数字</span>
              </div>
              <Input name="invite" label="邀请码" required={register} autoComplete="off" maxLength={120} placeholder="粘贴管理员或家人发来的邀请码" />
            </div>
          </ExpandSection>
        </Form>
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
  return 'badge kind-' + kind
}
function TradeNote({ note, longNote }: { note: string; longNote: boolean }) {
  const [expanded, setExpanded] = useState(false)
  const [clamped, setClamped] = useState(true)
  const reduced = useReducedMotion()

  const toggle = () => {
    if (!expanded) {
      setClamped(false)
      setExpanded(true)
    } else {
      setExpanded(false)
      if (reduced) setClamped(true)
    }
  }

  return (
    <div className="trade-note-row">
      <motion.div
        className="trade-note-clip"
        initial={false}
        animate={longNote ? { height: expanded ? 'auto' : '1.55em' } : undefined}
        transition={reduced ? { duration: 0 } : expanded ? TRANSITION_ENTER : TRANSITION_EXIT}
        onAnimationComplete={() => {
          if (!expanded) setClamped(true)
        }}
      >
        <p className={'trade-note' + (longNote && clamped ? ' clamped' : '')} title={longNote && !expanded ? note : undefined}>
          {note}
        </p>
      </motion.div>
      {longNote && (
        <button type="button" className="link note-toggle" aria-expanded={expanded} onClick={toggle}>
          {expanded ? '收起' : '展开'}
        </button>
      )}
    </div>
  )
}

function TradeCard({ trade: t, account: a, product: p, owner, hidden, open, edit, remove, slip }: {
  trade: Trade; account?: Account; product?: Product; owner: boolean; hidden: boolean; slip: boolean
  open: (id: number) => void; edit: (trade: Trade) => void; remove: (trade: Trade) => void
}) {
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
            {t.quantity != null && <small>{numberText(t.quantity, hidden)} {p?.kind.endsWith('_stock') ? '股' : '份'}{t.price != null ? ' · ' + money(t.price, hidden, t.currency, false, digits) : ''}</small>}</>],
          ['人民币折算', money(t.cash_cny, hidden)],
          ['费用 / 税费', <>{money(t.fee, hidden, t.currency)}
            {t.currency !== 'CNY' && <small>{t.currency}/CNY {numberText(t.fx_rate, hidden, 4)}</small>}</>],
        ]
  if (slip && t.kind !== 'split') {
    // The original-currency amount is already the headline in the desktop detail pane.
    metrics.shift()
    if (t.price != null) metrics.unshift(['成交单价', money(t.price, hidden, t.currency, false, digits)])
    if (t.quantity != null) metrics.unshift(['数量', numberText(t.quantity, hidden) + (p?.kind.endsWith('_stock') ? ' 股' : ' 份')])
    if (t.kind === 'sell') metrics.push(['人民币已实现盈亏', <Pnl value={t.realized_cny} hidden={hidden} />])
  }
  const showFx = t.currency !== 'CNY' && t.kind !== 'split' && t.kind !== 'money_update'
  const showNote = !hidden && Boolean(note)
  return (
    <article className="panel trade-card">
      <div className="split trade-header">
        <div className="asset-id">
          {p && <AssetMonogram kind={p.kind} size="sm" />}
          <div style={{ minWidth: 0 }}>
            <div className="trade-title">
              <span className={tradeTone(t.kind)}>{tradeLabels[t.kind]}</span>
              <button type="button" className="link asset-name" onClick={() => open(t.product_id)}>{p?.name ?? ('标的 #' + t.product_id)}</button>
            </div>
            <small className="security-meta">
              {p && <AssetTag kind={p.kind} />}
              {p?.code && <span>{p.code}</span>}
              <time dateTime={t.date}>{t.date}</time>
              <span>{a ? `${a.platform} / ${a.name}` : `账户 ${t.account_id}`}</span>
            </small>
          </div>
        </div>
        {slip && t.kind !== 'split' ? <div className="trade-slip-amount">
          <small>{t.kind === 'money_update' ? '平台余额' : t.kind === 'reinvest' ? '净再投金额' : '交易金额'} · {t.currency}</small>
          <p className="tnum">{money(t.kind === 'money_update' ? t.balance : t.cash ?? t.amount, hidden, t.currency)}</p>
        </div> : headline}
      </div>
      <Metrics items={metrics} />
      {(showFx || showNote || owner) && <div className="trade-footer">
        <div className="trade-meta">
          {showFx && <div className="quote-line">
            <Status quote={t.business_fx} />
            <span>{t.currency}/CNY {numberText(t.fx_rate, hidden, 4)} · {sourceLabel(t.business_fx)} · {t.business_fx.business_date ?? '—'}</span>
          </div>}
          {showNote && <TradeNote note={note} longNote={longNote} />}
        </div>
        {owner && <div className="actions trade-actions">
          <button type="button" onClick={() => edit(t)}>更正</button>
          <button type="button" className="danger-subtle" onClick={() => remove(t)}>删除</button>
        </div>}
      </div>}
    </article>
  )
}

type HistoryLayout = 'months' | 'cards' | 'table'

function MonthlyTrades({ rows, nextMonth, accounts, products, hidden, renderCard }: {
  rows: Trade[]; nextMonth?: string; accounts: Account[]; products: Product[]; hidden: boolean; renderCard: (trade: Trade) => ReactNode
}) {
  const [selectedId, select] = useState(rows[0].id)
  const selected = rows.find(t => t.id === selectedId) ?? rows[0]
  const months = new Map<string, Trade[]>()
  for (const row of rows) {
    const month = row.date.slice(0, 7)
    if (!months.has(month)) months.set(month, [])
    months.get(month)!.push(row)
  }
  return <div className="monthly-trades">
    <div className="trade-months">
      {Array.from(months, ([month, trades]) => <section className="panel trade-month" key={month}>
        <div className="split"><h2>{month.slice(0, 4)} 年 {Number(month.slice(5))} 月</h2>
          <small>{month === nextMonth && '已显示 '}{trades.length} 笔</small></div>
        {trades.map(t => {
          const account = accounts.find(a => a.id === t.account_id)
          const product = products.find(p => p.id === t.product_id)
          const amount = t.kind === 'money_update' ? money(t.balance, hidden, t.currency)
            : t.kind === 'split' ? numberText(t.ratio, hidden) + ' 倍'
            : t.cash_cny == null ? money(t.cash ?? t.amount, hidden, t.currency) : money(t.cash_cny, hidden)
          return <button key={t.id} type="button" className="trade-row tnum" aria-pressed={selected === t}
            onClick={() => select(t.id)}>
            <time dateTime={t.date}>{t.date.slice(-2)} 日</time>
            <span className={tradeTone(t.kind)}>{tradeLabels[t.kind]}</span>
            <span><strong>{product?.name ?? '标的 #' + t.product_id}</strong>
              <small>{account ? account.platform + ' · ' + account.name : '账户 #' + t.account_id}</small></span>
            <span className="trade-row-price">{t.quantity != null && <>{numberText(t.quantity, hidden)}
              {t.price != null && ' × ' + money(t.price, hidden, t.currency, false, priceDigits(product?.kind ?? 'fund'))}</>}</span>
            <span className="trade-row-total"><strong>{amount}</strong>
              {t.kind === 'sell' && <small>盈亏 <Pnl value={t.realized_cny} hidden={hidden} /></small>}</span>
          </button>
        })}
      </section>)}
    </div>
    <aside aria-label="交易详情" className="trade-slip">{renderCard(selected)}</aside>
  </div>
}

const quickKinds = [
  { value: '', label: '全部' }, { value: 'buy', label: '买入' },
  { value: 'sell', label: '卖出' }, { value: 'dividend', label: '分红' },
]
const otherKinds = labelOptions(tradeLabels).filter(o => !quickKinds.some(q => q.value === o.value))

export function Trades({ report, open, initialClosed = false, client, ledgers, accounts, products, owner, hidden, version, edit, remove, onRecord, onImport, onRefresh }: {
  report?: Portfolio; open: (id: number) => void; initialClosed?: boolean
  client: Client; ledgers: Ledger[]; accounts: Account[]; products: Product[]; owner: boolean; hidden: boolean; version: number
  edit: (trade: Trade) => void; remove: (trade: Trade) => void; onRecord?: () => void; onImport?: () => void; onRefresh?: () => void
}) {
  const [account, setAccount] = useState('')
  const [kind, setKind] = useState('')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')
  const [product, setProduct] = useState('')
  const [filtersOpen, setFiltersOpen] = useState(false)
  const [showClosed, setShowClosed] = useState(initialClosed)
  const mobile = useMediaQuery('(max-width: 767px)')
  const [layout, setLayout] = useState<HistoryLayout>(() => {
    const saved = localStorage.getItem('wealth.historyLayout')
    return saved === 'cards' || saved === 'table' ? saved : 'months'
  })
  const [mobileLayout, setMobileLayout] = useState<HistoryLayout>('cards')
  const activeLayout = mobile ? mobileLayout : layout
  const selector = useRef<HTMLButtonElement>(null)
  const closed = report?.closed_positions ?? []
  const held = new Set(report?.positions.map(p => p.product_id))
  const sold = new Set(closed.map(p => p.product_id))
  const advancedCount = [account, product, start, end].filter(Boolean).length
  const hasFilter = Boolean(advancedCount || kind)
  const isQuickKind = quickKinds.some(option => option.value === kind)
  const expanded = !mobile || filtersOpen
  const resetFilters = () => { setAccount(''); setProduct(''); setKind(''); setStart(''); setEnd('') }
  const filters = query({ account_id: account, product_id: product, kind, start, end })
  const paths = ledgers.filter(l => !account || accounts.some(a => a.ledger_id === l.id && String(a.id) === account)).map(l => ledgerPath(l.id) + '/trades' + filters)
  const current = useTrades(client, paths, version)
  // Bound DOM work even when an account has years of history.
  const batchSize = 16
  const [windowState, setWindowState] = useState({ filters, count: batchSize })
  const count = filters === windowState.filters ? windowState.count : batchSize
  const visible = current?.rows?.slice(0, count) ?? []
  const renderCard = (trade: Trade) => <TradeCard key={trade.id} trade={trade}
    account={accounts.find(item => item.id === trade.account_id)}
    product={products.find(item => item.id === trade.product_id)}
    owner={owner} hidden={hidden} open={open} edit={edit} remove={remove} slip={activeLayout === 'months'} />
  return <div className="finance-history">
    <div className="split history-bar">
      <Segmented
        value={showClosed}
        onChange={setShowClosed}
        options={[
          { value: false, label: '全部交易记录' },
          { value: true, label: '已清仓标的 · ' + closed.length },
        ]}
      />
      <AnimatePresence initial={false}>
        {!showClosed && (
          <motion.div
            key="layout-switch"
            className="actions"
            initial={{ opacity: 0, scale: 0.96 }}
            animate={{ opacity: 1, scale: 1, transition: TRANSITION_MICRO }}
            exit={{ opacity: 0, scale: 0.96, transition: { duration: 0.09, ease: EASE_EXIT } }}
          >
            {onImport && !!current?.rows?.length && <button type="button" className="icon-btn" onClick={onImport}><AppIcon name="fileUp" tier="sm" />批量导入</button>}
            {onRefresh && <button type="button" className="icon-btn" onClick={onRefresh}><AppIcon name="refresh" tier="sm" />刷新</button>}
            <Segmented<HistoryLayout>
              ariaLabel="交易历史布局"
              value={activeLayout}
              onChange={value => {
                if (mobile) return setMobileLayout(value)
                setLayout(value)
                localStorage.setItem('wealth.historyLayout', value)
              }}
              options={[
                ...mobile ? [] : [{ value: 'months', label: '按月', icon: 'history' } as const],
                { value: 'cards', label: '卡片', icon: 'grid' },
                { value: 'table', label: '紧凑对账表', icon: 'table' },
              ]}
            />
          </motion.div>
        )}
      </AnimatePresence>
    </div>
    {showClosed ? (
      <motion.div
        key="closed-bento"
        className="bento"
        initial={{ opacity: 0, y: 4 }}
        animate={{ opacity: 1, y: 0 }}
        transition={TRANSITION_SWITCH}
      >
        {!closed.length && <p className="panel empty">暂无已清仓标的</p>}
        {closed.map(p => <article key={p.product_id} className="panel holding">
          <div className="split">
            <div className="asset-id">
              <AssetMonogram kind={p.kind} size="sm" />
              <div>
                <h3>{p.name} · {p.code}</h3>
                <small className="security-meta">{p.accounts.map(a => a.platform + ' / ' + a.account_name).join('、')}</small>
              </div>
            </div>
            <span className="badge">已清仓</span>
          </div>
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
            setFiltersOpen(true)
            setShowClosed(false)
            requestAnimationFrame(() => {
              selector.current?.focus({ preventScroll: true })
              selector.current?.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth', block: 'center' })
            })
          }}>筛选交易</button><button className="link" onClick={() => open(p.product_id)}>查看详情</button></div>
        </article>)}
      </motion.div>
    ) : <>
    <section className="panel history-filters" aria-label="交易筛选">
      <div className="history-tools">
        <Segmented ariaLabel="常用交易类型" value={kind} onChange={setKind} options={quickKinds} />
        <CustomSelect aria-label="其他交易类型" value={isQuickKind ? '' : kind}
          options={[{ value: '', label: '更多', disabled: true }, ...otherKinds]} onChange={setKind} />
        {mobile && <button type="button" aria-expanded={expanded} aria-controls="history-fields"
          onClick={() => setFiltersOpen(open => !open)}>{expanded ? '收起' : '筛选'}{advancedCount > 0 && ` (${advancedCount})`}</button>}
        {!mobile && hasFilter && <button type="button" className="link" onClick={resetFilters}>重置筛选</button>}
      </div>
      <div className="filters" id="history-fields" hidden={!expanded}>
        <AccountSelect accounts={accounts} all value={account} onChange={setAccount} />
        <CustomSelect label="标的" ref={selector} value={product} onChange={setProduct}
          options={[{ value: '', label: '全部标的' }, ...products.map(p => ({
            value: String(p.id), label: p.name + ' · ' + p.code + (sold.has(p.id) ? held.has(p.id) ? '（部分账户已清仓）' : '（已清仓）' : ''),
          }))]} />
        <DateFilters start={start} end={end} onStart={setStart} onEnd={setEnd} />
      </div>
    </section>
    {current?.rows && current.rows.length > 0 && <div className="split history-count"><small role="status" className="muted">{hasFilter ? `筛选结果共 ${current.rows.length} 笔` : `共 ${current.rows.length} 笔交易 · 最新在前`}</small>
      {mobile && hasFilter && <button type="button" className="link" onClick={resetFilters}>重置筛选</button>}
    </div>}
    {current?.error ? <Banner tone="error" role="alert">{current.error}</Banner> : !current?.rows ? <p role="status">正在加载流水…</p> :
      !current.rows.length ? <div className="panel empty">
        <p>{hasFilter ? '没有符合筛选条件的交易' : '还没有交易记录'}</p>
        <div className="actions">
          {hasFilter ? <button type="button" onClick={resetFilters}>重置筛选</button> : owner && <>
            {onRecord && <button type="button" className="primary" onClick={onRecord}>记一笔</button>}
            {onImport && <button type="button" onClick={onImport}>批量导入</button>}
          </>}
        </div>
      </div> : activeLayout === 'months' ?
      <MonthlyTrades key={filters} rows={visible} nextMonth={current.rows[count]?.date.slice(0, 7)}
        accounts={accounts} products={products} hidden={hidden} renderCard={renderCard} />
      : activeLayout === 'table' ?
      <motion.div
        key="trades-table"
        className="table-wrap panel"
        initial={{ opacity: 0, y: 4 }}
        animate={{ opacity: 1, y: 0 }}
        transition={TRANSITION_SWITCH}
      >
        <table><thead><tr>
          <th>业务日期</th><th>账户 / 标的</th><th>交易类型</th><th className="num">原币金额 / 费用</th><th className="num">业务日汇率</th><th className="num">人民币折算</th><th className="num">人民币已实现盈亏</th>{owner && <th className="num">操作</th>}
        </tr></thead><tbody>{visible.map(t => {
          const a = accounts.find(item => item.id === t.account_id)
          const p = products.find(item => item.id === t.product_id)
          return <tr key={t.id}><td className="date-cell">{t.date}</td>
            <td>{a ? `${a.platform} · ${a.name}` : t.account_id} / {p?.name ?? t.product_id}<small>{p?.code}{!hidden && t.note ? ' · ' + t.note : ''}</small></td>
            <td>{tradeLabels[t.kind]}{t.quantity != null && <small>{numberText(t.quantity, hidden)} {p?.kind.endsWith('_stock') ? '股' : '份'}{t.price != null ? ' @ ' + money(t.price, hidden, t.currency, false, priceDigits(p?.kind ?? 'fund')) : ''}</small>}
              {t.ratio != null && <small>拆股 {numberText(t.ratio, hidden)} 倍</small>}</td>
            <td className="num">{t.kind === 'split' ? '—' : <>{t.currency} {money(t.kind === 'money_update' ? t.balance : t.cash ?? t.amount, hidden, t.currency)}</>}
              {t.kind !== 'split' && t.kind !== 'money_update' && <small>费用 {money(t.fee, hidden, t.currency)}</small>}
              {t.kind === 'money_update' && <small>{t.income_mode === 'incremental' ? '新增收益' : '累计收益'} {money(t.income, hidden, t.currency)}</small>}</td>
            <td className="num">{t.kind === 'split' ? '—' : <>{numberText(t.fx_rate, hidden, 4)}<small>{t.business_fx.business_date ?? '—'} · {sourceLabel(t.business_fx)}</small><Status quote={t.business_fx} /></>}</td>
            <td className="num">{t.kind === 'split' || t.kind === 'money_update' ? '—' : money(t.cash_cny, hidden)}</td>
            <td className="num">{t.kind === 'sell' ? <Pnl value={t.realized_cny} hidden={hidden} /> : '—'}</td>
            {owner && <td><div className="actions"><button onClick={() => edit(t)}>更正</button><button className="danger-subtle" onClick={() => remove(t)}>删除</button></div></td>}
          </tr>
        })}</tbody></table>
      </motion.div> :
      <motion.div
        key={'trades-bento:' + filters}
        className="bento"
        initial={{ opacity: 0.4 }}
        animate={{ opacity: 1 }}
        transition={TRANSITION_SWITCH}
      >
        {visible.map(renderCard)}
      </motion.div>}
    {current?.rows && count < current.rows.length && (
      <button type="button" className="link" onClick={() => setWindowState({ filters, count: count + batchSize })}>
        查看更多交易（已显示 {count} / {current.rows.length}）
      </button>
    )}
    </>}
  </div>
}

export function Family({ dataOnly, openImport, client, ledger, owner, accounts, shared, selectLedger, onRedeem }: {
  dataOnly: boolean; openImport: () => void; client: Client; ledger?: Ledger; owner: boolean; accounts: Account[]; shared: Ledger[]; selectLedger: (id: number) => void; onRedeem: (ledgerId: number) => void
}) {
  const [version, setVersion] = useState(0)
  const [invite, setInvite] = useState<Invite>()
  const [copied, setCopied] = useState(false)
  const [account, setAccount] = useState('')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')
  const [status, setStatus] = useState('')
  const [error, setError] = useState('')
  const [busyKey, setBusyKey] = useState('')
  const [pendingConfirm, setPendingConfirm] = useState<{ title: string; body: string; label: string; run: () => Promise<void> } | null>(null)
  const busy = Boolean(busyKey)
  const path = ledger ? ledgerPath(ledger.id) : ''
  const invites = useResource<{id: string; expires: string}[]>(client, owner && !dataOnly ? path + '/invites' : null, version)
  const grants = useResource<Grant[]>(client, owner && !dataOnly ? path + '/grants' : null, version)
  async function action(key: string, work: () => Promise<void>) {
    if (busy) return
    setBusyKey(key)
    setStatus('')
    setError('')
    try { await work() } catch (failure) { setError(errorText(failure)) }
    finally { setBusyKey('') }
  }
  return <>
    {!dataOnly && <><section className="panel"><h2>兑换家庭邀请码</h2>
      <Form label="兑换邀请码" onSave={async data => {
        const result = await client.request<{ ledger_id: number }>('/auth/redeem', 'POST', { invite: field(data, 'invite') })
        onRedeem(result.ledger_id)
      }}><Input name="invite" label="邀请码" required maxLength={120} autoComplete="off" placeholder="粘贴家人发来的一次性邀请码" /></Form>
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
        <button className="primary" disabled={busy} onClick={() => void action('invite', async () => {
          setCopied(false)
          setInvite(await client.request<Invite>(path + '/invites', 'POST'))
          setVersion(v => v + 1)
        })}>{busyKey === 'invite' ? '生成中…' : '生成邀请码'}</button></div>
        <AnimatePresence initial={false}>
          {invite && <Banner key={invite.invite} tone="info"><label>一次性邀请码<input value={invite.invite} readOnly onFocus={e => e.target.select()} /></label>
            <p>有效期至 {new Date(invite.expires).toLocaleString('zh-CN')}</p>
            <button type="button" className="icon-btn" disabled={busy} onClick={() => void action('copy', async () => {
              if (navigator.clipboard?.writeText) {
                await navigator.clipboard.writeText(invite.invite)
              } else {
                const area = document.createElement('textarea')
                area.value = invite.invite
                area.style.position = 'fixed'
                area.style.opacity = '0'
                document.body.append(area)
                area.select()
                const ok = document.execCommand('copy')
                area.remove()
                if (!ok) throw new Error('当前非 HTTPS 环境无法自动复制，请手动选中上方邀请码复制')
              }
              setCopied(true)
              setStatus('邀请码已复制')
              window.setTimeout(() => setCopied(false), 1800)
            })}>
              <IconSwap name={copied ? 'check' : 'copy'} tier="xs" />
              <span>{copied ? '已复制' : '复制邀请码'}</span>
            </button>
          </Banner>}
        </AnimatePresence>
        <Collapsible title={`未使用的邀请（${invites.data?.length ?? '…'}）`}>
          {invites.error || (invites.data?.length === 0 && '暂无有效邀请')}
          {invites.data?.map(item => <div key={item.id} className="activity split">
            <span>{new Date(item.expires).toLocaleString('zh-CN')} 到期</span>
            <button disabled={busy} onClick={() => setPendingConfirm({
              title: '撤销这份邀请？',
              body: '撤销后该邀请码立即失效，家人将无法使用它加入账本。',
              label: '确认撤销',
              run: async () => {
                await client.request(path + '/invites/' + item.id, 'DELETE')
                setVersion(v => v + 1)
                setStatus('邀请已撤销')
              },
            })}>撤销邀请</button>
          </div>)}
        </Collapsible>
        <div className="split">
          <small className="muted">已授权家人</small>
          <button type="button" className="link" disabled={busy} onClick={() => setVersion(v => v + 1)}>刷新</button>
        </div>
        {grants.error ? <p role="alert">{grants.error}</p> : !grants.data ? <p role="status">正在加载授权…</p> : !grants.data.length ?
          <p className="muted">当前没有已授权的家庭成员</p> :
          <ul className="grant-list">{grants.data.map(grant => <li key={grant.user_id}>
            {grant.username} <span className="badge">只读</span>
            <button className="danger-subtle" disabled={busy} onClick={() => setPendingConfirm({
              title: `撤销 ${grant.username} 的只读授权？`,
              body: `撤销后，${grant.username} 将立即无法查看「${ledger?.name ?? '此账本'}」，账本也会从其家庭总览中移除。`,
              label: '确认撤销授权',
              run: async () => {
                await client.request(path + '/grants/' + grant.user_id, 'DELETE')
                setVersion(v => v + 1)
                setStatus('授权已撤销')
              },
            })}>撤销授权</button>
          </li>)}</ul>}
      </section>
    </>}</div></>}
    {dataOnly && owner && <>
      <section className="panel"><div className="split"><h2>数据管理</h2><button onClick={openImport}>批量导入</button></div>
        <div className="filters"><AccountSelect accounts={accounts} all value={account} onChange={setAccount} />
          <DateFilters start={start} end={end} onStart={setStart} onEnd={setEnd} /></div>
        <div className="actions">{(['csv', 'xlsx'] as const).map(format => <button className="icon-btn" disabled={busy} key={format} onClick={() => void action('export-' + format, async () => {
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
        })}>
          {busyKey === 'export-' + format && <AppIcon name="refresh" tier="xs" className="spin" />}
          <span>{busyKey === 'export-' + format ? '导出中…' : '导出 ' + (format === 'csv' ? 'CSV' : 'Excel')}</span>
        </button>)}</div>
        <button className="icon-btn" disabled={busy} onClick={() => void action('export-funds', async () => {
          const { blob, filename } = await client.download(path + '/funds.csv')
          const url = URL.createObjectURL(blob)
          const link = document.createElement('a')
          link.href = url
          link.download = filename ?? '资金与对账.csv'
          document.body.append(link)
          link.click()
          link.remove()
          window.setTimeout(() => URL.revokeObjectURL(url), 1000)
          setStatus('下载已开始')
        })}>
          {busyKey === 'export-funds' && <AppIcon name="refresh" tier="xs" className="spin" />}
          <span>{busyKey === 'export-funds' ? '导出中…' : '导出全部资金与对账 CSV'}</span>
        </button>
      </section>
    </>}
    {dataOnly && !owner && <section className="panel"><h2>导出账本</h2><p className="muted">请切换到本人名下的账本，导出 CSV 或 Excel。</p></section>}
    <AnimatePresence initial={false}>
      {status && <Banner key="family-status" tone="info" role="status" onDismiss={() => setStatus('')}>{status}</Banner>}
      {error && <Banner key="family-error" tone="error" role="alert" onDismiss={() => setError('')}>{error}</Banner>}
    </AnimatePresence>
    <ConfirmDialog
      open={Boolean(pendingConfirm)}
      title={pendingConfirm?.title ?? ''}
      message={pendingConfirm?.body}
      confirmLabel={pendingConfirm?.label ?? '确认'}
      busy={busy}
      onCancel={() => setPendingConfirm(null)}
      onConfirm={() => {
        if (!pendingConfirm) return
        const work = pendingConfirm.run
        setPendingConfirm(null)
        void action('confirm', work)
      }}
    />
  </>
}
