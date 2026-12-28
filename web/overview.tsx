import { useLayoutEffect, useRef, useState, type MutableRefObject, type ReactNode } from 'react'
import type { Account, Amount, AssetKind, Client, Portfolio, Position, Quote } from './api'
import { assetLabels, Exact, money, numberText, sessionLabels, sign, sourceLabel } from './format'
import { ActionLabel, MaskedValue, PillStrip, Segmented } from './motion-primitives'
import { useResource } from './resources'
import { AssetTag, Pnl, priceDigits, Status, tags } from './portfolio'
import { AssetTrend, PriceTrend, useCardPreview, type TrendDay, type TrendRange } from './trend'
import { AppIcon } from './icons'
import { Pin, ArrowUpRight, ChevronRight, Coins, Wallet } from 'lucide-react'
import { compareHoldings, latestTrade, parseOrder, type HoldingOrder, type HoldingSort } from './holding-order'
import { HoldingSortPicker } from './holding-sort'
import './overview.css'

type Category = AssetKind | 'cash'
type Decimalish = InstanceType<typeof Exact>
const kinds = Object.keys(assetLabels) as AssetKind[]
const categoryLabel = (key: Category) => key === 'cash' ? '现金' : tags[key]

function sumExact(values: Amount[]): Amount {
  if (!values.length || values.some(v => v == null)) return null
  return values.reduce((sum, v) => sum.plus(v!), new Exact(0)).toFixed()
}

function returnRate(cost: Amount, pnl: Amount) {
  if (cost == null || pnl == null || !new Exact(cost).gt(0)) return null
  return new Exact(pnl).div(cost).times(100).toFixed()
}

function Rate({ value }: { value: string }) {
  const direction = sign(value, 2)
  const label = numberText(value, false, 2, '', true) + '%'
  return <span className={'return-rate tnum' + (direction > 0 ? ' gain' : direction < 0 ? ' loss' : '')}
    title="未实现收益率" aria-label={'未实现收益率 ' + label}>{label}</span>
}

function heldReturn(positions: Position[]) {
  const rows = positions.filter(p => p.kind !== 'money')
  return returnRate(sumExact(rows.map(p => p.cost_cny)), sumExact(rows.map(p => p.unrealized_cny)))
}

/** Positive, valued assets only: unknown and negative amounts are reported beside the band, never drawn. */
export function allocate(report: Portfolio) {
  const amounts = kinds.map(kind => ({
    key: kind as Category,
    amount: report.positions.filter(p => p.kind === kind).flatMap(p => p.accounts)
      .reduce((sum, a) => a.market_value_cny != null && new Exact(a.market_value_cny).gt(0) ? sum.plus(a.market_value_cny) : sum, new Exact(0)),
  }))
  if (report.totals.cash_cny != null) amounts.push({ key: 'cash', amount: new Exact(report.totals.cash_cny) })
  const slices = amounts.filter(item => item.amount.gt(0)).sort((a, b) => b.amount.comparedTo(a.amount))
  return { slices, total: slices.reduce((sum, item) => sum.plus(item.amount), new Exact(0)) }
}

export function AllocationBand({ slices, selected, onSelect }: {
  slices: { key: string; share: Decimalish }[]; selected?: string; onSelect?: (key: string) => void
}) {
  return <div className="band" aria-hidden="true">
    {slices.map((item, i) => <i key={item.key} onClick={onSelect && (() => onSelect(item.key))}
      className={(selected && selected !== item.key ? 'dimmed' : '') + (onSelect ? ' selectable' : '')}
      style={{ flexGrow: item.share.toNumber(), background: item.key === 'cash' ? 'var(--cash-fill)' : `var(--k${i + 1})` }} />)}
  </div>
}

function NetAssets({ value }: { value: string }) {
  const [, lead, integer, fraction = ''] = /^(-?¥)([\d,]+)(\.\d+)?$/.exec(money(value, false)) ?? []
  // Reserve room for the currency sign and cents on narrow screens.
  const size = integer.length > 8 ? `clamp(22px, ${145 / (integer.length + 3)}cqw, 1em)` : undefined
  return <span style={{ fontSize: size }}><span className="net-currency">{lead}</span>{integer}<span className="net-fraction">{fraction}</span></span>
}

function quoteNote(quote: Quote) {
  const date = (quote.business_date ?? quote.as_of)?.slice(5, 10)
  return [quote.session && sessionLabels[quote.session], date].filter(Boolean).join(' ') || sourceLabel(quote)
}

export type OverviewSnapshot = {
  path: string; category: Category | ''; platform: string; compact: boolean; range: TrendRange
  scroll: number; expanded: boolean; tableScroll: number
}

type CashBalance = { account_id: number; currency: string; amount: string; fx: Quote }
const cashBalances = (data: { balances: CashBalance[] }) =>
  data.balances.filter(b => !new Exact(b.amount).eq(0))

function CashPreview({ client, path, accounts }: { client: Client; path: string; accounts: Account[] }) {
  const { element, result } = useCardPreview(client, path + '/funds', cashBalances)
  return <div className="cash-preview" ref={element}>
    {result?.slice(0, 3).map(b => {
      const account = accounts.find(a => a.id === b.account_id)
      return <div key={b.account_id + b.currency}>
        <span title={account?.name}>{account?.platform ?? account?.name ?? '账户 ' + b.account_id} · {b.currency}</span>
        <span>{b.currency !== 'CNY' && b.fx.status !== 'fresh' && <Status quote={b.fx} />} {money(b.amount, false, b.currency)}</span>
      </div>
    })}
    {result && result.length > 3 && <small>另有 {result.length - 3} 项余额</small>}
  </div>
}

export function Overview({ userId, report, client, path, version, hidden, history, funds, open: openProduct, update, onboarding,
  accounts = [], restore, valuation, alertNote, fx, onAnalysis }: {
  userId: number; report: Portfolio; client: Client; path: string; version: number; hidden: boolean
  history: () => void; funds: () => void; open: (id: number, account?: number) => void
  update?: (id: number, accountId?: number) => void; onboarding?: boolean
  accounts?: Account[]; restore?: MutableRefObject<OverviewSnapshot | null>
  valuation?: ReactNode; alertNote?: ReactNode; fx?: ReactNode; onAnalysis?: () => void
}) {
  const [saved] = useState(() => restore?.current?.path === path ? restore.current : null)
  const [platform, setPlatform] = useState(saved?.platform ?? '')
  const [category, setCategory] = useState<Category | ''>(saved?.category ?? '')
  const [compact, setCompact] = useState(() => saved?.compact ??
    (!window.matchMedia('(max-width: 767px)').matches && localStorage.getItem('wealth.layout') === 'table'))
  const orderKey = 'wealth.holdings.' + userId + ':' + path
  const [order, setOrder] = useState(() => {
    try { return parseOrder(localStorage.getItem(orderKey)) } catch { return parseOrder(null) }
  })
  const { sort, pins } = order
  const pinned = new Set(pins)
  const saveOrder = (next: HoldingOrder) => {
    setOrder(next)
    try { localStorage.setItem(orderKey, JSON.stringify(next)) } catch { /* Keep in-memory preferences. */ }
  }
  const setSort = (sort: HoldingSort) => saveOrder({ sort, pins })
  const pinButton = ({ product_id: id, name }: Position) => {
    const active = pinned.has(id)
    const label = active ? '取消置顶' : '置顶'
    return <button type="button" className="holding-pin" title={label} aria-label={label + ' ' + name}
      aria-pressed={active} onClick={event => {
        event.stopPropagation()
        saveOrder({ sort, pins: active ? pins.filter(pin => pin !== id) : [...pins, id] })
      }}><Pin size={16} fill={active ? 'currentColor' : 'none'} /></button>
  }
  const [range, setRange] = useState<TrendRange>(saved?.range ?? 'all')
  const [expanded, setExpanded] = useState(saved?.expanded ?? false)
  const table = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    if (!saved) return
    if (restore) restore.current = null
    window.scrollTo(0, saved.scroll)
    if (table.current) table.current.scrollLeft = saved.tableScroll
  }, [restore, saved])
  const open = (id: number, account?: number) => {
    if (restore) restore.current = { path, platform, category, compact, range, expanded,
      scroll: window.scrollY, tableScroll: table.current?.scrollLeft ?? 0 }
    openProduct(id, account)
  }
  const [retry, setRetry] = useState(0)
  const { totals, positions } = report
  const closedCount = report.closed_positions?.length ?? 0
  const cashUnknown = totals.cash_cny === null || totals.cash_income_cny === null
  const hasCash = cashUnknown || !new Exact(totals.cash_cny!).eq(0) || !new Exact(totals.cash_income_cny!).eq(0)
  // A ledger may track cash before its first holding; only a truly empty one has no series to show.
  const empty = onboarding && !hasCash
  // Privacy mode must not load the series at all, matching the analysis page.
  const analysis = useResource<{ days: TrendDay[] }>(client, hidden || empty ? null : path + '/analysis?benchmark=3&compact=true', version + retry)
  const days = analysis.data?.days
  const latest = days && days.length > 1 ? days[days.length - 1] : undefined

  const quoteDate = positions.filter(p => p.kind !== 'money').flatMap(p => p.accounts)
    .map(a => (a.valuation.business_date ?? a.valuation.as_of)?.slice(0, 10)).filter(Boolean).sort().at(-1)

  const negativeCash = totals.cash_cny != null && new Exact(totals.cash_cny).lt(0)
  const unvalued = positions.flatMap(p => p.accounts).filter(a => a.market_value_cny == null).length
  const { slices, total } = allocate(report)
  const present: Category[] = [...kinds.filter(k => positions.some(p => p.kind === k)), ...(hasCash ? ['cash' as const] : [])]
  // Size order and shade both reveal relative weights, so privacy mode falls back to a fixed neutral order.
  const legend = hidden ? present : [...slices.map(s => s.key), ...present.filter(key => !slices.some(s => s.key === key))]
  const color = (key: Category) => {
    const rank = hidden ? -1 : slices.findIndex(s => s.key === key)
    return rank < 0 ? 'var(--border)' : key === 'cash' ? 'var(--cash-fill)' : `var(--k${rank + 1})`
  }
  const share = (value: Amount) => hidden ? '****' : value == null || !total.gt(0) || new Exact(value).lt(0) ? '—'
    : new Exact(value).div(total).times(100).toFixed(1) + '%'

  const platforms = [...new Set(positions.flatMap(p => p.accounts.map(a => a.platform)))]
  const activePlatform = platforms.includes(platform) ? platform : ''
  const activeCategory = category && present.includes(category) ? category : ''
  const selectCategory = (key: string) => setCategory(prev => prev === key ? '' : key as Category)
  const rows = positions
    .filter(p => !activeCategory || p.kind === activeCategory)
    .map(p => {
      const accounts = p.accounts.filter(a => !activePlatform || a.platform === activePlatform)
      const whole = accounts.length === p.accounts.length
      const pick = (field: 'market_value_cny' | 'quantity' | 'cost_cny' | 'unrealized_cny') => whole ? p[field] : sumExact(accounts.map(a => a[field]))
      const pnl = p.kind === 'money' ? sumExact(accounts.map(a => a.money_income)) : pick('unrealized_cny')
      return {
        p, accounts, value: pick('market_value_cny'), quantity: pick('quantity'), pnl,
        rate: hidden || p.kind === 'money' ? null : returnRate(pick('cost_cny'), pnl),
        date: latestTrade(accounts),
      }
    })
    .filter(row => row.accounts.length)
    .sort(compareHoldings(sort, pinned, hidden))
  // Cash is only reported for the whole ledger, so it cannot be attributed to one platform here.
  const showCash = hasCash && !activePlatform && (!activeCategory || activeCategory === 'cash')
  const heldRate = hidden ? null : heldReturn(positions)

  const sortHeader = (key: HoldingSort['key'], label: string) => {
    const active = !hidden && sort.key === key
    return <th className="num" aria-sort={active ? sort.ascending ? 'ascending' : 'descending' : undefined}>
      {hidden ? label : <button type="button" className="sort" aria-label={'按' + label + '排序'}
        onClick={() => setSort({ key, ascending: active ? !sort.ascending : false })}>
        {label}<span aria-hidden="true">{active ? sort.ascending ? '↑' : '↓' : ''}</span></button>}
    </th>
  }
  const updateButton = (p: Position, accountId?: number) => <button type="button" className="link"
    onClick={e => { e.stopPropagation(); update!(p.product_id, accountId) }}><AppIcon name="penLine" tier="xs" /> 更新余额</button>

  return <div className="overview-page">
    <div className="overview-summary">
    <section className="hero overview-card" aria-label="资产总览指标">
      <div className="hero-main">
        <div className="hero-label"><span>净资产</span>
          <small>人民币{quoteDate && ' · 行情截至 ' + quoteDate.slice(5, 7) + '月' + quoteDate.slice(8) + '日'}</small>
          {valuation}
        </div>
        <strong className={'net' + (totals.net_assets_cny === null ? ' pending' : '')}>
          <MaskedValue hidden={hidden}>
            {hidden ? '****' : totals.net_assets_cny === null ? '部分资产待估值' : <NetAssets value={totals.net_assets_cny} />}
          </MaskedValue>
        </strong>
        {totals.market_value_cny === null && <p className="muted tnum">已估值持仓 {money(totals.known_market_value_cny, hidden)}，另有 {unvalued} 项待估值</p>}
        {cashUnknown && <p className="warn">部分现金缺少汇率，暂无法折算，请在「财务 → 现金」中查看。</p>}
        <dl className="facts">
          {!empty && <div><dt title="较前一日，已扣除资金进出">当日净收益<span className="sr-only">（较前一日）</span></dt><dd><MaskedValue hidden={hidden}>
            {hidden ? '****' : analysis.loading && !days ? <span className="muted">计算中</span> : latest?.gain == null ? '—' : <Pnl value={latest.gain} hidden={false} />}
          </MaskedValue></dd></div>}
          <div><dt>累计盈亏</dt><dd><MaskedValue hidden={hidden}><Pnl value={totals.net_pnl_cny} hidden={hidden} /></MaskedValue></dd></div>
          {hasCash && <div><dt>其中现金</dt><dd><MaskedValue hidden={hidden}>{money(totals.cash_cny, hidden)}</MaskedValue></dd></div>}
        </dl>
      </div>
      {!empty && !hidden && <AssetTrend days={days} range={range} setRange={setRange} loading={analysis.loading}
        error={analysis.error} retry={() => setRetry(n => n + 1)} />}
      {hidden && !empty && <div className="trend-hidden"><AppIcon name="eyeOff" tier="lg" />金额已隐藏</div>}
    </section>
    <div className="overview-aside">
      <section className={'overview-card composition' + (expanded ? ' expanded' : '')}>
      <div className="overview-heading">
        <h2><AppIcon name="layers" tier="md" />收益构成</h2>
        {onAnalysis && <button className="link overview-analysis" type="button" onClick={onAnalysis}>查看收益 <ChevronRight size={14} /></button>}
        {!expanded && <span className="composition-total tnum">
          <span className="sr-only">累计盈亏</span>
          <MaskedValue hidden={hidden}><Pnl value={totals.net_pnl_cny} hidden={hidden} /></MaskedValue>
        </span>}
        <button className="link composition-toggle" type="button" aria-expanded={expanded} onClick={() => setExpanded(!expanded)}>
          <ActionLabel>{expanded ? '收起' : '展开明细'}</ActionLabel>
          <AppIcon name="chevronDown" tier="xs" />
        </button>
      </div>
      <div className="breakdown-reveal">
        <dl className="breakdown" aria-label="收益构成">
          <div><dt>未实现盈亏</dt><dd><MaskedValue hidden={hidden}><Pnl value={totals.unrealized_cny} hidden={hidden} /></MaskedValue>{heldRate && <Rate value={heldRate} />}</dd></div>
          <div><dt>已实现盈亏</dt><dd><MaskedValue hidden={hidden}><Pnl value={totals.realized_cny} hidden={hidden} /></MaskedValue></dd></div>
          <div><dt>累计净分红</dt><dd><MaskedValue hidden={hidden}>{money(totals.dividends_cny, hidden)}</MaskedValue></dd></div>
          {hasCash && <div title="利息减独立费用及税费，已计入累计盈亏，不含现金汇兑"><dt>现金净收益</dt><dd><MaskedValue hidden={hidden}>{money(totals.cash_income_cny, hidden)}</MaskedValue></dd></div>}
          <div><dt>累计盈亏</dt><dd><MaskedValue hidden={hidden}><Pnl value={totals.net_pnl_cny} hidden={hidden} /></MaskedValue></dd></div>
        </dl>
      </div>
    </section>
    {present.length > 0 && <section className="allocation overview-card" aria-label="资产分布">
      <h2><AppIcon name="overview" tier="md" />资产配置</h2>
      {!hidden && total.gt(0) && <AllocationBand selected={activeCategory} onSelect={selectCategory}
        slices={slices.map(s => ({ key: s.key, share: s.amount.div(total) }))} />}
      <div className="band-legend">
        {legend.map(key => {
          const slice = slices.find(s => s.key === key)
          return <button key={key} type="button" aria-pressed={activeCategory === key} onClick={() => selectCategory(key)}
            className={activeCategory && activeCategory !== key ? 'dimmed' : undefined}>
            <i style={{ background: color(key) }} aria-hidden="true" />
            <span>{categoryLabel(key)}</span>
            {!hidden && <strong className="tnum">{slice ? slice.amount.div(total).times(100).toFixed(1) + '%' : key === 'cash' ? '未计入' : '待估值'}</strong>}
          </button>
        })}
      </div>
      {!hidden && (unvalued > 0 || negativeCash || totals.cash_cny === null) && <small>
        占比仅按已估值的正资产计算{unvalued > 0 && `，${unvalued} 项待估值未计入`}{negativeCash && `，负现金 ${money(totals.cash_cny, false)} 未计入`}{totals.cash_cny === null && '，现金待汇率未计入'}。
      </small>}
    </section>}

    </div>
    </div>
    {alertNote}
    {!empty && <section className="holdings">
      <div className="holdings-bar">
        <h2><AppIcon name="candlestick" tier="lg" />持仓</h2>
        {!!present.length && <PillStrip<Category | ''> className="scrollable category-filter" ariaLabel="类别筛选" value={activeCategory}
          onChange={selectCategory} options={[{ value: '', label: '全部' }, ...present.map(value => ({ value, label: categoryLabel(value) }))]} />}
        {platforms.length > 1 && <PillStrip className="scrollable platform-filter" ariaLabel="平台筛选" value={activePlatform}
          onChange={value => setPlatform(prev => prev === value ? '' : value)}
          options={['', ...platforms].map(value => ({ value, label: value || '全部' }))} />}
        <div className="holdings-tools">
          {closedCount > 0 && <button type="button" className="link" onClick={history}>已清仓 {closedCount}</button>}
          {!hidden && positions.length > 1 && <HoldingSortPicker sort={sort} onChange={setSort} />}
          {positions.length > 0 && <Segmented ariaLabel="持仓布局" value={compact}
            onChange={value => {
              setCompact(value)
              if (!window.matchMedia('(max-width: 767px)').matches) localStorage.setItem('wealth.layout', value ? 'table' : 'cards')
            }}
            options={[{ value: false, label: '卡片', icon: 'grid' }, { value: true, label: '对账表', icon: 'table' }]} />}
        </div>
      </div>

      {!rows.length && !showCash ? <div className="empty">
        {!positions.length && closedCount > 0
          ? <><p>当前暂无持仓，已有 {closedCount} 个已清仓标的保存在交易历史中。</p><button type="button" onClick={history}>查看交易历史</button></>
          : activePlatform || activeCategory
            ? <><p>当前筛选下没有持仓记录</p><button type="button" onClick={() => { setPlatform(''); setCategory('') }}>重置筛选</button></>
            : <p>当前账本还没有持仓</p>}
      </div> : compact ? <div className="table-wrap overview-card" ref={table} role="region" aria-label="紧凑对账表" tabIndex={0}>
        <table className="reconcile-table">
          <thead><tr><th>标的与账户</th><th>估值来源与状态</th><th className="num">原币市值与份额</th>
            {sortHeader('value', '人民币市值')}{sortHeader('pnl', '未实现盈亏')}<th className="num">操作</th></tr></thead>
          <tbody>
            {rows.flatMap(({ p, accounts }) => accounts.map(a => {
              const rate = hidden || p.kind === 'money' ? null : returnRate(a.cost_cny, a.unrealized_cny)
              const date = (a.valuation.business_date ?? a.valuation.as_of)?.slice(5, 10)
              return <tr key={p.product_id + ':' + a.account_id}>
                <td><div className="asset-cell"><i style={{ background: color(p.kind) }} aria-hidden="true" /><div>
                  <button type="button" className="link asset-name" onClick={() => open(p.product_id, a.account_id)}>{p.name}</button>
                  <small>{p.kind === 'money' ? '货币基金' : p.code} · {a.platform} / {a.account_name}</small>
                </div></div></td>
                <td>{p.kind === 'money'
                  ? <>{a.valuation.status === 'pending_valuation' ? <Status quote={a.valuation} /> : date ? '校对 ' + date : '手工校对'}<small>手填余额</small></>
                  : <>{a.valuation.status === 'pending_valuation' ? '等待行情或净值' : money(a.valuation.value, hidden, p.currency, false, priceDigits(p.kind))}
                    <small>{a.valuation.status !== 'fresh' && <><Status quote={a.valuation} /> </>}{sourceLabel(a.valuation)}{date ? ' · ' + date : ''}
                      {p.currency !== 'CNY' && a.fx.status !== 'fresh' && <> · 汇率 <Status quote={a.fx} /></>}</small></>}</td>
                <td className="num">{money(a.market_value, hidden, p.currency)}
                  {p.kind !== 'money' && <small>{numberText(a.quantity, hidden)}{p.kind.endsWith('_stock') ? ' 股' : ' 份'}</small>}</td>
                <td className="num"><strong>{a.market_value_cny == null ? '待估值' : money(a.market_value_cny, hidden)}</strong></td>
                <td className="num">{p.kind === 'money' ? <><Pnl value={a.money_income} hidden={hidden} /><small>累计收益</small></>
                  : <>{a.unrealized_cny == null ? '待估值' : <Pnl value={a.unrealized_cny} hidden={hidden} />}{rate && <small><Rate value={rate} /></small>}</>}</td>
                <td className="num">{pinButton(p)}{p.kind === 'money' && update ? updateButton(p, a.account_id)
                  : <button type="button" className="link" onClick={() => open(p.product_id, a.account_id)}>核对</button>}</td>
              </tr>
            }))}
            {showCash && <tr className="cash-row">
              <td>现金<small>各账户折合人民币</small></td>
              <td>{totals.cash_cny === null ? '待汇率' : '账户余额'}</td><td className="num">—</td>
              <td className="num"><strong>{totals.cash_cny === null ? '待汇率' : money(totals.cash_cny, hidden)}</strong></td>
              <td className="num"><Pnl value={totals.cash_income_cny} hidden={hidden} /><small>现金净收益</small></td>
              <td className="num"><button className="link" type="button" onClick={funds}>核对现金</button></td>
            </tr>}
          </tbody>
        </table>
      </div> : <div className="holding-grid">
          {rows.map(({ p, accounts, value, quantity, rate, pnl }) => {
            const isMoney = p.kind === 'money'
            const lead = (accounts.find(a => a.valuation.status !== 'fresh') ?? accounts[0]).valuation
            const price = accounts.find(a => a.valuation.value != null)?.valuation.value
            const fx = p.currency === 'CNY' ? undefined : accounts.find(a => a.fx.status !== 'fresh')?.fx
            const stock = p.kind.endsWith('_stock')
            // The API supports a whole product or one account. Never mix in other platforms.
            const preview = !hidden && !isMoney && price != null && (!activePlatform || accounts.length === 1)
              ? path + '/products/' + p.product_id + '/chart' + (activePlatform ? '?account_id=' + accounts[0].account_id : '') : null
            return <article className="holding overview-card" key={p.product_id} onClick={() => open(p.product_id, accounts.length === 1 ? accounts[0].account_id : undefined)}>
              <div className="holding-head">
                <button type="button" className="link asset-name">
                  {isMoney ? <Coins size={16} /> : <AppIcon name={stock ? 'candlestick' : 'layers'} />}{p.name}
                </button>
                <div className="holding-actions">{rate && <Rate value={rate} />}{pinButton(p)}</div>
              </div>
              <div className="holding-meta"><AssetTag kind={p.kind} />{!isMoney && ' · ' + p.code} · {[...new Set(accounts.map(a => a.platform))].join('、')}{accounts.length > 1 && ` · ${accounts.length} 个账户`}</div>
              <strong className="holding-value">{value == null ? '待估值' : money(value, hidden)}</strong>
              <div className="holding-income">{isMoney && '累计收益 '}{pnl == null ? isMoney ? '—' : '待估值' : <Pnl value={pnl} hidden={hidden} />}
                {!hidden && <small>占比 {share(value)}</small>}
              </div>
              {preview && <PriceTrend key={preview + ':' + version} path={preview} client={client} />}
              <div className="holding-foot">
                <span title={'来源 ' + sourceLabel(lead)}>
                  {!isMoney && (price == null ? '待估值' : money(price, hidden, p.currency, false, priceDigits(p.kind)))}
                  {lead.status !== 'fresh' ? <Status quote={lead} /> : <span>{isMoney ? '校对 ' : ''}{quoteNote(lead)}</span>}
                  {fx && <> 汇率 <Status quote={fx} /></>}
                </span>
                {isMoney ? update ? updateButton(p, accounts.length === 1 ? accounts[0].account_id : undefined) : '手填余额'
                  : <span>{numberText(quantity, hidden)}{stock ? ' 股' : ' 份'}</span>}
              </div>
            </article>
          })}
          {showCash && <article className="cash-row overview-card" onClick={funds}>
            <div className="holding-head">
              <button type="button" className="link asset-name"><Wallet size={16} />现金</button>
              <ArrowUpRight size={16} />
            </div>
            <div className="holding-meta">各账户折合人民币{!hidden && ' · 占比 ' + share(totals.cash_cny)}</div>
            <strong className="holding-value">{totals.cash_cny === null ? '待汇率' : money(totals.cash_cny, hidden)}</strong>
            {!hidden && <CashPreview key={path + ':' + version} client={client} path={path} accounts={accounts} />}
          </article>}
      </div>}
    </section>}
    {fx}
  </div>
}
