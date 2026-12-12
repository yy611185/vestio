import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import { ledgerPath, makeClient, type Account, type Auth, type Ledger, type Portfolio, type Product, type Trade } from './api'
import { Form, Maintenance, TradeForm, type TradeSeed } from './forms'
import { Authentication, Family, Trades, useResource } from './pages'
import { Detail, Overview } from './portfolio'
import { errorText, tradeLabels } from './format'
import { ImportTrades } from './import-trades'
import './style.css'

const tabs = [
  { title: '资产总览', short: '资产', icon: '▥' },
  { title: '标的详情', short: '核对', icon: '◎' },
  { title: '交易流水', short: '流水', icon: '≡' },
  { title: '家庭与导出', short: '家庭', icon: '⌂' },
]
type Drawer = { type: 'import' | 'ledger' | 'account' | 'product' | 'settings' } | { type: 'trade'; seed: TradeSeed } | { type: 'delete'; trade: Trade }
const readAuth = (): Auth | null => {
  try { const auth = JSON.parse(sessionStorage.getItem('wealth.auth') ?? 'null'); return auth?.access_token ? auth : null }
  catch { return null }
}
function usePreference<T extends string>(key: string, fallback: T, alternative: T) {
  const [value, set] = useState<T>(() => localStorage.getItem(key) === alternative ? alternative : fallback)
  useEffect(() => { localStorage.setItem(key, value) }, [key, value])
  return [value, set] as const
}
function Dialog({ title, close, children, locked }: { locked?: boolean; title: string; close: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => { ref.current?.showModal() }, [])
  return <dialog ref={ref} aria-labelledby="drawer-title" onCancel={e => { e.preventDefault(); if (!locked) close() }}>
    <div className="split"><h2 id="drawer-title">{title}</h2><button disabled={locked} onClick={close}>关闭</button></div>
    {children}
  </dialog>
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
  if (!auth) return <Authentication client={client} notice={notice} onAuth={value => { setNotice(''); authenticate(value) }} />
  return <Workspace key={auth.user_id} client={client} auth={auth} hidden={privacy === 'hidden'}
    toggleHidden={() => setPrivacy(privacy === 'hidden' ? 'visible' : 'hidden')} settings={<>
      <label>主题<select value={theme} onChange={e => setTheme(e.target.value === 'dark' ? 'dark' : 'light')}><option value="light">浅色</option><option value="dark">暗色</option></select></label>
      <label>涨跌配色<select value={scheme} onChange={e => setScheme(e.target.value === 'us' ? 'us' : 'cn')}><option value="cn">红涨绿跌</option><option value="us">绿涨红跌</option></select></label>
      <button className="danger" onClick={() => {
        setNotice(''); authenticate(null)
        void client.request('/auth/logout', 'POST').catch(() => {
          if (!readAuth()) setNotice('已清除本机登录，未能确认服务器会话已注销。')
        })
      }}>退出登录</button>
    </>} />
}
function Workspace({ client, auth, hidden, toggleHidden, settings }: {
  client: ReturnType<typeof makeClient>; auth: Auth; hidden: boolean; toggleHidden: () => void; settings: ReactNode
}) {
  const [view, setView] = useState(0)
  const [ledgerId, setLedgerId] = useState<number | 'family' | null>(null)
  const [productId, setProductId] = useState<number | null>(null)
  const [drawer, setDrawer] = useState<Drawer | null>(null)
  const [version, setVersion] = useState(0)
  const [message, setMessage] = useState('')
  const ledgers = useResource<Ledger[]>(client, '/ledgers', version)
  const products = useResource<Product[]>(client, '/products', version)
  const ledger = ledgers.data?.find(l => l.id === ledgerId) ?? ledgers.data?.find(l => l.role === 'owner') ?? ledgers.data?.[0]
  const family = ledgerId === 'family'
  const path = family || !ledger ? '' : ledgerPath(ledger.id)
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
  const error = ledgers.error || products.error || currentAccounts?.error || report.error
  const [committing, setCommitting] = useState(false)
  const openImport = () => setDrawer({ type: 'import' })
  const titles = { import: '批量导入 · ' + ledger?.name, trade: '记一笔', account: '新增账户', product: '新增标的', delete: '删除交易', ledger: '新增账本', settings: '设置' }
  const close = () => setDrawer(null)
  function selectLedger(id: number | 'family') {
    setLedgerId(id); setProductId(null); setMessage(''); close(); window.scrollTo(0, 0)
  }
  const done = (status: string) => { close(); setVersion(v => v + 1); setMessage(status) }
  const go = (index: number) => { setView(index); setMessage(''); window.scrollTo(0, 0) }
  const openProduct = (id: number) => { setProductId(id); go(1) }
  const record = (id?: number, accountId?: number) => setDrawer({ type: 'trade', seed: { productId: id, accountId } })
  const nav = (mobile: boolean) => tabs.map((item, index) => <button key={item.title} aria-current={view === index ? 'page' : undefined} onClick={() => go(index)}>
    <span className="nav-icon" aria-hidden="true">{item.icon}</span>{mobile ? item.short : item.title}
  </button>)
  return <div className="layout">
    <aside className="sidebar"><div className="brand"><span className="brand-mark" aria-hidden="true">▥</span><div>维序<small>Vestio</small></div></div>
      <nav aria-label="主导航">{nav(false)}</nav>{canRecord && <button className="primary sidebar-record" onClick={() => record()}>＋ 记一笔</button>}</aside>
    <div className="workspace">
      <header className="topbar"><div className="top-inner">
        <div className="actions"><span className="mobile-brand">维序<small>Vestio</small></span>
          <select className="ledger-switch" aria-label="切换账本" value={family ? 'family' : ledger?.id ?? ''} onChange={e => {
            selectLedger(e.target.value === 'family' ? 'family' : Number(e.target.value))
          }}>
            {!ledgers.data && <option value="">正在加载账本…</option>}
            {ledgers.data?.map(l => <option key={l.id} value={l.id}>{l.name}{l.role === 'viewer' ? '（只读）' : ''}</option>)}
            <option value="family">家庭总览</option>
          </select>{readonly && <span className="badge info">只读</span>}
        </div>
        <div className="actions top-actions">
          {(view !== 0 || !report.data) && <button aria-pressed={hidden} onClick={toggleHidden}>{hidden ? '显示金额' : '隐藏金额'}</button>}
          <button onClick={() => setDrawer({ type: 'settings' })} title={auth.username}>设置</button>
          {canRecord && <button className="primary" onClick={() => record()}>＋ 记一笔</button>}
        </div>
      </div></header>
      <main>
        <div className="split page-heading"><h1>{tabs[view].title}</h1>{owner && view === 2 && <button onClick={openImport}>批量导入</button>}{owner && view === 0 && <div className="actions">
          <button onClick={() => setDrawer({ type: 'ledger' })}>新增账本</button>
          <button onClick={() => setDrawer({ type: 'account' })}>新增账户</button>
          <button onClick={() => setDrawer({ type: 'product' })}>新增标的</button>
        </div>}</div>
        {readonly && <div className="banner info">{family ? '家庭总览 · 汇总本人及获授权的账本，当前为只读视角。' : '家人账本 · 你拥有只读查看权限。'}</div>}
        {message && <p className="banner info" role="status">{message}</p>}
        {error && <div className="banner error" role="alert">{error} <button onClick={() => setVersion(v => v + 1)}>刷新</button></div>}
        {!report.data && !error && <p role="status">正在加载账本…</p>}
        {view === 0 && owner && report.data?.positions.length === 0 && <section className="panel">
          <h2>开始记录资产</h2>
          <div className="actions">
            <button className="primary" disabled={!canRecord} onClick={() => {
              if (!accounts.length) setDrawer({ type: 'account' })
              else if (!products.data?.length) setDrawer({ type: 'product' })
              else setDrawer({ type: 'trade', seed: { kind: 'opening' } })
            }}>录入第一笔期初持仓</button>
            <button onClick={() => setDrawer({ type: 'account' })}>添加投资账户</button>
            <button onClick={() => go(3)}>填写家人邀请码</button>
          </div>
        </section>}
        {view === 0 && report.data && <Overview key={context} report={report.data} accounts={accounts} hidden={hidden} toggleHidden={toggleHidden}
          open={openProduct} update={canRecord ? record : undefined} />}
        {view === 1 && report.data && <Detail client={client} version={version} positions={report.data.positions} selected={productId} select={setProductId}
          hidden={hidden} record={canRecord ? record : undefined} />}
        {view === 2 && accountReady && ledgers.data && <Trades key={context} client={client} ledgers={scopedLedgers} accounts={accounts}
          products={products.data ?? []} owner={canRecord} hidden={hidden} version={version}
          edit={trade => setDrawer({ type: 'trade', seed: { trade } })} remove={trade => setDrawer({ type: 'delete', trade })} />}
        {view === 3 && <Family openImport={openImport} key={context} client={client} ledger={family ? undefined : ledger} owner={owner} accounts={accounts}
          shared={ledgers.data?.filter(l => l.role === 'viewer') ?? []}
          selectLedger={id => { selectLedger(id); go(0) }}
          onRedeem={id => { setLedgerId(id); done('已获得账本访问权限') }} />}
      </main>
    </div>
    <nav className="mobile-nav" aria-label="移动端导航">{nav(true)}</nav>
    {drawer?.type === 'settings' && <Dialog title={titles.settings} close={close}><div className="settings">{settings}</div></Dialog>}
    {owner && drawer && drawer.type !== 'settings' && <Dialog locked={committing} title={drawer.type === 'trade' && drawer.seed.trade ? '更正交易' : titles[drawer.type]} close={close}>
      {drawer.type === 'import' && <ImportTrades client={client} path={path} hidden={hidden} done={done} setCommitting={setCommitting} />}
      {drawer.type === 'trade' && <TradeForm client={client} path={path} accounts={accounts} products={products.data ?? []} seed={drawer.seed} report={report.data!} hidden={hidden}
        onDone={() => done(drawer.seed.trade ? '交易已更正' : '交易已保存')} />}
      {drawer.type === 'delete' && <Form label="确认删除" onSave={async () => {
        await client.request(path + '/trades/' + drawer.trade.id, 'DELETE'); done('交易已删除')
      }}><p>删除 {drawer.trade.date} 的{tradeLabels[drawer.trade.kind]}记录？系统将重算之后的持仓与盈亏。</p></Form>}
      {(drawer.type === 'account' || drawer.type === 'product' || drawer.type === 'ledger') &&
        <Maintenance client={client} path={path} mode={drawer.type} onDone={id => {
          if (id !== undefined) selectLedger(id)
          done(drawer.type === 'ledger' ? '账本已创建' : drawer.type === 'account' ? '账户已创建' : '标的已登记')
        }} />}
    </Dialog>}
  </div>
}

createRoot(document.getElementById('root')!).render(<App />)
