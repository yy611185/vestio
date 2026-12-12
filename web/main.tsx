import { AnimatePresence, MotionConfig, motion } from 'motion/react'
import { Performance } from './performance'
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import { ledgerPath, makeClient, type Account, type Auth, type Ledger, type Portfolio, type Product, type Trade } from './api'
import { Form, Maintenance, TradeForm, type TradeSeed } from './forms'
import { Authentication, Family, Trades, useResource } from './pages'
import { runValuation } from './valuation'
import { AlertCenter, useAlerts, Detail, Overview } from './portfolio'
import { errorText, tradeLabels } from './format'
import { ImportTrades } from './import-trades'
import { Security } from './security'
import { MoneyDesk, MaintenanceTools } from './funds'
import { AppIcon, BrandMark, type IconName } from './icons'
import { AnimatedDialog, Banner, EASE_EXIT, EASE_QUINT, SPRING_PILL } from './motion-primitives'
import './style.css'

const tabs: { title: string; short: string; icon: IconName }[] = [
  { title: '资产总览', short: '资产', icon: 'overview' },
  { title: '标的详情', short: '核对', icon: 'verify' },
  { title: '交易历史', short: '历史', icon: 'history' },
  { title: '资金与对账', short: '资金', icon: 'funds' },
  { title: '设置', short: '设置', icon: 'settings' },
]
type Drawer = { type: 'alerts' } | { type: 'import' | 'ledger' | 'account' | 'product' } | { type: 'trade'; seed: TradeSeed } | { type: 'delete'; trade: Trade }
const readAuth = (): Auth | null => {
  try { const auth = JSON.parse(sessionStorage.getItem('wealth.auth') ?? 'null'); return auth?.access_token ? auth : null }
  catch { return null }
}
function usePreference<T extends string>(key: string, fallback: T, alternative: T) {
  const [value, set] = useState<T>(() => localStorage.getItem(key) === alternative ? alternative : fallback)
  useEffect(() => { localStorage.setItem(key, value) }, [key, value])
  return [value, set] as const
}

function AddMenu({ canRecord, onSelect }: {
  canRecord: boolean; onSelect: (action: 'trade' | 'import' | 'product' | 'account' | 'ledger') => void
}) {
  const [open, setOpen] = useState(false)
  const wrap = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const items = () => Array.from(wrap.current?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:enabled') ?? [])
  const fromEnd = useRef(false)
  useEffect(() => {
    if (!open) return
    const options = items()
    options[fromEnd.current ? options.length - 1 : 0]?.focus()
    fromEnd.current = false
    const onPointer = (e: PointerEvent) => { if (!wrap.current?.contains(e.target as Node)) setOpen(false) }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        setOpen(false)
        trigger.current?.focus()
      }
    }
    document.addEventListener('pointerdown', onPointer)
    document.addEventListener('keydown', onKey)
    return () => { document.removeEventListener('pointerdown', onPointer); document.removeEventListener('keydown', onKey) }
  }, [open])
  const pick = (action: 'trade' | 'import' | 'product' | 'account' | 'ledger') => {
    trigger.current?.focus()
    setOpen(false)
    onSelect(action)
  }
  const entries: ({ action: 'trade' | 'import' | 'product' | 'account' | 'ledger'; icon: IconName; title: string; subtitle: string; disabled?: boolean } | 'divider')[] = [
    { action: 'trade', icon: 'penLine', title: '记一笔', subtitle: '买入、卖出、分红或货基更新', disabled: !canRecord },
    { action: 'import', icon: 'fileUp', title: '批量导入', subtitle: '通过 Excel 模板导入交易' },
    'divider',
    { action: 'product', icon: 'candlestick', title: '新增标的', subtitle: '美股、港股、基金或货基' },
    { action: 'account', icon: 'building', title: '新增账户', subtitle: '添加券商或基金平台账户' },
    { action: 'ledger', icon: 'folderPlus', title: '新增账本', subtitle: '创建独立投资账本' },
  ]
  return <div className="menu-wrap" ref={wrap}
    onBlur={e => { if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) setOpen(false) }}
    onKeyDown={e => {
      if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return
      if (!open && (e.key === 'Home' || e.key === 'End')) return
      e.preventDefault()
      if (!open) {
        fromEnd.current = e.key === 'ArrowUp'
        setOpen(true)
        return
      }
      const options = items()
      const index = options.indexOf(document.activeElement as HTMLButtonElement)
      const next = e.key === 'Home' ? 0 : e.key === 'End' ? options.length - 1 :
        e.key === 'ArrowUp' ? (index <= 0 ? options.length - 1 : index - 1) : (index + 1) % options.length
      options[next]?.focus()
    }}>
    <button ref={trigger} type="button" className="primary icon-btn" aria-label="＋ 新增" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen(v => !v)}>
      <AppIcon name="plus" tier="sm" strokeWidth={2.1} />
      <span>新增</span>
    </button>
    <AnimatePresence>
      {open && (
        <motion.div
          className="action-menu"
          role="menu"
          aria-label="新增操作"
          initial={{ opacity: 0, scale: 0.96, y: -5 }}
          animate={{ opacity: 1, scale: 1, y: 0, transition: { duration: 0.16, ease: EASE_QUINT } }}
          exit={{ opacity: 0, scale: 0.97, y: -4, transition: { duration: 0.11, ease: EASE_EXIT } }}
          style={{ transformOrigin: 'top right' }}
        >
          {entries.map((entry, idx) =>
            entry === 'divider' ? <hr key={'div-' + idx} /> : (
              <button
                key={entry.action}
                type="button"
                role="menuitem"
                disabled={entry.disabled}
                onClick={() => pick(entry.action)}
              >
                <span className="menu-item-icon"><AppIcon name={entry.icon} tier="md" /></span>
                <span className="menu-item-text">
                  <strong>{entry.title}</strong>
                  <small>{entry.subtitle}</small>
                </span>
              </button>
            )
          )}
        </motion.div>
      )}
    </AnimatePresence>
  </div>
}

function App() {
  useEffect(() => { localStorage.removeItem('wealth.auth') }, [])
  const [auth, setAuth] = useState(readAuth)
  const [notice, setNotice] = useState('')
  const [theme, setTheme] = usePreference('wealth.theme', 'light', 'dark')
  const [scheme, setScheme] = usePreference('wealth.pnl', 'cn', 'us')
  const [privacy, setPrivacy] = usePreference('wealth.privacy', 'visible', 'hidden')
  useEffect(() => {
    document.documentElement.dataset.theme = theme
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content',
      getComputedStyle(document.documentElement).getPropertyValue('--canvas').trim())
    document.documentElement.dataset.pnlScheme = scheme
  }, [theme, scheme])
  function authenticate(value: Auth | null) {
    if (value) sessionStorage.setItem('wealth.auth', JSON.stringify(value))
    else sessionStorage.removeItem('wealth.auth')
    setAuth(value)
  }
  const unauthorized = useCallback(() => {
    const currentToken = readAuth()?.access_token
    if (currentToken !== auth?.access_token) return
    authenticate(null)
    setNotice('登录已失效，请重新登录。')
  }, [auth?.access_token])
  const client = useMemo(() => makeClient(auth?.access_token, unauthorized), [auth?.access_token, unauthorized])
  return (
    <MotionConfig reducedMotion="user">
      {!auth ? (
        <Authentication client={client} notice={notice} onAuth={value => { setNotice(''); authenticate(value) }} />
      ) : (
        <Workspace key={auth.user_id} client={client} auth={auth} signOut={s => { setNotice(s); authenticate(null) }} hidden={privacy === 'hidden'}
          toggleHidden={() => setPrivacy(privacy === 'hidden' ? 'visible' : 'hidden')} settings={<>
            <label>主题<select value={theme} onChange={e => setTheme(e.target.value === 'dark' ? 'dark' : 'light')}><option value="light">浅色</option><option value="dark">暗色</option></select></label>
            <label>涨跌配色<select value={scheme} onChange={e => setScheme(e.target.value === 'us' ? 'us' : 'cn')}><option value="cn">红涨绿跌</option><option value="us">绿涨红跌</option></select></label>
          </>} logout={<button className="danger" onClick={() => {
              setNotice(''); authenticate(null)
              void client.request('/auth/logout', 'POST').catch(() => {
                if (!readAuth()) setNotice('已清除本机登录，未能确认服务器会话已注销。')
              })
            }}>退出登录</button>} />
      )}
    </MotionConfig>
  )
}

function Workspace({ client, auth, hidden, toggleHidden, settings, logout, signOut }: {
  client: ReturnType<typeof makeClient>; auth: Auth; hidden: boolean; toggleHidden: () => void; settings: ReactNode; logout: ReactNode; signOut: (s: string) => void
}) {
  const groups: [string, string, IconName][] = [
    ['显示与隐私', '主题、金额与布局', 'eye'],
    ['登录与安全', '密码、设备与登录记录', 'shield'],
    ['账本与账户', '账本、投资账户与标的', 'landmark'],
    ['家庭共享', '邀请与只读权限', 'users'],
    ['数据与导出', '导入、导出与操作记录', 'spreadsheet'],
    ['系统状态', '行情、备份与恢复演练', 'activity'],
  ]
  const [group, setGroup] = useState(0)
  const [view, setView] = useState(0)
  const [viewDir, setViewDir] = useState(1)
  const [historyClosed, setHistoryClosed] = useState(false)
  const [ledgerId, setLedgerId] = useState<number | 'family' | null>(null)
  const [productId, setProductId] = useState<number | null>(null)
  const [drawer, setDrawer] = useState<Drawer | null>(null)
  const [version, setVersion] = useState(0)
  const [message, setMessage] = useState('')
  const ledgers = useResource<Ledger[]>(client, '/ledgers', version)
  const products = useResource<Product[]>(client, '/products', version)
  const ledger = ledgers.data?.find(l => l.id === ledgerId) ?? ledgers.data?.find(l => l.role === 'owner') ?? ledgers.data?.[0]
  const family = ledgerId === 'family'
  const path = family ? '/family' : !ledger ? '' : ledgerPath(ledger.id)
  const report = useResource<Portfolio>(client, family ? '/family/portfolio' : path ? path + '/portfolio' : null, version)
  const scopedLedgers = family ? ledgers.data ?? [] : ledger ? [ledger] : []
  const accountKey = scopedLedgers.map(l => l.id).join(',')
  const [accountState, setAccountState] = useState<{ key: string; version: number; rows?: Account[]; error?: string }>()
  const currentAccounts = accountState?.key === accountKey && accountState.version === version ? accountState : undefined
  useEffect(() => {
    const controller = new AbortController()
    Promise.all(accountKey.split(',').filter(Boolean).map(id => client.request<Account[]>(ledgerPath(Number(id)) + '/accounts', 'GET', undefined, controller.signal))).then(groups => {
      if (!controller.signal.aborted) setAccountState({ key: accountKey, version, rows: groups.flat() })
    }).catch(error => { if (!controller.signal.aborted) setAccountState({ key: accountKey, version, error: errorText(error) }) })
    return () => controller.abort()
  }, [client, accountKey, version])
  const accounts = currentAccounts?.rows ?? []
  const owner = !family && ledger?.role === 'owner' && report.data?.role === 'owner'
  const accountReady = !!currentAccounts?.rows
  const canRecord = owner && accountReady && !!products.data
  const readonly = family || ledger?.role === 'viewer' || report.data?.role === 'viewer'
  const context = family ? 'family' : ledger?.id
  const alerts = useAlerts(report.data?.positions ?? [], auth.user_id + ':' + context)
  const activeJob = useRef<AbortController | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    setBusy(false)
    return () => {
      activeJob.current?.abort()
      activeJob.current = null
    }
  }, [client, ledgerId])
  async function startValuation() {
    if (!owner || activeJob.current) return
    const controller = new AbortController()
    activeJob.current = controller
    setBusy(true)
    setMessage('')
    const timer = setTimeout(() => controller.abort(), 90000)
    try {
      const job = await runValuation(client, path, controller.signal)
      controller.signal.throwIfAborted()
      setMessage(job.message)
      if (job.status === 'completed') setVersion(v => v + 1)
    } catch (error) {
      if (activeJob.current === controller) {
        setMessage(controller.signal.aborted ? '等待估值超时，可稍后再次点击查看进度' : errorText(error))
      }
    } finally {
      clearTimeout(timer)
      if (activeJob.current === controller) {
        activeJob.current = null
        setBusy(false)
      }
    }
  }
  const error = ledgers.error || products.error || currentAccounts?.error || report.error
  const [committing, setCommitting] = useState(false)
  const openImport = () => setDrawer({ type: 'import' })
  const titles = { import: '批量导入 · ' + ledger?.name, trade: '记一笔', account: '新增账户', product: '新增标的', delete: '删除交易', ledger: '新增账本' }
  const close = () => setDrawer(null)
  function selectLedger(id: number | 'family') {
    setLedgerId(id); setProductId(null); setMessage(''); close(); window.scrollTo(0, 0)
  }
  const done = (status: string) => { close(); setVersion(v => v + 1); setMessage(status) }
  const go = (index: number) => {
    setViewDir(index >= view ? 1 : -1)
    setHistoryClosed(false)
    setView(index)
    setMessage('')
    window.scrollTo(0, 0)
  }
  const openHistory = (closed = false) => {
    setViewDir(2 >= view ? 1 : -1)
    setHistoryClosed(closed)
    setView(2)
    setMessage('')
    window.scrollTo(0, 0)
  }
  const openProduct = (id: number) => { setProductId(id); go(1) }
  const record = (id?: number, accountId?: number) => setDrawer({ type: 'trade', seed: { productId: id, accountId } })
  const nav = (mobile: boolean) => tabs.map((item, index) => {
    const active = view === index
    return (
      <button
        key={item.title}
        type="button"
        aria-label={mobile ? item.short : item.title}
        aria-current={active ? 'page' : undefined}
        onClick={() => go(index)}
      >
        {active && (
          <motion.span
            layoutId={mobile ? 'mobile-nav-pill' : 'sidebar-nav-pill'}
            className="nav-pill"
            transition={SPRING_PILL}
            aria-hidden="true"
          />
        )}
        <span className="nav-content">
          <AppIcon name={item.icon} tier="lg" />
          <span>{mobile ? item.short : item.title}</span>
        </span>
      </button>
    )
  })
  const actionDrawerOpen = Boolean((owner || drawer?.type === 'ledger') && drawer && drawer.type !== 'alerts')
  const actionDrawerTitle = drawer && drawer.type !== 'alerts'
    ? (drawer.type === 'trade' && drawer.seed.trade ? '更正交易' : titles[drawer.type])
    : ''

  return <div className="layout">
    <aside className="sidebar">
      <div className="brand"><BrandMark /><div>维序<small>Vestio</small></div></div>
      <nav aria-label="主导航">{nav(false)}</nav>
    </aside>
    <div className="workspace">
      <header className="topbar"><div className="top-inner">
        <div className="actions">
          <span className="mobile-brand"><BrandMark compact /><span>维序<small>Vestio</small></span></span>
          <select className="ledger-switch" aria-label="切换账本" value={family ? 'family' : ledger?.id ?? ''} onChange={e => {
            selectLedger(e.target.value === 'family' ? 'family' : Number(e.target.value))
          }}>
            {!ledgers.data && <option value="">正在加载账本…</option>}
            {ledgers.data?.map(l => <option key={l.id} value={l.id}>{l.name}{l.role === 'viewer' ? '（只读）' : ''}</option>)}
            <option value="family">家庭总览</option>
          </select>{readonly && <span className="badge info">只读</span>}
        </div>
        <div className="actions top-actions">
          {(view !== 0 || !report.data) && (
            <button type="button" className="icon-btn" aria-pressed={hidden} onClick={toggleHidden}>
              <AppIcon name={hidden ? 'eye' : 'eyeOff'} tier="sm" />
              <span>{hidden ? '显示金额' : '隐藏金额'}</span>
            </button>
          )}
          <button type="button" className="icon-btn" onClick={() => setDrawer({ type: 'alerts' })} title="提示中心">
            <AppIcon name="bell" tier="sm" />
            <span>提示</span>
            {!!alerts.visible.length && (
              <motion.span
                key={alerts.visible.length}
                initial={{ scale: 0.72 }}
                animate={{ scale: 1 }}
                transition={SPRING_PILL}
                className="badge warn"
              >
                {alerts.visible.length}
              </motion.span>
            )}
          </button>
        </div>
      </div></header>
      <main>
        <div className="split page-heading"><h1>{tabs[view].title}</h1>{owner && view < 3 && <div className={'actions' + (view === 0 ? ' heading-pair' : '')}>
          <AddMenu key={context + ':' + view} canRecord={canRecord} onSelect={action => {
            if (action === 'trade') record()
            else setDrawer({ type: action })
          }} />
          {view === 0 && (
            <button type="button" className="icon-btn" onClick={startValuation} disabled={busy} aria-busy={busy}>
              <AppIcon name="refresh" tier="sm" className={busy ? 'spin' : undefined} />
              <span>{busy ? '估值中…' : '估值'}</span>
            </button>
          )}
        </div>}</div>
        {readonly && <Banner tone="info">{family ? '家庭总览 · 汇总本人及获授权的账本，当前为只读视角。' : '家人账本 · 你拥有只读查看权限。'}</Banner>}
        {message && <Banner tone="info" role="status">{message}</Banner>}
        {error && <Banner tone="error" role="alert">{error} <button type="button" onClick={() => setVersion(v => v + 1)}>刷新</button></Banner>}
        {!report.data && !error && <p role="status">正在加载账本…</p>}
        <motion.div
          key={view + ':' + String(context)}
          initial={{ opacity: 0, y: viewDir * 6 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.18, ease: EASE_QUINT }}
          style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr)', gap: 12, minWidth: 0 }}
        >
          {view === 0 && owner && report.data?.positions.length === 0 && !report.data.closed_positions?.length && <section className="panel">
            <h2>开始记录资产</h2>
            <div className="actions">
              <button className="primary" disabled={!canRecord} onClick={() => {
                if (!accounts.length) setDrawer({ type: 'account' })
                else if (!products.data?.length) setDrawer({ type: 'product' })
                else setDrawer({ type: 'trade', seed: { kind: 'opening' } })
              }}>录入第一笔期初持仓</button>
              <button onClick={() => setDrawer({ type: 'account' })}>添加投资账户</button>
              <button onClick={() => { setGroup(3); go(4) }}>填写家人邀请码</button>
            </div>
          </section>}
          {view === 0 && report.data && <Overview key={context} report={report.data} accounts={accounts} hidden={hidden} toggleHidden={toggleHidden}
            history={() => openHistory(true)} open={openProduct} update={canRecord ? record : undefined}>
            {!hidden && <Performance {...{ client, path, version }} />}
          </Overview>}
          {view === 1 && report.data && <Detail client={client} version={version} positions={report.data.positions} closedPositions={report.data.closed_positions ?? []} selected={productId} select={setProductId}
            hidden={hidden} record={canRecord ? record : undefined} />}
          {view === 2 && accountReady && ledgers.data && <Trades report={report.data} open={openProduct} initialClosed={historyClosed} key={context + ':' + String(historyClosed)} client={client} ledgers={scopedLedgers} accounts={accounts}
            products={products.data ?? []} owner={canRecord} hidden={hidden} version={version}
            edit={trade => setDrawer({ type: 'trade', seed: { trade } })} remove={trade => setDrawer({ type: 'delete', trade })} />}
          {view === 3 && <MoneyDesk key={context} {...{ client, path, accounts, owner, hidden, version, done }} products={products.data ?? []} />}
          {view === 4 && <section className="preferences">
            <nav aria-label="设置分类">{groups.map(([title, description, icon], i) => {
              const active = group === i
              return (
                <button key={title} type="button" aria-pressed={active} onClick={() => { setGroup(i); setMessage('') }}>
                  {active && <motion.span layoutId="pref-group-pill" className="pref-pill" transition={SPRING_PILL} aria-hidden="true" />}
                  <span className="pref-content">
                    <AppIcon name={icon} tier="sm" />
                    <span className="pref-text">{title}<small>{description}</small></span>
                  </span>
                </button>
              )
            })}</nav>
            <motion.div
              className="panel options"
              key={group}
              initial={{ opacity: 0, y: 5 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 0.16, ease: EASE_QUINT }}
            >
              <div className="split"><h2>{groups[group][0]}</h2><small>{group < 2 ? auth.username : group === 5 ? '服务器' : family ? '家庭总览' : ledger?.name}</small></div>
              {group === 0 && <div className="settings">{settings}
                <label>金额和份额<select value={hidden ? 'hidden' : 'visible'} onChange={toggleHidden}>
                  <option value="visible">显示</option><option value="hidden">隐藏</option></select></label>
                {['wealth.layout', 'wealth.historyLayout'].map((key, i) => <label key={key}>{i ? '交易历史' : '持仓'}默认布局（桌面）
                  <select defaultValue={localStorage.getItem(key) ?? 'cards'} onChange={e => localStorage.setItem(key, e.target.value)}>
                    <option value="cards">卡片</option><option value="table">紧凑对账表</option>
                  </select></label>)}
                <div className="split"><span>估值提示 · 已忽略 {alerts.ignored} 项</span><button disabled={!alerts.ignored} onClick={alerts.restore}>恢复提示</button></div>
              </div>}
              {group === 2 && <>
                <div className="actions">
                  <button onClick={() => setDrawer({ type: 'ledger' })}>创建账本</button>
                  {owner && <><button onClick={() => setDrawer({ type: 'account' })}>新增投资账户</button>
                  <button onClick={() => setDrawer({ type: 'product' })}>登记标的</button></>}
                </div>
                <MaintenanceTools key={context} {...{ client, accounts, done, owner, version }} ledgers={ledgers.data ?? []} ledger={family ? undefined : ledger}
                  selectLedger={id => selectLedger(id)} />
              </>}
              {(group === 3 || group === 4) && <Family dataOnly={group === 4} openImport={openImport} key={context} client={client} ledger={family ? undefined : ledger} owner={owner} accounts={accounts}
                shared={ledgers.data?.filter(l => l.role === 'viewer') ?? []}
                selectLedger={id => { selectLedger(id); go(0) }}
                onRedeem={id => { setLedgerId(id); done('已获得账本访问权限') }} />}
              {[1, 4, 5].includes(group) && <Security key={String(context) + version} group={group} client={client} path={owner ? path : ''} signOut={signOut} />}
              {group === 1 && logout}
            </motion.div>
          </section>}
        </motion.div>
      </main>
    </div>
    <nav className="mobile-nav" aria-label="移动端导航">{nav(true)}</nav>
    <AnimatedDialog open={drawer?.type === 'alerts'} title="提示中心" close={close}>
      {report.data ? <AlertCenter alerts={alerts} open={id => { close(); openProduct(id) }} /> :
        <p>{report.error ?? '正在加载估值提示…'}</p>}
    </AnimatedDialog>
    <AnimatedDialog open={actionDrawerOpen} locked={committing} wide={drawer?.type === 'import'} title={actionDrawerTitle} close={close}>
      {drawer?.type === 'import' && <ImportTrades client={client} path={path} hidden={hidden} done={done} setCommitting={setCommitting} />}
      {drawer?.type === 'trade' && report.data && <TradeForm client={client} path={path} accounts={accounts.filter(a => !a.archived)} products={products.data ?? []} seed={drawer.seed} report={report.data} hidden={hidden}
        onDone={() => done(drawer.seed.trade ? '交易已更正' : '交易已保存')} />}
      {drawer?.type === 'delete' && <Form label="确认删除" onSave={async () => {
        await client.request(path + '/trades/' + drawer.trade.id + '?revision=' + encodeURIComponent(drawer.trade.recorded_at), 'DELETE'); done('交易已删除')
      }}><p>删除 {drawer.trade.date} 的{tradeLabels[drawer.trade.kind]}记录？系统将重算之后的持仓与盈亏。</p></Form>}
      {(drawer?.type === 'account' || drawer?.type === 'product' || drawer?.type === 'ledger') &&
        <Maintenance client={client} path={path} mode={drawer.type} onDone={id => {
          if (id !== undefined) selectLedger(id)
          done(drawer.type === 'ledger' ? '账本已创建' : drawer.type === 'account' ? '账户已创建' : '标的已登记')
        }} />}
    </AnimatedDialog>
  </div>
}

createRoot(document.getElementById('root')!).render(<App />)
