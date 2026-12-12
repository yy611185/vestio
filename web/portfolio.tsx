import { AnimatePresence, motion } from 'motion/react'
import { valuationAlerts } from './valuation'
import { useState, type ReactNode } from 'react'
import { ledgerPath, query } from './api'
import { useTrades } from './use-trades'
import type { Account, AccountPosition, Amount, AssetKind, Client, Portfolio, Position, Quote, Trade } from './api'
import { assetLabels, costLabels, Exact, money, numberText, sessionLabels, sign, sourceLabel, statusLabels, tradeLabels } from './format'
import { AppIcon } from './icons'
import { Banner, Collapsible, EASE_EXIT, IconSwap, MaskedValue, PillStrip, Segmented, SpinIcon, SPRING_REVEAL, TRANSITION_ENTER, TRANSITION_SWITCH } from './motion-primitives'

export function Pnl({ value, hidden, currency }: { value: Amount; hidden: boolean; currency?: string }) {
  const direction = hidden ? 0 : sign(value)
  return <span className={direction > 0 ? 'gain' : direction < 0 ? 'loss' : ''}>{money(value, hidden, currency, true)}</span>
}
export function Metrics({ items }: { items: [string, ReactNode][] }) {
  return <dl className="metrics">{items.map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
}
export function Status({ quote }: { quote: Quote }) {
  return <span className={'badge ' + (['stale_fallback', 'pending_valuation'].includes(quote.status) ? 'warn' : '')}>
    {quote.status === 'stale_fallback' && quote.business_date ? '沿用 ' + quote.business_date.slice(5) : statusLabels[quote.status] ?? quote.status}
  </span>
}
const tags: Record<AssetKind, string> = { us_stock: '美股', hk_stock: '港股', qdii: 'QDII', fund: '公募', money: '货基' }
export function AssetTag({ kind }: { kind: AssetKind }) {
  return <span className={'asset-tag ' + kind} title={assetLabels[kind]}>{tags[kind]}</span>
}
function ReturnBadge({ cost, pnl }: { cost: string; pnl: string }) {
  const rate = new Exact(pnl).div(cost).times(100)
  const label = (rate.gt(0) ? '+' : '') + rate.toFixed(2) + '%'
  return <span className={'return' + (rate.gt(0) ? ' gain' : rate.lt(0) ? ' loss' : '')}
    title="未实现收益率" aria-label={'未实现收益率 ' + label}>{label}</span>
}
export const priceDigits = (kind: AssetKind) => kind === 'hk_stock' ? 3 : kind === 'fund' || kind === 'qdii' ? 4 : 2
const kinds = Object.keys(assetLabels) as AssetKind[]
function Distribution({ portfolio }: { portfolio: Portfolio }) {
  const amounts = kinds.map(kind => portfolio.positions.filter(p => p.kind === kind).flatMap(p => p.accounts)
    .reduce((sum, a) => sum.plus(a.market_value_cny ?? '0'), new Exact(0)))
  const baseline = amounts.reduce((sum, amount) => sum.plus(amount), new Exact(0))
  if (!baseline.gt(0)) return null
  const widths = amounts.map(amount => amount.div(baseline).times(100))
  return <>
    <div className="allocation" aria-hidden="true">{kinds.map((kind, index) => <span key={kind} className={kind} style={{ width: widths[index].toFixed(6) + '%' }} />)}</div>
    <div className="legend" aria-label="按已估值市值统计资产占比">
      {kinds.map((kind, index) => <span key={kind}><i className={kind} />{assetLabels[kind]} {widths[index].toFixed(1)}%</span>)}
    </div>
  </>
}
function valuationSummary(a: AccountPosition, p: Position, hidden: boolean) {
  return <div className="quote-line" key={a.account_id}><Status quote={a.valuation} />
    <span>{a.valuation.status === 'pending_valuation'
      ? '等待行情或净值更新'
      : `${money(a.valuation.value, hidden, p.currency, false, priceDigits(p.kind))} · ${sourceLabel(a.valuation)} · ${a.valuation.business_date ?? a.valuation.as_of ?? '—'}`}</span>
    {p.currency !== 'CNY' && a.fx.status !== 'fresh' && <small>汇率 <Status quote={a.fx} /></small>}
  </div>
}
const DISMISSED_ALERTS_KEY = 'vestio.dismissed_alerts'
const readDismissedAlerts = (): string[] => {
  try {
    const raw = JSON.parse(sessionStorage.getItem(DISMISSED_ALERTS_KEY) ?? '[]')
    return Array.isArray(raw) ? raw.filter((item): item is string => typeof item === 'string') : []
  } catch {
    return []
  }
}
export function useAlerts(positions: Position[], scope: string) {
  const [dismissed, setDismissed] = useState<string[]>(readDismissedAlerts)
  const all = valuationAlerts(positions, scope)
  const visible = all.filter(item => !dismissed.includes(item.key))
  function save(keys: string[]) {
    setDismissed(keys)
    try { sessionStorage.setItem(DISMISSED_ALERTS_KEY, JSON.stringify(keys)) } catch {}
  }
  return {
    visible, ignored: all.length - visible.length,
    dismiss: (keys: string[]) => save([...dismissed, ...keys]),
    restore: () => save(dismissed.filter(key => !all.some(item => item.key === key))),
  }
}

export function AlertCenter({ alerts, open, onValuate, valuing }: {
  alerts: ReturnType<typeof useAlerts>; open: (id: number) => void; onValuate?: () => void; valuing?: boolean
}) {
  const { visible, ignored, dismiss, restore } = alerts
  const pending = visible.filter(item => item.pending).length
  return <section className="alert-center">
    <p>待估值 {pending} · 沿用历史有效值 {visible.length - pending}</p>
    <div className="actions">
      {onValuate && !!visible.length && <button type="button" className="primary icon-btn" disabled={valuing} onClick={onValuate}>
        <SpinIcon spinning={Boolean(valuing)} tier="sm" />
        <span>{valuing ? '估值中…' : '立即刷新估值'}</span>
      </button>}
      {!!visible.length && <button type="button" onClick={() => dismiss(visible.map(item => item.key))}>全部忽略</button>}
      {!!ignored && <button type="button" onClick={restore}>恢复已忽略（{ignored}）</button>}
    </div>
    <AnimatePresence initial={false}>
      {!visible.length && (
        <motion.p
          key="alerts-empty"
          className="muted"
          initial={{ opacity: 0, y: -3 }}
          animate={{ opacity: 1, y: 0, transition: TRANSITION_SWITCH }}
          exit={{ opacity: 0, transition: { duration: 0.1, ease: EASE_EXIT } }}
        >
          {ignored ? `已忽略 ${ignored} 条提醒` : '当前持仓估值状态正常，暂无待处理提醒'}
        </motion.p>
      )}
    </AnimatePresence>
    <AnimatePresence initial={false}>
      {visible.map(({ position: p, key, reasons }) => (
        <motion.article
          key={key}
          layout="position"
          className="subpanel"
          initial={{ opacity: 0, y: -4 }}
          animate={{ opacity: 1, y: 0, transition: TRANSITION_ENTER }}
          exit={{ opacity: 0, x: 10, height: 0, paddingTop: 0, paddingBottom: 0, overflow: 'hidden', transition: { duration: 0.14, ease: EASE_EXIT } }}
        >
          <div className="split">
            <h3><AssetTag kind={p.kind} /> {p.code} {p.name}</h3>
            <button type="button" className="icon-btn" aria-label={'忽略 ' + p.code + ' 估值提示'} onClick={() => dismiss([key])}>
              <AppIcon name="close" tier="sm" />
            </button>
          </div>
          {Array.from(reasons, ([id, { label, quote }]) => <p key={id}>{label} <Status quote={quote} /></p>)}
          <button type="button" onClick={() => open(p.product_id)}>查看溯源</button>
        </motion.article>
      ))}
    </AnimatePresence>
  </section>
}

export function Overview({ report, accounts, hidden, toggleHidden, history, open, update, hideEmptyHoldings }: {
  report: Portfolio; accounts: Account[]; hidden: boolean; toggleHidden: () => void
  history: () => void; open: (id: number) => void; update?: (id: number, accountId?: number) => void; hideEmptyHoldings?: boolean
}) {
  const [platform, setPlatform] = useState('')
  const [compact, setCompact] = useState(() => !window.matchMedia('(max-width: 767px)').matches && localStorage.getItem('wealth.layout') === 'table')
  const closedCount = report.closed_positions?.length ?? 0
  const { totals, positions, usd_cny: fx, hkd_cny: hk } = report
  const platforms = [...new Set(positions.flatMap(p => p.accounts.map(a => a.platform)))]
  const activeKinds = kinds.filter(k => positions.some(p => p.kind === k))
  const [category, setCategory] = useState<AssetKind | ''>('')
  const effectivePlatform = platforms.includes(platform) ? platform : ''
  const effectiveCategory = category && activeKinds.includes(category) ? category : ''
  const shown = positions.filter(p => !effectiveCategory || p.kind === effectiveCategory).map(p => ({ p, rows: p.accounts.filter(a => !effectivePlatform || a.platform === effectivePlatform) })).filter(row => row.rows.length)
  const hasCash = totals.cash_cny === null || totals.cash_income_cny === null || !new Exact(totals.cash_cny).eq(0) || !new Exact(totals.cash_income_cny).eq(0)
  const hasUsd = positions.some(p => p.currency === 'USD')
  const hasHkd = positions.some(p => p.currency === 'HKD')
  const showUsdFx = hasUsd || (positions.length > 0 && fx.value != null)
  const showHkdFx = Boolean(hk && hasHkd)
  const hasFilters = Boolean(effectivePlatform || effectiveCategory)
  return <>
    <section className="hero">
      <div className="split"><p>人民币总市值</p>
        <button type="button" className="icon-btn" aria-pressed={hidden} onClick={toggleHidden}>
          <IconSwap name={hidden ? 'eye' : 'eyeOff'} tier="sm" />
          <span>{hidden ? '显示金额' : '隐藏金额'}</span>
        </button>
      </div>
      <strong className="hero-value">
        <MaskedValue hidden={hidden}>
          {totals.market_value_cny === null ? '部分资产待估值' : money(totals.market_value_cny, hidden)}
        </MaskedValue>
      </strong>
      {totals.market_value_cny === null && <p>已估值部分 {money(totals.known_market_value_cny, hidden)}</p>}
      {hasCash && <p className="hero-fx">现金 {money(totals.cash_cny, hidden)} · 含现金总资产 {money(totals.net_assets_cny, hidden)}</p>}
      {(totals.cash_cny === null || totals.cash_income_cny === null) &&
        <p className="hero-fx">部分现金缺少汇率，暂无法折算，请在资金与对账中查看。</p>}
      {showUsdFx && <p className="hero-fx">美元兑人民币 {numberText(fx.value, hidden, 4)} · {fx.business_date ?? '—'} · {sourceLabel(fx)} <Status quote={fx} /></p>}
      {showHkdFx && hk && <p className="hero-fx">港元兑人民币 {numberText(hk.value, hidden, 4)} · {hk.business_date ?? '—'} · {sourceLabel(hk)} <Status quote={hk} /></p>}
      <Metrics items={[
        ['未实现盈亏', <MaskedValue hidden={hidden}><Pnl value={totals.unrealized_cny} hidden={hidden} /></MaskedValue>],
        ['已实现盈亏', <MaskedValue hidden={hidden}><Pnl value={totals.realized_cny} hidden={hidden} /></MaskedValue>],
        ['累计净分红', <MaskedValue hidden={hidden}>{money(totals.dividends_cny, hidden)}</MaskedValue>],
        ['总盈亏', <MaskedValue hidden={hidden}><Pnl value={totals.net_pnl_cny} hidden={hidden} /></MaskedValue>],
      ]} />
      {hasCash && <p className="hero-fx">总盈亏已计入利息减独立费用及税费 {money(totals.cash_income_cny, hidden)}，未计入现金汇兑损益。</p>}
      {!hidden && positions.length > 0 && <Distribution portfolio={report} />}
    </section>
    {(!hideEmptyHoldings || positions.length > 0 || closedCount > 0) && <>
    <div className="split section-title">
      <div className="actions">
        <h2>持仓</h2>
        {closedCount > 0 && positions.length > 0 && <button className="link" onClick={history}>已清仓 {closedCount} 个 · 查看交易历史</button>}
      </div>
      {positions.length > 0 && (
        <Segmented
          ariaLabel="持仓布局"
          value={compact}
          onChange={value => {
            setCompact(value)
            if (!window.matchMedia('(max-width: 767px)').matches) localStorage.setItem('wealth.layout', value ? 'table' : 'cards')
          }}
          options={[
            { value: false, label: 'Bento 卡片', icon: 'grid' },
            { value: true, label: '紧凑对账表', icon: 'table' },
          ]}
        />
      )}
    </div>
    {positions.length > 0 && (platforms.length > 1 || activeKinds.length > 1) && <>
    {platforms.length > 1 && (
      <PillStrip
        className="scrollable"
        ariaLabel="平台筛选"
        value={effectivePlatform}
        onChange={value => setPlatform(prev => prev === value ? '' : value)}
        options={['', ...platforms].map(value => ({ value, label: value || '全部平台' }))}
      />
    )}
    {activeKinds.length > 1 && (
      <PillStrip
        className="scrollable"
        ariaLabel="资产类别筛选"
        value={effectiveCategory}
        onChange={value => setCategory(prev => prev === value ? '' : value)}
        options={[
          { value: '' as AssetKind | '', label: '全部类别' },
          ...activeKinds.map(k => ({ value: k as AssetKind | '', label: assetLabels[k] })),
        ]}
      />
    )}
    </>}
    {!positions.length && closedCount > 0 ? <section className="panel empty">
      <p>当前暂无持仓，已有 {closedCount} 个已清仓标的保存在交易历史中。</p>
      <button onClick={history}>查看交易历史</button>
    </section> : !shown.length ? <div className="panel empty">
      <p>{hasFilters ? '当前筛选下没有持仓记录' : '当前账本还没有持仓'}</p>
      {hasFilters && <button type="button" onClick={() => { setPlatform(''); setCategory('') }}>重置筛选</button>}
    </div> : compact ?
      <motion.div
        key="holdings-table"
        className="table-wrap panel"
        initial={{ opacity: 0, y: 4 }}
        animate={{ opacity: 1, y: 0 }}
        transition={TRANSITION_SWITCH}
      >
        <table><thead><tr>
          <th>标的与账户</th><th>估值来源与状态</th><th>原币市值 / 份额</th><th>人民币市值</th><th>未实现盈亏</th>
        </tr></thead><tbody>
          {shown.flatMap(({ p, rows }) => rows.map(a => <tr key={p.product_id + ':' + a.account_id}>
            <td><button className="link" onClick={() => open(p.product_id)}>{p.name} · {p.code}</button> <AssetTag kind={p.kind} /><small>{a.platform} / {a.account_name}</small></td>
            <td>{valuationSummary(a, p, hidden)}</td>
            <td>{money(a.market_value, hidden, p.currency)}<small>{p.kind === 'money' ? '平台余额' : numberText(a.quantity, hidden)}</small></td>
            <td>{money(a.market_value_cny, hidden)}</td><td><Pnl value={a.unrealized_cny} hidden={hidden} /></td>
          </tr>))}
        </tbody></table>
      </motion.div> :
      <motion.div
        key={shown.length > 16 ? `bento:${effectivePlatform}:${effectiveCategory}` : 'bento-live'}
        className="bento"
        initial={shown.length > 16 ? { opacity: 0 } : false}
        animate={{ opacity: 1 }}
        transition={TRANSITION_SWITCH}
      >
        {shown.map(({ p, rows }) => {
          const animateLayout = shown.length <= 16
          const balance = (key: 'market_value' | 'market_value_cny' | 'unrealized_cny' | 'quantity' | 'cost_cny') => rows.length === p.accounts.length
            ? p[key] : rows.length === 1 ? rows[0][key] : null
          const split = rows.length > 1 && rows.length < p.accounts.length
          const cost = balance('cost_cny')
          const pnl = balance('unrealized_cny')
          const pending = rows.flatMap(a => [a.valuation, a.fx]).find(q => q.status === 'pending_valuation')
          const rate = !hidden && p.kind !== 'money' && cost != null && pnl != null && new Exact(cost).gt(0)
            ? <ReturnBadge cost={cost} pnl={pnl} /> : null
          const content = (
            <>
              <div className="split holding-header">
                <div>
                  <button className="link asset-name" onClick={e => { e.stopPropagation(); open(p.product_id) }}>{p.name}</button>
                  <small className="security-meta"><AssetTag kind={p.kind} />{p.code} · {[...new Set(rows.map(a => a.platform))].join(' + ')}{(pending || rate) && <> · {rows.length} 个账户</>}</small>
                </div>
                {pending ? <Status quote={pending} /> : rate ?? <span className="badge">{rows.length} 个账户</span>}
              </div>
              {split ? <Metrics items={rows.map(a => [a.account_name, money(a.market_value_cny, hidden)])} /> :
                <Metrics items={[
                  ['人民币市值', balance('market_value_cny') == null ? '待估值' : money(balance('market_value_cny'), hidden)],
                  [p.kind === 'money' ? '平台余额' : '原币市值 / 份额', <>{money(balance('market_value'), hidden, p.currency)}
                    {p.kind !== 'money' && <small>{numberText(balance('quantity'), hidden)} 份</small>}</>],
                  ['未实现盈亏', pnl == null ? '待估值' : <Pnl value={pnl} hidden={hidden} />],
                ]} />}
              {rows.map(a => valuationSummary(a, p, hidden))}
              {p.kind === 'money' && update && <button onClick={e => { e.stopPropagation(); update(p.product_id, rows.length === 1 ? rows[0].account_id : undefined) }}>更新余额</button>}
            </>
          )
          return animateLayout ? (
            <motion.article
              layout="position"
              className="panel holding clickable"
              key={p.product_id}
              initial={{ opacity: 0, scale: 0.985 }}
              animate={{ opacity: 1, scale: 1 }}
              transition={SPRING_REVEAL}
              onClick={() => open(p.product_id)}
            >
              {content}
            </motion.article>
          ) : (
            <article
              className="panel holding clickable"
              key={p.product_id}
              onClick={() => open(p.product_id)}
            >
              {content}
            </article>
          )
        })}
      </motion.div>}
    </>}
  </>
}

function Provenance({ title, quote, hidden, moneyCurrency, precision = 4, annualized }: {
  title: string; quote: Quote; hidden: boolean; moneyCurrency?: string; precision?: number; annualized?: boolean
}) {
  const items: [string, ReactNode][] = [
    ['当前采用值', moneyCurrency ? money(quote.value, hidden, moneyCurrency, false, precision) : numberText(quote.value, hidden, precision)],
    ['来源', sourceLabel(quote)],
    ['业务日期', quote.business_date ?? '待更新'],
    ...(quote.as_of ? [['行情时间', quote.as_of] as [string, ReactNode]] : []),
    ...(quote.session ? [['交易时段', sessionLabels[quote.session] ?? quote.session] as [string, ReactNode]] : []),
    ['服务端获取时间', quote.fetched_at ?? '待获取'],
    ...(annualized ? [['七日年化', quote.annualized == null ? '—' : numberText(quote.annualized, false, 4) + '%'] as [string, ReactNode]] : []),
  ]
  return <section className="subpanel">
    <div className="split"><h3>{title}</h3><Status quote={quote} /></div>
    {quote.status === 'pending_valuation' && <p className="muted">正在等待下次行情或净值任务拉取。</p>}
    <Metrics items={items} />
  </section>
}
export function Detail({ client, version, positions, closedPositions, selected, select, hidden, record, ledgerNames, showLedger }: {
  client: Client; version: number; positions: Position[]; closedPositions: Position[]; selected: number | null; select: (id: number) => void; hidden: boolean
  record?: (id: number, accountId?: number) => void; ledgerNames?: Record<number, string>; showLedger?: boolean
}) {
  const all = [...positions, ...closedPositions]
  const p = all.find(row => row.product_id === selected) ?? all[0]
  if (!p) return <div className="panel empty">录入交易后可在这里核对标的与估值溯源</div>
  const closed = closedPositions.find(row => row.product_id === p.product_id)
  const accounts = closed && closed !== p ? [...p.accounts, ...closed.accounts] : p.accounts
  const ledgerTag = (id: number) => showLedger ? ' · ' + (ledgerNames?.[id] ?? '账本') : ''
  const balanceItems = (row: Position | AccountPosition): [string, ReactNode][] => [
    ['总盈亏', <Pnl value={row.total_pnl_cny} hidden={hidden} />],
    ['人民币市值', row.market_value_cny == null ? '待估值' : money(row.market_value_cny, hidden)], ['原币市值', row.market_value == null ? '待估值' : money(row.market_value, hidden, p.currency)],
    ['未实现盈亏', <Pnl value={row.unrealized_cny} hidden={hidden} />],
    ['已实现盈亏', <Pnl value={row.realized_cny} hidden={hidden} />],
    ['累计净分红', money(row.dividends_cny, hidden)], ['原币成本', money(row.cost, hidden, p.currency)],
    ...(p.currency === 'CNY' ? [] : [
      ['原币未实现盈亏', money(row.unrealized, hidden, p.currency, true)],
      ['原币已实现盈亏', money(row.realized, hidden, p.currency, true)],
      ['原币净分红', money(row.dividends, hidden, p.currency)],
    ] as [string, ReactNode][]),
  ]
  const closedOnly = closedPositions.filter(row => !positions.some(a => a.product_id === row.product_id))
  return <>
    {all.length > 1 && <div className="actions"><label>当前标的<select value={p.product_id} onChange={e => select(Number(e.target.value))}>
      {!!positions.length && <optgroup label="当前持仓">{positions.map(row => <option key={row.product_id} value={row.product_id}>{row.name} · {row.code}</option>)}</optgroup>}
      {!!closedOnly.length && <optgroup label="已清仓">{closedOnly.map(row =>
        <option key={row.product_id} value={row.product_id}>{row.name} · {row.code}</option>)}</optgroup>}
    </select></label></div>}
    <motion.div
      key={p.product_id}
      initial={{ opacity: 0, y: 5 }}
      animate={{ opacity: 1, y: 0 }}
      transition={TRANSITION_SWITCH}
      style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr)', gap: 12 }}
    >
      <section className="panel">
        <div className="split"><div><h2>{p.name} {closed && <span className="badge">{p === closed ? "已清仓" : "部分账户已清仓"}</span>} <small>{p.market} · {p.code}</small></h2>
          <p className="muted">{assetLabels[p.kind]} · {costLabels[p.kind]} · {p.currency}</p></div>
          {record && <button className="primary icon-btn" onClick={() => record(p.product_id, p.accounts.length === 1 ? p.accounts[0].account_id : undefined)}>
            {p.kind === 'money' ? '更新余额' : <><AppIcon name="plus" tier="sm" strokeWidth={2.1} /><span>记录该标的</span></>}</button>}</div>
        {closed && p !== closed && <h3>持仓账户</h3>}
        <Metrics items={balanceItems(p)} />
        {closed && p !== closed && <><h3>已清仓账户</h3><Metrics items={balanceItems(closed)} /></>}
      </section>
      <InvestmentHistory key={p.product_id} position={{ ...p, accounts }} client={client} version={version} hidden={hidden} ledgerNames={ledgerNames} showLedger={showLedger} />
      <h2>跨账户核对</h2>
      {accounts.map(a => <section className="panel" key={a.account_id}>
        <div className="split"><h3>{a.account_name} {closed?.accounts.includes(a) && <span className="badge">已清仓</span>} <small>{a.platform}{ledgerTag(a.ledger_id)}</small></h3>
          <span className="badge">{a.snapshot_ready ? '今日快照已保存' : '今日快照待保存'}</span></div>
        <Metrics items={[...balanceItems(a), ...(p.kind === 'money' ?
          [['累计货基收益', money(a.money_income, hidden)] as [string, ReactNode]] :
          [['持仓份额', numberText(a.quantity, hidden)], ['原币均价', money(a.average_cost, hidden, p.currency, false, 4)]] as [string, ReactNode][])]} />
        {!closed?.accounts.includes(a) && <div className="bento">
          <Provenance title={p.kind === 'money' ? '最近手工校对' : '估值溯源'} quote={a.valuation} hidden={hidden} moneyCurrency={p.currency} precision={priceDigits(p.kind)} />
          {p.currency === 'CNY' ? <section className="subpanel"><h3>人民币折算</h3><p>原币 CNY 无需折算</p></section> :
            <Provenance title={p.currency + "/CNY 折算参考汇率"} quote={a.fx} hidden={hidden} />}
          {a.public_yield && <Provenance title="公开万份收益" quote={a.public_yield} hidden={hidden} annualized />}
        </div>}
        {!!a.lots.length && (
          <Collapsible defaultOpen title={(p.kind === 'us_stock' || p.kind === 'hk_stock') ? 'FIFO 剩余成本批次' : '加权平均成本池'}>
            <div className="table-wrap"><table><thead><tr><th>业务日 / 类型</th><th>剩余份额</th><th>原币单位成本</th><th>原币成本</th><th>业务日汇率</th><th>人民币成本</th></tr></thead>
              <tbody>{a.lots.map((lot, index) => <tr key={index}><td>{lot.date} · {(p.kind === 'us_stock' || p.kind === 'hk_stock') ? tradeLabels[lot.kind] : '加权平均成本'}</td>
                <td>{numberText(lot.quantity, hidden)}</td><td>{money(lot.unit_cost, hidden, p.currency, false, 4)}</td>
                <td>{money(lot.cost, hidden, p.currency)}</td><td>{numberText(lot.fx_rate, hidden, 4)}</td><td>{money(lot.cost_cny, hidden)}</td></tr>)}</tbody>
            </table></div>
          </Collapsible>
        )}
        {!!a.reinvestments.length && (
          <Collapsible defaultOpen title="分红再投记录">
            <div className="table-wrap"><table>
              <thead><tr><th>业务日期</th><th>净分红再投金额</th><th>新增份额</th></tr></thead>
              <tbody>{a.reinvestments.map(r => <tr key={r.trade_id}><td>{r.date}</td><td>{money(r.amount, hidden, p.currency)}</td>
                <td>{numberText(r.quantity, hidden)}</td></tr>)}</tbody>
            </table></div>
          </Collapsible>
        )}
      </section>)}
    </motion.div>
  </>
}

function tradeMetrics(t: Trade, hidden: boolean): [string, ReactNode][] {
  const fields: [string, ReactNode][] = []
  const add = (label: string, value: Amount) => {
    if (value != null) fields.push([label, numberText(value, hidden)])
  }
  add('份额', t.quantity)
  add('单价', t.price)
  add(t.kind === 'opening' ? '期初总成本' : '分红金额', t.amount)
  add('拆股倍数', t.ratio)
  add('平台余额', t.balance)
  add(t.income_mode === 'incremental' ? '新增收益' : '累计收益', t.income)
  if (t.kind !== 'split' && t.kind !== 'money_update') {
    add('费用 / 税费', t.fee)
    add(t.kind === 'reinvest' ? '净再投金额' : '原币发生额', t.cash)
    if (t.currency !== 'CNY') {
      fields.push([t.currency + '/CNY', <>{numberText(t.fx_rate, hidden, 4)} <Status quote={t.business_fx} /></>])
      fields.push(['人民币折算', money(t.cash_cny, hidden)])
      if (t.kind === 'sell') fields.push(['人民币已实现盈亏', money(t.realized_cny, hidden, 'CNY', true)])
    }
  }
  return fields
}

function InvestmentHistory({ position, client, version, hidden, ledgerNames, showLedger }: {
  position: Position; client: Client; version: number; hidden: boolean; ledgerNames?: Record<number, string>; showLedger?: boolean
}) {
  const [limit, setLimit] = useState(5)
  const ledgerIds = [...new Set(position.accounts.map(a => a.ledger_id))]
  const paths = ledgerIds.map(id => ledgerPath(id) + '/trades' + query({ product_id: position.product_id }))
  const result = useTrades(client, paths, version)
  const accounts = new Map(position.accounts.map(a => [a.account_id, a]))
  const rows = result?.rows?.filter(t => t.product_id === position.product_id && accounts.has(t.account_id))
  return <section className="panel history" aria-label="投资历史">
    <div className="split"><h2>投资历史</h2>{rows && <span className="muted">共 {rows.length} 笔 · 最新在前</span>}</div>
    {result?.error ? <Banner tone="error" role="alert">{result.error}</Banner> :
      !rows ? <p role="status">正在加载投资历史…</p> : !rows.length ? <p>暂无交易记录</p> :
      rows.slice(0, limit).map((t, idx) => {
        const a = accounts.get(t.account_id)!
        return <motion.article
          key={t.id}
          initial={idx >= 5 ? { opacity: 0, y: 4 } : false}
          animate={{ opacity: 1, y: 0 }}
          transition={TRANSITION_SWITCH}
        >
          <div>
            <span className="badge">{tradeLabels[t.kind]}</span> <time>{t.date}</time> · {t.currency}
            <small>{a.platform} / {a.account_name}{showLedger ? ' · ' + (ledgerNames?.[a.ledger_id] ?? '账本') : ''}</small>
          </div>
          <Metrics items={tradeMetrics(t, hidden)} />
        </motion.article>
      })}
    {rows && rows.length > limit && <button onClick={() => setLimit(limit + 20)}>查看更多交易（剩余 {rows.length - limit} 笔）</button>}
  </section>
}
