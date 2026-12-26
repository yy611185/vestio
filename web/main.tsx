import './style.css'
import { CustomSelect, labelOptions } from './select'
import { AnimatePresence, MotionConfig, motion, useReducedMotion } from 'motion/react'
import { Performance } from './performance'
import { Component, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import { ApiError, ledgerPath, makeClient, type Account, type Auth, type Ledger, type Portfolio, type Product, type Trade } from './api'
import { Form, Maintenance, TradeForm, type TradeSeed } from './forms'
import { Authentication, Family, Trades, useResource } from './pages'
import { runValuation } from './valuation'
import { AlertCenter, useAlerts, Detail, Status } from './portfolio'
import { Overview, type OverviewSnapshot } from './overview'
import { errorText, money, numberText, tradeLabels } from './format'
import { ImportTrades, type UncertainImport } from './import-trades'
import { Security } from './security'
import { FundsForm, MoneyDesk, MaintenanceTools, type PendingFundsEntry } from './funds'
import { AppIcon, BrandMark, type IconName } from './icons'
import { ActionLabel, AnimatedDialog, Segmented, Banner, ConfirmDialog, EASE_EXIT, IconSwap, QuietSkeleton, SpinIcon, SPRING_SWITCH, TRANSITION_ENTER, TRANSITION_MICRO, TRANSITION_SWITCH, useMediaQuery } from './motion-primitives'

class ErrorBoundary extends Component<{ children: ReactNode }, { error: Error | null }> {
  state: { error: Error | null } = { error: null }
  static getDerivedStateFromError(error: Error) { return { error } }
  render() {
    if (!this.state.error) return this.props.children
    return (
      <main className="auth">
        <section className="panel auth-card">
          <BrandMark />
          <h1>页面遇到异常</h1>
          <p className="muted">{errorText(this.state.error)}</p>
          <div className="actions">
            <button type="button" className="primary" onClick={() => window.location.reload()}>刷新页面</button>
          </div>
        </section>
      </main>
    )
  }
}

const tabs = [
  { title: '总览', icon: 'overview' },
  { title: '收益', icon: 'analysis' },
  { title: '财务', icon: 'funds' },
  { title: '设置', icon: 'settings' },
] as const
const financeTabs = [
  { label: '交易', value: 'history', icon: 'history' },
  { label: '现金', value: 'funds', icon: 'wallet' },
  { label: '对账', value: 'checks', icon: 'verify' },
] as const
type FinanceView = typeof financeTabs[number]['value']
type View = typeof tabs[number]['icon'] | FinanceView | 'verify'
const topTab = (view: View) => view === 'history' || view === 'checks' ? 'funds' : view
type Drawer = { type: 'alerts' | 'fundEntry' | 'import' | 'ledger' | 'account' | 'product' } | { type: 'trade' | 'money'; seed: TradeSeed } | { type: 'delete'; trade: Trade }
const readAuth = (): Auth | null => {
  try { const auth = JSON.parse(sessionStorage.getItem('wealth.auth') ?? 'null'); return auth?.access_token ? auth : null }
  catch { return null }
}
function usePreference<T extends string>(key: string, fallback: T, alternative: T) {
  const [value, set] = useState<T>(() => localStorage.getItem(key) === alternative ? alternative : fallback)
  useEffect(() => { localStorage.setItem(key, value) }, [key, value])
  return [value, set] as const
}

const creationActions = ['trade', 'import', 'product', 'account', 'ledger'] as const
type Creation = typeof creationActions[number] | 'fundEntry' | 'money'
const creationTitles = { fundEntry: '资金', money: '货基余额', trade: '记一笔', import: '批量导入', product: '新增标的', account: '新增账户', ledger: '新增账本' }

function AddMenu({ canRecord, onSelect, mobile }: {
  mobile: boolean; canRecord: boolean; onSelect: (action: Creation) => void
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
  const pick = (action: Creation) => {
    trigger.current?.focus()
    setOpen(false)
    onSelect(action)
  }
  const entries: ({ action: Creation; icon: IconName; subtitle: string; disabled?: boolean } | 'divider')[] = [
    { action: 'trade', icon: 'penLine', subtitle: '买入、卖出、分红或货基更新', disabled: !canRecord },
    { action: 'import', icon: 'fileUp', subtitle: '通过 Excel 模板导入交易' },
    'divider',
    { action: 'product', icon: 'candlestick', subtitle: '美股、港股、基金或货基' },
    { action: 'account', icon: 'building', subtitle: '添加券商或基金平台账户' },
    { action: 'ledger', icon: 'folderPlus', subtitle: '创建独立投资账本' },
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
    {!mobile && <button type="button" className="primary icon-btn new-entry" aria-label="＋ 新增" disabled={!canRecord}
      onClick={() => { setOpen(false); onSelect('trade') }}>
      <AppIcon name="plus" tier="md" />新增
    </button>}
    <button ref={trigger} type="button" className="primary icon-btn new-more" aria-label="更多新增操作" title="更多新增操作"
      aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen(v => !v)}>
      {mobile ? <AppIcon name="more" tier="lg" /> : <AppIcon name="chevronDown" tier="xs" className={'chevron' + (open ? ' open' : '')} />}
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
                  <strong>{creationTitles[entry.action]}</strong>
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
    setConfirmLogout(false)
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
              <div className="split">外观主题
                <Segmented<'light' | 'dark'> ariaLabel="外观主题" value={theme} onChange={setTheme}
                  options={[{ value: 'light', label: '浅色' }, { value: 'dark', label: '暗色' }]} />
              </div>
              <div className="split">涨跌配色
                <Segmented<'cn' | 'us'> ariaLabel="涨跌配色" value={scheme} onChange={setScheme}
                  options={[{ value: 'cn', label: '红涨绿跌' }, { value: 'us', label: '绿涨红跌' }]} />
              </div>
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
  const overviewRef = useRef<OverviewSnapshot | null>(null)
  const origin = useRef<{ view: View; scroll: number }>({ view: 'overview', scroll: 0 })
  const activeTab = topTab(view === 'verify' ? origin.current.view : view)
  const current = tabs.findIndex(tab => tab.icon === activeTab)
  const financial = view === 'history' || view === 'funds' || view === 'checks'
  const keepHistory = view === 'verify' && origin.current.view === 'history'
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
  const [messageTone, setMessageTone] = useState<'info' | 'error'>('info')
  const ledgers = useResource<Ledger[]>(client, '/ledgers', version)
  const products = useResource<Product[]>(client, '/products', version)
  const ledger = ledgers.data?.find(l => l.id === ledgerId) ?? ledgers.data?.find(l => l.role === 'owner') ?? ledgers.data?.[0]
  const family = ledgerId === 'family'
  const path = family ? '/family' : !ledger ? '' : ledgerPath(ledger.id)
  const report = useResource<Portfolio>(client, family ? '/family/portfolio' : path ? path + '/portfolio' : null, version)
  const scopedLedgers = family ? ledgers.data ?? [] : ledger ? [ledger] : []
  const accountKey = scopedLedgers.map(l => l.id).join(',')
  const [accountState, setAccountState] = useState<{ key: string; version: number; rows?: Account[]; error?: string }>()
  const currentAccounts = accountState?.key === accountKey ? accountState : undefined
  useEffect(() => {
    const controller = new AbortController()
    Promise.all(accountKey.split(',').filter(Boolean).map(id => client.request<Account[]>(ledgerPath(Number(id)) + '/accounts', 'GET', undefined, controller.signal))).then(groups => {
      if (!controller.signal.aborted) setAccountState({ key: accountKey, version, rows: groups.flat() })
    }).catch(error => { if (!controller.signal.aborted) setAccountState(prev => ({ key: accountKey, version, rows: prev?.key === accountKey ? prev.rows : undefined, error: errorText(error) })) })
    return () => controller.abort()
  }, [client, accountKey, version])
  const accounts = currentAccounts?.rows ?? []
  const owner = !family && ledger?.role === 'owner' && report.data?.role === 'owner'
  const accountReady = !!currentAccounts?.rows
  const canRecord = owner && accountReady && !!products.data
  const readonly = family || ledger?.role === 'viewer' || report.data?.role === 'viewer'
  const context = family ? 'family' : ledger?.id
  const alerts = useAlerts(report.data, auth.user_id + ':' + context)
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
      setMessageTone(job.status === 'failed' ? 'error' : 'info')
      setMessage(job.message)
      if (job.status === 'completed') setValuationPending(true)
    } catch (error) {
      if (activeJob.current === controller) {
        setMessageTone('error')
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
  const [pending, setPending] = useState<Creation | 'close' | null>(null)
  const [uncertainImports, setUncertainImports] = useState<Record<string, UncertainImport>>({})
  const [pendingFunds, setPendingFunds] = useState<Record<string, PendingFundsEntry>>({})
  const currentPathRef = useRef(path)
  currentPathRef.current = path
  const currentUncertainImport = path ? uncertainImports[path] : undefined
  async function submitFundsForPath(originPath: string, entry: PendingFundsEntry) {
    setPendingFunds(prev => ({ ...prev, [originPath]: { ...entry, inFlight: true, error: '' } }))
    try {
      await client.request(originPath + (entry.mode === 'checks' ? '/checks' : '/funds') + '?request_id=' + entry.requestId, 'POST', entry.body)
      setPendingFunds(prev => {
        if (prev[originPath]?.requestId !== entry.requestId) return prev
        const copy = { ...prev }
        delete copy[originPath]
        return copy
      })
      setVersion(v => v + 1)
      if (currentPathRef.current === originPath) {
        setMessageTone('info')
        setDrawer(prev => prev?.type === 'fundEntry' ? null : prev)
        setMessage(entry.mode === 'checks' ? '对账结果已保存' : '资金流水已保存')
      }
    } catch (e) {
      const definitive = e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 408 && e.status !== 429
      if (definitive) {
        setPendingFunds(prev => {
          if (prev[originPath]?.requestId !== entry.requestId) return prev
          const copy = { ...prev }
          delete copy[originPath]
          return copy
        })
        throw e
      }
      setPendingFunds(prev => {
        if (prev[originPath]?.requestId !== entry.requestId) return prev
        return {
          ...prev,
          [originPath]: {
            ...entry,
            inFlight: false,
            error: errorText(e) + '。结果未确认，已锁定原请求编号与内容。请直接点击「重试原请求」；若放弃，请先前往财务核对流水避免重复入账。',
          },
        }
      })
    }
  }
  const lastActionDrawer = useRef<Drawer | null>(null)
  if (drawer && drawer.type !== 'alerts') lastActionDrawer.current = drawer
  const openImport = () => changeAction('import')
  const forceClose = () => { setDirty(false); setPending(null); setDrawer(null) }
  function changeAction(next: Creation | 'close', discard = false) {
    if (committing || next === drawer?.type) return
    if (next !== 'close' && ((!owner && next !== 'ledger') || (['trade', 'money', 'fundEntry'].includes(next) && !canRecord))) return
    const leavingUncertainImport = drawer?.type === 'import' && Boolean(currentUncertainImport)
    if ((dirty || leavingUncertainImport) && !discard) {
      setPending(next)
      return false
    }
    if (next === 'close') return forceClose()
    setPending(null)
    setDirty(false)
    setDrawer(next === 'trade' || next === 'money' ? { type: next, seed: next === 'money' ? { kind: 'money_update' } : {} } : { type: next })
  }
  useEffect(() => {
    if (!message || messageTone === 'error') return
    const timer = window.setTimeout(() => setMessage(''), 6000)
    return () => window.clearTimeout(timer)
  }, [message, messageTone])
  function selectLedger(id: number | 'family') {
    overviewRef.current = null
    origin.current.scroll = 0
    setTransitionKind('ledger'); setLedgerId(id); setProductId(null); setMessage(''); setMessageTone('info'); forceClose(); window.scrollTo(0, 0)
  }
  const done = (status: string) => { setValuationPending(false); forceClose(); setVersion(v => v + 1); setMessageTone('info'); setMessage(status) }
  const go = (next: View, closed = false) => {
    if (next !== 'verify' && next !== 'overview') overviewRef.current = null
    setTransitionKind('tab')
    setViewDir(tabs.findIndex(tab => tab.icon === topTab(next)) >= current ? 1 : -1)
    if (next !== 'verify') setHistoryClosed(closed)
    setView(next)
    setMessage('')
    window.scrollTo(0, 0)
  }
  const openProduct = (id: number | null) => {
    if (view !== 'verify') origin.current = { view, scroll: window.scrollY }
    setProductId(id)
    go('verify')
  }
  const backToList = () => {
    go(origin.current.view, historyClosed)
    requestAnimationFrame(() => window.scrollTo(0, origin.current.scroll))
  }
  const record = (id?: number, accountId?: number) => {
    const moneyFund = products.data?.find(product => product.id === id)?.kind === 'money'
    setDirty(false)
    setDrawer({ type: moneyFund ? 'money' : 'trade', seed: { productId: id, accountId, kind: moneyFund ? 'money_update' : undefined } })
  }
  const ledgerNames = useMemo(() => Object.fromEntries((ledgers.data ?? []).map(l => [l.id, l.name])), [ledgers.data])
  // The product API is global. Only associate observed positions and registrations with this ledger.
  const [registered, setRegistered] = useState<Record<string, number[]>>({})
  const ledgerProducts = () => {
    const ids = new Set(registered[path])
    report.data?.positions.forEach(p => ids.add(p.product_id))
    report.data?.closed_positions?.forEach(p => ids.add(p.product_id))
    return products.data?.filter(p => ids.has(p.id)) ?? []
  }
  const showOnboarding = Boolean(view === 'overview' && owner && report.data?.positions.length === 0 && !report.data.closed_positions?.length)
  const nav = (mobile: boolean) => tabs.map(item => {
    const active = activeTab === item.icon
    return <button key={item.icon} type="button" aria-current={active ? 'page' : undefined}
      onClick={() => go(item.icon === 'funds' ? 'history' : item.icon)}>
      {active && <motion.span layoutId={mobile ? 'mobile-nav-pill' : 'top-nav-pill'} className="nav-pill" transition={SPRING_SWITCH} aria-hidden="true" />}
      <span className="nav-content"><AppIcon name={item.icon} tier={mobile ? 'lg' : 'md'} />{item.title}</span>
    </button>
  })
  const actionDrawerOpen = Boolean((owner || drawer?.type === 'ledger') && drawer && drawer.type !== 'alerts')
  const hub = drawer && (drawer.type === 'account' || drawer.type === 'product' || drawer.type === 'ledger' || drawer.type === 'import') ? drawer.type : null
  const hubTabs = hub && <Segmented<Creation> tabs className="hub-tabs" ariaLabel="新建操作" value={hub}
    onChange={changeAction} options={creationActions.filter(action => owner || action === 'ledger').map(action => ({
      value: action, label: creationTitles[action], disabled: committing || (action === 'trade' && !canRecord),
    }))} />
  const entryTabs = drawer && (drawer.type === 'money' || drawer.type === 'fundEntry' || (drawer.type === 'trade' && !drawer.seed.trade)) &&
    <Segmented<Creation> tabs className="line-tabs" ariaLabel="记账类型" value={drawer.type} onChange={changeAction}
      options={[
        { value: 'trade', label: '交易', disabled: committing },
        { value: 'fundEntry', label: '资金', disabled: committing },
        { value: 'money', label: '货基余额', disabled: committing },
      ]} />
  const ledgerSwitch = <CustomSelect className="ledger-switch" aria-label="切换账本" placement="bottom"
    value={family ? 'family' : String(ledger?.id ?? '')}
    onChange={next => selectLedger(next === 'family' ? 'family' : Number(next))}
    options={[
      ...(ledgers.data?.map(l => ({ value: String(l.id), label: l.name, badge: l.role === 'viewer' ? '只读' : undefined }))
        ?? [{ value: '', label: '正在加载账本…', disabled: true }]),
      { value: 'family', label: '家庭总览', badge: '只读' },
    ]} />
  const privacyTitle = hidden ? '显示金额' : '隐藏金额'
  const privacyButton = <button type="button" className="icon-btn privacy-toggle" title={privacyTitle} aria-label={privacyTitle}
    aria-pressed={hidden} onClick={toggleHidden}>
    <IconSwap name={hidden ? 'eyeOff' : 'eye'} tier="sm" />
  </button>
  const alertButton = <button type="button" className="icon-btn alert-trigger" aria-label="提示中心" onClick={() => setDrawer({ type: 'alerts' })} title="提示中心">
    <AppIcon name="bell" tier="sm" />
    <span className="alert-label">提示中心</span>
    <AnimatePresence initial={false}>
      {!!alerts.visible.length && (
        <motion.span
          key="alert-badge"
          initial={{ scale: 0.72, opacity: 0 }}
          animate={{ scale: 1, opacity: 1, transition: SPRING_SWITCH }}
          exit={{ scale: 0.72, opacity: 0, transition: { duration: 0.1, ease: EASE_EXIT } }}
          className="badge alert-dot"
        >
          <motion.span
            key={alerts.visible.length}
            className="alert-badge-count"
            initial={reduced ? { opacity: 0 } : { opacity: 0, y: -4 }}
            animate={{ opacity: 1, y: 0 }}
            transition={TRANSITION_MICRO}
          >
            {alerts.visible.length > 99 ? '99+' : alerts.visible.length}
          </motion.span>
        </motion.span>
      )}
    </AnimatePresence>
  </button>

  const fxStrip = view === 'overview' && report.data && (() => {
    const { positions, usd_cny: fx, hkd_cny: hk } = report.data
    const showUsd = positions.some(p => p.currency === 'USD') || (positions.length > 0 && fx.value != null)
    const showHkd = Boolean(hk && (positions.some(p => p.currency === 'HKD') || (positions.length > 0 && hk.value != null)))
    if (!showUsd && !showHkd) return null
    const fxItem = (ccy: string, q: typeof fx) => (
      <span>
        {ccy} {numberText(q.value, hidden, 4)}
        {q.status !== 'fresh' ? <> <Status quote={q} /></> : q.business_date ? ` (${q.business_date.slice(5)})` : ''}
      </span>
    )
    return <div className="header-fx-strip" aria-label="参考汇率">
      {showUsd && fxItem('USD', fx)}
      {showUsd && showHkd && <span className="fx-dot" aria-hidden="true">·</span>}
      {showHkd && hk && fxItem('HKD', hk)}
    </div>
  })()
  const valuation = owner && <button type="button" className="icon-btn valuation-button" onClick={startValuation} disabled={busy} aria-busy={busy}>
    <SpinIcon spinning={busy} tier="xs" /><ActionLabel>{busy ? '估值中…' : '更新估值'}</ActionLabel>
  </button>
  const firstAlert = alerts.visible[0]
  const pendingCount = alerts.visible.filter(item => item.pending).length
  const staleCount = alerts.visible.length - pendingCount
  const alertNote = firstAlert && <div className="alert-note">
    <AppIcon name="warn" tier="md" />
    <span>{alerts.visible.length === 1
      ? <><strong>{firstAlert.position?.name}</strong>{firstAlert.pending ? ' 待估值或缺少汇率' : ' 沿用历史有效值'}</>
      : [pendingCount && pendingCount + ' 个标的待估值或缺少汇率', staleCount && staleCount + ' 个标的沿用历史有效值'].filter(Boolean).join('，')}</span>
    <button type="button" className="link icon-btn" onClick={() => setDrawer({ type: 'alerts' })}>查看来源<AppIcon name="next" tier="xs" /></button>
  </div>
  const fundsRequest = {
    pendingEntry: path ? pendingFunds[path] : undefined,
    onSubmitPending: (entry: PendingFundsEntry) => submitFundsForPath(path, entry),
    onDiscardPending: () => setPendingFunds(prev => {
      const copy = { ...prev }
      delete copy[path]
      return copy
    }),
  }
  const mobileItems = isMobile ? nav(true) : []
  return <div className="layout">
    <div className="workspace">
      <header className="topbar"><div className="top-inner">
        <div className="brand"><BrandMark compact={isMobile} /><div>维序<small>Vestio</small></div></div>
        {!isMobile && <nav aria-label="主导航">{nav(false)}</nav>}
        <div className="top-actions">
          <div className="ledger-picker"><AppIcon name="book" tier="md" />{ledgerSwitch}</div>
          {alertButton}{privacyButton}
          {owner && <AddMenu key={String(context) + view} mobile={isMobile} canRecord={canRecord} onSelect={changeAction} />}
        </div>
      </div></header>
      <main>
        {financial ? <div className="section-heading">
          <h1>财务</h1>
          <Segmented<FinanceView> tabs className="line-tabs" ariaLabel="财务分类" value={view} options={[...financeTabs]} onChange={go} />
          <button type="button" className="icon-btn detail-link" onClick={() => openProduct(productId)}><AppIcon name="candlestick" />标的详情</button>
        </div> : view === 'verify' ? <div className="section-heading">
          <button type="button" className="icon-btn" onClick={backToList}><AppIcon name="back" />返回{tabs[current].title}</button><h1>标的详情</h1>
        </div> : view === 'settings' ? <div className="section-heading"><AppIcon name="settings" tier="lg" /><h1>设置</h1></div>
          : <h1 className="sr-only">{view === 'overview' ? '资产总览' : '收益分析'}</h1>}
        <AnimatePresence initial={false}>
          {readonly && <Banner key="readonly-banner" tone="info">{family ? '家庭总览 · 汇总本人及获授权的账本，当前为只读视角。' : '家人账本 · 你拥有只读查看权限。'}</Banner>}
          {message && <Banner key="status-banner" tone={messageTone} role={messageTone === 'error' ? 'alert' : 'status'} onDismiss={() => setMessage('')}>{message}</Banner>}
          {error && <Banner key="error-banner" tone="error" role="alert">{error} <button type="button" onClick={() => setVersion(v => v + 1)}>刷新</button></Banner>}
        </AnimatePresence>
        {!report.data && !error && <QuietSkeleton label="正在加载账本…" lines={2} />}
        <div className="page-stage">
        <motion.div
          key={(keepHistory ? 'history' : view) + ':' + String(context)}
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
          {view === 'overview' && report.data && <Overview key={context} report={report.data} client={client} path={path} version={version} hidden={hidden}
            accounts={accounts} restore={overviewRef} valuation={valuation} alertNote={alertNote} fx={fxStrip} onAnalysis={() => go('analysis')}
            history={() => go('history', true)} funds={() => go('funds')} open={openProduct} update={canRecord ? record : undefined} onboarding={showOnboarding} />}
          {view === 'analysis' && report.data && (hidden
            ? <div className="panel empty">
                <p>已隐藏收益分析，保护屏幕隐私。</p>
                <div className="actions"><button type="button" className="primary" onClick={toggleHidden}>立即查看分析</button></div>
              </div>
            : <Performance valuation={valuation} {...{ client, path, version }} />)}
          {view === 'verify' && report.data && <Detail scopePath={path} client={client} version={version} positions={report.data.positions} closedPositions={report.data.closed_positions ?? []} selected={productId} select={setProductId}
            hidden={hidden} record={canRecord ? record : undefined} ledgerNames={ledgerNames} showLedger={family} />}
          {(view === 'history' || keepHistory) && accountReady && ledgers.data && <div hidden={keepHistory}><Trades report={report.data} open={openProduct} initialClosed={historyClosed} key={context + ':' + String(historyClosed)} client={client} ledgers={scopedLedgers} accounts={accounts}
            products={products.data ?? []} owner={canRecord} hidden={hidden} version={version}
            onRecord={canRecord ? () => record() : undefined} onImport={owner ? openImport : undefined}
            onRefresh={() => setVersion(v => v + 1)}
            edit={trade => { setDirty(false); setDrawer({ type: 'trade', seed: { trade } }) }} remove={trade => { setDirty(false); setDrawer({ type: 'delete', trade }) }} /></div>}
          {(view === 'funds' || view === 'checks') && <MoneyDesk section={view === 'checks' ? 'checks' : 'cash'} key={context} {...{ client, path, accounts, owner, hidden, version, done }}
            products={products.data ?? []}
            onRefresh={() => setVersion(v => v + 1)}
            onRevoked={msg => { setVersion(v => v + 1); setMessageTone('info'); setMessage(msg) }}
            {...fundsRequest} />}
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
              <div className="split"><h2>{group === 0 ? '显示偏好' : groups[group][0]}</h2><small>{group < 2 ? auth.username : group === 5 ? '服务器' : family ? '家庭总览' : ledger?.name}</small></div>
              {group === 0 && <div className="settings display-settings">{settings}
                <h3>隐私与提示</h3>
                <button type="button" role="switch" aria-checked={hidden} className="privacy-setting" onClick={toggleHidden}>
                  隐藏金额与份额<span aria-hidden="true" />
                </button>
                <div className="split">
                  <span>估值提示<small>当前视角已忽略 {alerts.ignored.length} 项</small></span>
                  <button disabled={!alerts.ignored.length} onClick={alerts.restoreAll}>恢复已忽略</button>
                </div>
                <h3>桌面默认布局</h3>
                {['wealth.layout', 'wealth.historyLayout'].map((key, i) => <CustomSelect key={key}
                  label={i ? '交易历史' : '持仓'} defaultValue={localStorage.getItem(key) ?? (i ? 'months' : 'cards')}
                  onChange={next => localStorage.setItem(key, next)} options={labelOptions({ ...(i ? { months: '按月' } : {}), cards: '卡片', table: '紧凑对账表' })} />)}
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
    {isMobile && <nav className="mobile-nav" aria-label="移动端导航">
      {mobileItems.slice(0, 2)}
      {owner && <button className="primary mobile-add" type="button" aria-label="＋ 新增" disabled={!canRecord} onClick={() => changeAction('trade')}><AppIcon name="plus" tier="lg" /></button>}
      {mobileItems.slice(2)}
    </nav>}
    <AnimatedDialog variant="alerts" open={drawer?.type === 'alerts'} title="提示中心" close={forceClose}>
      {report.data ? <AlertCenter alerts={alerts} open={id => { forceClose(); openProduct(id) }}
        onValuate={owner ? () => { forceClose(); void startValuation() } : undefined} valuing={busy} /> :
        <p>{report.error ?? '正在加载估值提示…'}</p>}
    </AnimatedDialog>
    {(() => {
      const renderedDrawer = drawer && drawer.type !== 'alerts' ? drawer : lastActionDrawer.current
      const entry = renderedDrawer?.type === 'trade' || renderedDrawer?.type === 'money' || renderedDrawer?.type === 'fundEntry'
      const renderedTitle = renderedDrawer?.type === 'delete' ? '删除交易' : renderedDrawer?.type === 'trade' && renderedDrawer.seed.trade ? '更正交易' : entry ? '记一笔' : '新建中心'
      return (
    <AnimatedDialog open={actionDrawerOpen} locked={committing} hubTabs={hubTabs} variant={entry ? 'trade' : undefined} headerTabs={entryTabs}
      panelIndex={entry ? ['trade', 'fundEntry', 'money'].indexOf(renderedDrawer.type) : undefined}
      title={renderedTitle} close={() => changeAction('close')}>
      {renderedDrawer?.type === 'import' && <ImportTrades ledgerName={ledger?.name} onDirty={setDirty} client={client} path={path} hidden={hidden} done={done} setCommitting={setCommitting}
        uncertainBatch={currentUncertainImport}
        onUncertainChange={batch => {
          if (!path) return
          setUncertainImports(prev => {
            const copy = { ...prev }
            if (batch) copy[path] = batch
            else delete copy[path]
            return copy
          })
        }} />}
      {renderedDrawer?.type === 'fundEntry' && <FundsForm accounts={accounts} products={products.data ?? []} hidden={hidden}
        {...fundsRequest} onDirty={setDirty} onBusy={setCommitting} onCancel={() => changeAction('close')} />}
      {(renderedDrawer?.type === 'trade' || renderedDrawer?.type === 'money') && report.data && <TradeForm key={renderedDrawer.type} onCancel={() => changeAction('close')} client={client} path={path} accounts={accounts.filter(a => !a.archived)} products={products.data ?? []} seed={renderedDrawer.seed} report={report.data} hidden={hidden}
        onBusy={setCommitting} onDirty={setDirty} onDone={() => done(renderedDrawer.seed.trade ? '交易已更正' : '交易已保存')} />}
      {renderedDrawer?.type === 'delete' && (() => {
        const t = renderedDrawer.trade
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
      {(renderedDrawer?.type === 'account' || renderedDrawer?.type === 'product' || renderedDrawer?.type === 'ledger') &&
        <Maintenance key={renderedDrawer.type} client={client} path={path} mode={renderedDrawer.type} accounts={accounts}
          products={renderedDrawer.type === 'product' ? ledgerProducts() : []} ledgers={ledgers.data ?? []}
          onRegistered={id => setRegistered(prev => ({ ...prev, [path]: [...(prev[path] ?? []), id] }))}
          onBusy={setCommitting} onDirty={setDirty} onDone={id => {
            if (id !== undefined) selectLedger(id)
            done(renderedDrawer.type === 'ledger' ? '账本已创建' : renderedDrawer.type === 'account' ? '账户已创建' : '标的已登记')
          }} />}
    </AnimatedDialog>
      )
    })()}
    <ConfirmDialog
      open={pending !== null}
      title={drawer?.type === 'import' && currentUncertainImport ? '暂离待确认导入批次？' : '放弃未保存的编辑？'}
      message={drawer?.type === 'import' && currentUncertainImport
        ? '当前批量导入尚未收到服务器确认。暂离后可先去核对交易历史，再次打开「批量导入」仍将保留原批次与选项供安全重试。'
        : '当前表单中还有已填写但未保存的内容，放弃后将丢失。'}
      confirmLabel={drawer?.type === 'import' && currentUncertainImport
        ? (pending === 'close' ? '暂离并去核对' : '暂离并切换')
        : (pending === 'close' ? '放弃并关闭' : '放弃并切换')}
      onCancel={() => setPending(null)}
      onConfirm={() => { if (pending) changeAction(pending, true) }}
    />
  </div>
}

createRoot(document.getElementById('root')!).render(<ErrorBoundary><App /></ErrorBoundary>)
