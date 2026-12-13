import { AnimatePresence, MotionConfig, motion, useReducedMotion } from 'motion/react'
import { Performance } from './performance'
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import { ledgerPath, makeClient, type Account, type Auth, type Ledger, type Portfolio, type Product, type Trade } from './api'
import { Form, Maintenance, TradeForm, type TradeSeed } from './forms'
import { Authentication, Family, Trades, useResource } from './pages'
import { runValuation } from './valuation'
import { AlertCenter, useAlerts, Detail, Overview } from './portfolio'
import { errorText, money, numberText, tradeLabels } from './format'
import { ImportTrades } from './import-trades'
import { Security } from './security'
import { MoneyDesk, MaintenanceTools } from './funds'
import { AppIcon, BrandMark, type IconName } from './icons'
import { AnimatedDialog, Banner, ConfirmDialog, EASE_EXIT, IconSwap, QuietSkeleton, SpinIcon, SPRING_SWITCH, TRANSITION_ENTER, TRANSITION_MICRO, TRANSITION_SWITCH, useMediaQuery } from './motion-primitives'
import './style.css'

const tabs = [
  { title: '资产总览', short: '资产', icon: 'overview' },
  { title: '收益分析', short: '分析', icon: 'analysis' },
  { title: '标的详情', short: '核对', icon: 'verify' },
  { title: '交易历史', short: '历史', icon: 'history' },
  { title: '资金与对账', short: '资金', icon: 'funds' },
  { title: '设置', short: '设置', icon: 'settings' },
] as const satisfies readonly { title: string; short: string; icon: IconName }[]
type View = typeof tabs[number]['icon']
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
      <AppIcon name="plus" tier="sm" strokeWidth={2.1} className={'plus-icon' + (open ? ' open' : '')} />
      <span>新增</span>
    </button>
    <AnimatePresence>
      {open && (
        <motion.div
          className="action-menu"
          role="menu"
          aria-label="新增操作"
          initial={{ opacity: 0, scale: 0.96, y: -5 }}
          animate={{ opacity: 1, scale: 1, y: 0, transition: TRANSITION_SWITCH }}
          exit={{ opacity: 0, scale: 0.97, y: -4, transition: { duration: 0.11, ease: EASE_EXIT } }}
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
  const prevTheme = useRef(theme)
  useEffect(() => {
    const root = document.documentElement
    const themeChanged = prevTheme.current !== theme
    prevTheme.current = theme
    let timer: number | undefined
    if (themeChanged) {
      root.classList.add('theme-transition')
      timer = window.setTimeout(() => root.classList.remove('theme-transition'), 200)
    }
    root.dataset.theme = theme
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content',
      getComputedStyle(root).getPropertyValue('--canvas').trim())
    return () => { if (timer) window.clearTimeout(timer) }
  }, [theme])
  useEffect(() => {
    document.documentElement.dataset.pnlScheme = scheme
  }, [scheme])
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
  const [confirmLogout, setConfirmLogout] = useState(false)
  const client = useMemo(() => makeClient(auth?.access_token, unauthorized), [auth?.access_token, unauthorized])
  return (
    <MotionConfig reducedMotion="user">
      {!auth ? (
        <Authentication client={client} notice={notice} onAuth={value => { setNotice(''); authenticate(value) }} />
      ) : (
        <>
          <Workspace key={auth.user_id} client={client} auth={auth} signOut={s => { setNotice(s); authenticate(null) }} hidden={privacy === 'hidden'}
            toggleHidden={() => setPrivacy(privacy === 'hidden' ? 'visible' : 'hidden')} settings={<>
              <label>主题<select value={theme} onChange={e => setTheme(e.target.value === 'dark' ? 'dark' : 'light')}><option value="light">浅色</option><option value="dark">暗色</option></select></label>
              <label>涨跌配色<select value={scheme} onChange={e => setScheme(e.target.value === 'us' ? 'us' : 'cn')}><option value="cn">红涨绿跌</option><option value="us">绿涨红跌</option></select></label>
            </>} logout={<button type="button" className="danger-subtle" onClick={() => setConfirmLogout(true)}>退出登录</button>} />
          <ConfirmDialog
            open={confirmLogout}
            title="退出当前登录？"
            message="退出后需要重新输入用户名和密码才能查看账本。"
            confirmLabel="确认退出"
            onCancel={() => setConfirmLogout(false)}
            onConfirm={() => {
              setConfirmLogout(false)
              setNotice(''); authenticate(null)
              void client.request('/auth/logout', 'POST').catch(() => {
                if (!readAuth()) setNotice('已清除本机登录，未能确认服务器会话已注销。')
              })
            }}
          />
        </>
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
  const [view, setView] = useState<View>('overview')
  const current = tabs.findIndex(tab => tab.icon === view)
  const [viewDir, setViewDir] = useState(1)
  const [transitionKind, setTransitionKind] = useState<'tab' | 'ledger'>('tab')
  const isMobile = useMediaQuery('(max-width: 767px)')
  const reduced = useReducedMotion()
  const [historyClosed, setHistoryClosed] = useState(false)
  const [ledgerId, setLedgerId] = useState<number | 'family' | null>(null)
  const [productId, setProductId] = useState<number | null>(null)
  const [valuationPending, setValuationPending] = useState(false)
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
      if (job.status === 'completed') setValuationPending(true)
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
  // A version change unmounts the editor and would discard its request ID.
  useEffect(() => {
    if (valuationPending && !drawer) {
      setValuationPending(false)
      setVersion(v => v + 1)
    }
  }, [valuationPending, drawer])
  const [committing, setCommitting] = useState(false)
  const [dirty, setDirty] = useState(false)
  const [confirmDiscard, setConfirmDiscard] = useState(false)
  const openImport = () => { setDirty(false); setDrawer({ type: 'import' }) }
  const titles = { import: '批量导入 · ' + ledger?.name, trade: '记一笔', account: '新增账户', product: '新增标的', delete: '删除交易', ledger: '新增账本' }
  const forceClose = () => { setDirty(false); setConfirmDiscard(false); setDrawer(null) }
  const close = () => {
    if (dirty && drawer && ['trade', 'account', 'product', 'ledger'].includes(drawer.type)) {
      setConfirmDiscard(true)
      return false
    }
    forceClose()
  }
  useEffect(() => {
    if (!message) return
    const timer = window.setTimeout(() => setMessage(''), 6000)
    return () => window.clearTimeout(timer)
  }, [message])
  function selectLedger(id: number | 'family') {
    setTransitionKind('ledger'); setLedgerId(id); setProductId(null); setMessage(''); forceClose(); window.scrollTo(0, 0)
  }
  const done = (status: string) => { setValuationPending(false); forceClose(); setVersion(v => v + 1); setMessage(status) }
  const go = (next: View, closed = false) => {
    setTransitionKind('tab')
    setViewDir(tabs.findIndex(tab => tab.icon === next) >= current ? 1 : -1)
    setHistoryClosed(closed)
    setView(next)
    setMessage('')
    window.scrollTo(0, 0)
  }
  const openProduct = (id: number) => { setProductId(id); go('verify') }
  const record = (id?: number, accountId?: number) => { setDirty(false); setDrawer({ type: 'trade', seed: { productId: id, accountId } }) }
  const ledgerNames = useMemo(() => Object.fromEntries((ledgers.data ?? []).map(l => [l.id, l.name])), [ledgers.data])
  const knownPlatforms = useMemo(() => [...new Set(accounts.map(a => a.platform))], [accounts])
  const showOnboarding = Boolean(view === 'overview' && owner && report.data?.positions.length === 0 && !report.data.closed_positions?.length)
  const nav = (mobile: boolean) => tabs.map(item => {
    const active = view === item.icon
    return (
      <button
        key={item.title}
        type="button"
        aria-label={mobile ? item.short : item.title}
        aria-current={active ? 'page' : undefined}
        onClick={() => go(item.icon)}
      >
        {active && (
          <motion.span
            layoutId={mobile ? 'mobile-nav-pill' : 'sidebar-nav-pill'}
            className="nav-pill"
            transition={SPRING_SWITCH}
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
          </select>
          <AnimatePresence initial={false}>
            {readonly && (
              <motion.span
                key="readonly-badge"
                className="badge info"
                initial={{ opacity: 0, scale: 0.9 }}
                animate={{ opacity: 1, scale: 1, transition: TRANSITION_MICRO }}
                exit={{ opacity: 0, scale: 0.9, transition: { duration: 0.09, ease: EASE_EXIT } }}
              >
                只读
              </motion.span>
            )}
          </AnimatePresence>
        </div>
        <div className="actions top-actions">
          <AnimatePresence initial={false}>
            {(view !== 'overview' || !report.data) && (
              <motion.button
                key="topbar-privacy"
                type="button"
                className="icon-btn"
                aria-pressed={hidden}
                onClick={toggleHidden}
                initial={{ opacity: 0, scale: 0.95 }}
                animate={{ opacity: 1, scale: 1, transition: TRANSITION_MICRO }}
                exit={{ opacity: 0, scale: 0.95, transition: { duration: 0.09, ease: EASE_EXIT } }}
              >
                <IconSwap name={hidden ? 'eye' : 'eyeOff'} tier="sm" />
                <span>{hidden ? '显示金额' : '隐藏金额'}</span>
              </motion.button>
            )}
          </AnimatePresence>
          <button type="button" className="icon-btn" onClick={() => setDrawer({ type: 'alerts' })} title="提示中心">
            <AppIcon name="bell" tier="sm" />
            <span>提示</span>
            <AnimatePresence initial={false}>
              {!!alerts.visible.length && (
                <motion.span
                  key="alert-badge"
                  initial={{ scale: 0.72, opacity: 0 }}
                  animate={{ scale: 1, opacity: 1, transition: SPRING_SWITCH }}
                  exit={{ scale: 0.72, opacity: 0, transition: { duration: 0.1, ease: EASE_EXIT } }}
                  className="badge warn"
                >
                  <motion.span
                    key={alerts.visible.length}
                    className="alert-badge-count"
                    initial={reduced ? { opacity: 0 } : { opacity: 0, y: -4 }}
                    animate={{ opacity: 1, y: 0 }}
                    transition={TRANSITION_MICRO}
                  >
                    {alerts.visible.length}
                  </motion.span>
                </motion.span>
              )}
            </AnimatePresence>
          </button>
        </div>
      </div></header>
      <main>
        <div className="split page-heading"><h1>{tabs[current].title}</h1>{owner && ['overview', 'verify', 'history', 'analysis'].includes(view) && <div className={'actions' + (view === 'overview' ? ' heading-pair' : '')}>
          {view !== 'analysis' && <AddMenu key={context + ':' + view} canRecord={canRecord} onSelect={action => {
            if (action === 'trade') record()
            else setDrawer({ type: action })
          }} />}
          {(view === 'overview' || view === 'analysis') && (
            <button type="button" className="icon-btn" onClick={startValuation} disabled={busy} aria-busy={busy}>
              <SpinIcon spinning={busy} tier="sm" />
              <span>{busy ? '估值中…' : view === 'analysis' ? '刷新估值' : '估值'}</span>
            </button>
          )}
        </div>}</div>
        <AnimatePresence initial={false}>
          {readonly && <Banner key="readonly-banner" tone="info">{family ? '家庭总览 · 汇总本人及获授权的账本，当前为只读视角。' : '家人账本 · 你拥有只读查看权限。'}</Banner>}
          {message && <Banner key="status-banner" tone="info" role="status" onDismiss={() => setMessage('')}>{message}</Banner>}
          {error && <Banner key="error-banner" tone="error" role="alert">{error} <button type="button" onClick={() => setVersion(v => v + 1)}>刷新</button></Banner>}
        </AnimatePresence>
        {!report.data && !error && <QuietSkeleton label="正在加载账本…" lines={2} />}
        <div className="page-stage">
        <motion.div
          key={view + ':' + String(context)}
          initial={reduced || transitionKind === 'ledger'
            ? { opacity: 0 }
            : isMobile
              ? { opacity: 0, x: viewDir * 12 }
              : { opacity: 0, y: viewDir * 6 }}
          animate={{ opacity: 1, x: 0, y: 0 }}
          transition={transitionKind === 'ledger' ? TRANSITION_SWITCH : TRANSITION_ENTER}
          style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr)', gap: 12, minWidth: 0 }}
        >
          {showOnboarding && <section className="panel">
            <h2>开始记录资产</h2>
            <p className="muted">按以下步骤完成初始化，或者直接通过 Excel 批量导入（会自动建账户和标的）。</p>
            <div className="onboarding-steps">
              <div className={'onboarding-step' + (accounts.length > 0 ? ' done' : '')}>
                <div>
                  <strong>{accounts.length > 0 ? '✓ 1. 已添加投资账户' : '1. 添加投资账户'}</strong>
                  <small>{accounts.length > 0 ? `已建 ${accounts.length} 个账户` : '例如长桥证券、IBKR、支付宝'}</small>
                </div>
                <button type="button" className={!accounts.length ? 'primary' : undefined} onClick={() => { setDirty(false); setDrawer({ type: 'account' }) }}>
                  {accounts.length > 0 ? '再添一个' : '添加投资账户'}
                </button>
              </div>
              <div className={'onboarding-step' + ((products.data?.length ?? 0) > 0 ? ' done' : '')}>
                <div>
                  <strong>{(products.data?.length ?? 0) > 0 ? '✓ 2. 已登记标的' : '2. 登记标的'}</strong>
                  <small>{(products.data?.length ?? 0) > 0 ? `已登记 ${products.data?.length} 个标的` : '支持美股、港股、公募、QDII 与货币基金'}</small>
                </div>
                <button type="button" className={accounts.length > 0 && !(products.data?.length) ? 'primary' : undefined} onClick={() => { setDirty(false); setDrawer({ type: 'product' }) }}>
                  {(products.data?.length ?? 0) > 0 ? '再登记一个' : '登记标的'}
                </button>
              </div>
              <div className="onboarding-step">
                <div>
                  <strong>3. 录入首笔持仓</strong>
                  <small>手工录入期初持仓，或直接用 Excel 批量导入</small>
                </div>
                <div className="actions">
                  <button type="button" className={accounts.length > 0 && (products.data?.length ?? 0) > 0 ? 'primary' : undefined} disabled={!canRecord} onClick={() => {
                    setDirty(false)
                    if (!accounts.length) setDrawer({ type: 'account' })
                    else if (!products.data?.length) setDrawer({ type: 'product' })
                    else setDrawer({ type: 'trade', seed: { kind: 'opening' } })
                  }}>录入第一笔期初持仓</button>
                  <button type="button" onClick={openImport}>批量导入</button>
                </div>
              </div>
            </div>
            <div className="actions">
              <button type="button" className="link" onClick={() => { setGroup(3); go('settings') }}>想查看家人账本？填写家人邀请码</button>
            </div>
          </section>}
          {view === 'overview' && report.data && <Overview key={context} report={report.data} accounts={accounts} hidden={hidden} toggleHidden={toggleHidden}
            history={() => go('history', true)} open={openProduct} update={canRecord ? record : undefined} hideEmptyHoldings={showOnboarding} />}
          {view === 'analysis' && report.data && (hidden
            ? <div className="panel empty">
                <p>已隐藏收益分析，保护屏幕隐私。</p>
                <div className="actions"><button type="button" className="primary" onClick={toggleHidden}>立即查看分析</button></div>
              </div>
            : <Performance {...{ client, path, version }} />)}
          {view === 'verify' && report.data && <Detail client={client} version={version} positions={report.data.positions} closedPositions={report.data.closed_positions ?? []} selected={productId} select={setProductId}
            hidden={hidden} record={canRecord ? record : undefined} ledgerNames={ledgerNames} showLedger={family} />}
          {view === 'history' && accountReady && ledgers.data && <Trades report={report.data} open={openProduct} initialClosed={historyClosed} key={context + ':' + String(historyClosed)} client={client} ledgers={scopedLedgers} accounts={accounts}
            products={products.data ?? []} owner={canRecord} hidden={hidden} version={version}
            onRecord={canRecord ? () => record() : undefined} onImport={owner ? openImport : undefined}
            edit={trade => { setDirty(false); setDrawer({ type: 'trade', seed: { trade } }) }} remove={trade => { setDirty(false); setDrawer({ type: 'delete', trade }) }} />}
          {view === 'funds' && <MoneyDesk key={context} {...{ client, path, accounts, owner, hidden, version, done }} products={products.data ?? []} />}
          {view === 'settings' && <section className="preferences">
            <nav aria-label="设置分类">{groups.map(([title, description, icon], i) => {
              const active = group === i
              return (
                <button key={title} type="button" aria-pressed={active} onClick={() => { setGroup(i); setMessage('') }}>
                  {active && <motion.span layoutId="pref-group-pill" className="pref-pill" transition={SPRING_SWITCH} aria-hidden="true" />}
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
              initial={reduced ? { opacity: 0 } : { opacity: 0, y: 5 }}
              animate={{ opacity: 1, y: 0 }}
              transition={TRANSITION_SWITCH}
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
                  <button onClick={() => { setDirty(false); setDrawer({ type: 'ledger' }) }}>创建账本</button>
                  {owner && <><button onClick={() => { setDirty(false); setDrawer({ type: 'account' }) }}>新增投资账户</button>
                  <button onClick={() => { setDirty(false); setDrawer({ type: 'product' }) }}>登记标的</button></>}
                </div>
                <MaintenanceTools key={context} {...{ client, accounts, done, owner, version }} ledgers={ledgers.data ?? []} ledger={family ? undefined : ledger}
                  selectLedger={id => selectLedger(id)} />
              </>}
              {(group === 3 || group === 4) && <Family dataOnly={group === 4} openImport={openImport} key={context} client={client} ledger={family ? undefined : ledger} owner={owner} accounts={accounts}
                shared={ledgers.data?.filter(l => l.role === 'viewer') ?? []}
                selectLedger={id => { selectLedger(id); go('overview') }}
                onRedeem={id => { setLedgerId(id); done('已获得账本访问权限') }} />}
              {[1, 4, 5].includes(group) && <Security key={String(context) + version} group={group} client={client} path={owner ? path : ''} signOut={signOut} />}
              {group === 1 && logout}
            </motion.div>
          </section>}
        </motion.div>
        </div>
      </main>
    </div>
    <nav className="mobile-nav" aria-label="移动端导航">{nav(true)}</nav>
    <AnimatedDialog open={drawer?.type === 'alerts'} title="提示中心" close={forceClose}>
      {report.data ? <AlertCenter alerts={alerts} open={id => { forceClose(); openProduct(id) }}
        onValuate={owner ? () => { forceClose(); void startValuation() } : undefined} valuing={busy} /> :
        <p>{report.error ?? '正在加载估值提示…'}</p>}
    </AnimatedDialog>
    <AnimatedDialog open={actionDrawerOpen} locked={committing} wide={drawer?.type === 'import'} title={actionDrawerTitle} close={close}>
      {drawer?.type === 'import' && <ImportTrades client={client} path={path} hidden={hidden} done={done} setCommitting={setCommitting} />}
      {drawer?.type === 'trade' && report.data && <TradeForm client={client} path={path} accounts={accounts.filter(a => !a.archived)} products={products.data ?? []} seed={drawer.seed} report={report.data} hidden={hidden}
        onBusy={setCommitting} onDirty={setDirty} onDone={() => done(drawer.seed.trade ? '交易已更正' : '交易已保存')} />}
      {drawer?.type === 'delete' && (() => {
        const t = drawer.trade
        const p = products.data?.find(item => item.id === t.product_id)
        const a = accounts.find(item => item.id === t.account_id)
        return <Form onBusy={setCommitting} label="确认删除" variant="danger" onSave={async () => {
          await client.request(path + '/trades/' + t.id + '?revision=' + encodeURIComponent(t.recorded_at), 'DELETE'); done('交易已删除')
        }}>
          <div className="delete-summary">
            <strong>{tradeLabels[t.kind]} · {p ? `${p.name}（${p.code}）` : `标的 #${t.product_id}`}</strong>
            <small>{t.date} · {a ? `${a.platform} / ${a.name}` : `账户 #${t.account_id}`}</small>
            {t.quantity != null && <span>份额：{numberText(t.quantity, hidden)} 份</span>}
            {t.kind === 'money_update' && t.balance != null && <span>平台余额：{money(t.balance, hidden, t.currency)}</span>}
            {t.kind !== 'money_update' && (t.cash ?? t.amount) != null && <span>原币金额：{money(t.cash ?? t.amount, hidden, t.currency)}</span>}
            {t.ratio != null && <span>拆股比例：{numberText(t.ratio, hidden)} 倍</span>}
          </div>
          <p className="muted">删除后不可撤销，系统将从 {t.date} 起自动重算该账户此标的的成本批次、盈亏与每日快照。</p>
        </Form>
      })()}
      {(drawer?.type === 'account' || drawer?.type === 'product' || drawer?.type === 'ledger') &&
        <Maintenance client={client} path={path} mode={drawer.type} platforms={knownPlatforms} onBusy={setCommitting} onDirty={setDirty} onDone={id => {
          if (id !== undefined) selectLedger(id)
          done(drawer.type === 'ledger' ? '账本已创建' : drawer.type === 'account' ? '账户已创建' : '标的已登记')
        }} />}
    </AnimatedDialog>
    <ConfirmDialog
      open={confirmDiscard}
      title="放弃未保存的编辑？"
      message="当前表单中还有已填写但未保存的内容，关闭后将丢失。"
      confirmLabel="放弃并关闭"
      onCancel={() => setConfirmDiscard(false)}
      onConfirm={forceClose}
    />
  </div>
}

createRoot(document.getElementById('root')!).render(<App />)
