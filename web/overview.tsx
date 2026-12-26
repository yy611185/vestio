import { useState, type ReactNode } from 'react'
import type { Amount, AssetKind, Client, Portfolio, Position, Quote } from './api'
import { assetLabels, Exact, money, numberText, sessionLabels, sign, sourceLabel } from './format'
import { MaskedValue, PillStrip, Segmented } from './motion-primitives'
import { useResource } from './pages'
import { AssetTag, Pnl, priceDigits, Status, tags } from './portfolio'
import { AssetTrend, type TrendDay } from './trend'

type Category = AssetKind | 'cash'
type SortKey = 'value' | 'pnl'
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
      style={{ flexGrow: item.share.toNumber(), background: `var(--k${i + 1})` }} />)}
  </div>
}

function NetAssets({ value }: { value: string }) {
  const [, lead, integer, fraction = ''] = /^(-?¥)([\d,]+)(\.\d+)?$/.exec(money(value, false)) ?? []
  return <><span className="net-currency">{lead}</span>{integer}<span className="net-fraction">{fraction}</span></>
}

function quoteNote(quote: Quote) {
  const date = (quote.business_date ?? quote.as_of)?.slice(5, 10)
  return [quote.session && sessionLabels[quote.session], date].filter(Boolean).join(' ') || sourceLabel(quote)
}

export function Overview({ report, client, path, version, hidden, history, funds, open, update, onboarding }: {
  report: Portfolio; client: Client; path: string; version: number; hidden: boolean
  history: () => void; funds: () => void; open: (id: number) => void
  update?: (id: number, accountId?: number) => void; onboarding?: boolean
}) {
  const [platform, setPlatform] = useState('')
  const [category, setCategory] = useState<Category | ''>('')
  const [compact, setCompact] = useState(() => !window.matchMedia('(max-width: 767px)').matches && localStorage.getItem('wealth.layout') === 'table')
  const [sort, setSort] = useState<{ key: SortKey; ascending: boolean }>({ key: 'value', ascending: false })
  const [retry, setRetry] = useState(0)
  const { totals, positions } = report
  const closedCount = report.closed_positions?.length ?? 0
  const cashUnknown = totals.cash_cny === null || totals.cash_income_cny === null
  const hasCash = cashUnknown || !new Exact(totals.cash_cny!).eq(0) || !new Exact(totals.cash_income_cny!).eq(0)
  // A ledger may track cash before its first holding; only a truly empty one has no series to show.
  const empty = onboarding && !hasCash
  // Privacy mode must not load the series at all, matching the analysis page.
  const analysis = useResource<{ days: TrendDay[] }>(client, hidden || empty ? null : path + '/analysis?benchmark=3', version + retry)
  const days = analysis.data?.days
  const latest = days && days.length > 1 ? days[days.length - 1] : undefined

  const negativeCash = totals.cash_cny != null && new Exact(totals.cash_cny).lt(0)
  const unvalued = positions.flatMap(p => p.accounts).filter(a => a.market_value_cny == null).length
  const { slices, total } = allocate(report)
  const present: Category[] = [...kinds.filter(k => positions.some(p => p.kind === k)), ...(hasCash ? ['cash' as const] : [])]
  // Size order and shade both reveal relative weights, so privacy mode falls back to a fixed neutral order.
  const legend = hidden ? present : [...slices.map(s => s.key), ...present.filter(key => !slices.some(s => s.key === key))]
  const color = (key: Category) => {
    const rank = hidden ? -1 : slices.findIndex(s => s.key === key)
    return rank < 0 ? 'var(--border)' : `var(--k${rank + 1})`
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
      return {
        p, accounts, value: pick('market_value_cny'), quantity: pick('quantity'), cost: pick('cost_cny'),
        pnl: p.kind === 'money' ? sumExact(accounts.map(a => a.money_income)) : pick('unrealized_cny'),
      }
    })
    .filter(row => row.accounts.length)
  if (!hidden) rows.sort((a, b) => {
    const [x, y] = [a[sort.key], b[sort.key]]
    if (x == null || y == null) return x === y ? 0 : x == null ? 1 : -1
    return new Exact(x).comparedTo(y) * (sort.ascending ? 1 : -1)
  })
  // Cash is only reported for the whole ledger, so it cannot be attributed to one platform here.
  const showCash = hasCash && !activePlatform && (!activeCategory || activeCategory === 'cash')
  const heldRate = hidden ? null : heldReturn(positions)

  const sortHeader = (key: SortKey, label: string) => {
    const active = !hidden && sort.key === key
    return <th className="num" aria-sort={active ? sort.ascending ? 'ascending' : 'descending' : undefined}>
      {hidden ? label : <button type="button" className="sort" aria-label={'按' + label + '排序'}
        onClick={() => setSort({ key, ascending: active ? !sort.ascending : false })}>
        {label}<span aria-hidden="true">{active ? sort.ascending ? '↑' : '↓' : ''}</span></button>}
    </th>
  }
  const updateButton = (p: Position, accountId?: number) => <button type="button" className="link"
    onClick={e => { e.stopPropagation(); update!(p.product_id, accountId) }}>更新余额</button>

  return <>
    <section className="hero" aria-label="资产总览指标">
      <div className="hero-main">
        <span className="hero-label">净资产</span>
        <strong className={'net' + (totals.net_assets_cny === null ? ' pending' : '')}>
          <MaskedValue hidden={hidden}>
            {hidden ? '****' : totals.net_assets_cny === null ? '部分资产待估值' : <NetAssets value={totals.net_assets_cny} />}
          </MaskedValue>
        </strong>
        {totals.market_value_cny === null && <p className="muted tnum">已估值持仓 {money(totals.known_market_value_cny, hidden)}，另有 {unvalued} 项待估值</p>}
        {cashUnknown && <p className="warn">部分现金缺少汇率，暂无法折算，请在资金与对账中查看。</p>}
        <dl className="facts">
          {!empty && <div><dt>较前一日</dt><dd><MaskedValue hidden={hidden}>
            {hidden ? '****' : analysis.loading && !days ? <span className="muted">计算中</span> : latest?.gain == null ? '—' : <Pnl value={latest.gain} hidden={false} />}
          </MaskedValue></dd></div>}
          <div><dt>累计盈亏</dt><dd><MaskedValue hidden={hidden}><Pnl value={totals.net_pnl_cny} hidden={hidden} /></MaskedValue></dd></div>
          {hasCash && <div><dt>其中现金</dt><dd><MaskedValue hidden={hidden}>{money(totals.cash_cny, hidden)}</MaskedValue></dd></div>}
        </dl>
      </div>
      <dl className="breakdown" aria-label="收益构成">
        <div><dt>未实现盈亏</dt><dd><MaskedValue hidden={hidden}><Pnl value={totals.unrealized_cny} hidden={hidden} /></MaskedValue>{heldRate && <Rate value={heldRate} />}</dd></div>
        <div><dt>已实现盈亏</dt><dd><MaskedValue hidden={hidden}><Pnl value={totals.realized_cny} hidden={hidden} /></MaskedValue></dd></div>
        <div><dt>累计净分红</dt><dd><MaskedValue hidden={hidden}>{money(totals.dividends_cny, hidden)}</MaskedValue></dd></div>
        {hasCash && <div title="利息减独立费用及税费，已计入累计盈亏，不含现金汇兑"><dt>现金净收益</dt><dd><MaskedValue hidden={hidden}>{money(totals.cash_income_cny, hidden)}</MaskedValue></dd></div>}
      </dl>
    </section>

    {!empty && !hidden && <AssetTrend days={days} loading={analysis.loading} error={analysis.error} retry={() => setRetry(n => n + 1)} />}

    {present.length > 0 && <section className="allocation" aria-label="资产分布">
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

    {!empty && <section className="holdings">
      <div className="holdings-bar">
        <h2>持仓 <small className="tnum">{rows.length} 项</small></h2>
        {platforms.length > 1 && <PillStrip className="scrollable" ariaLabel="平台筛选" value={activePlatform}
          onChange={value => setPlatform(prev => prev === value ? '' : value)}
          options={['', ...platforms].map(value => ({ value, label: value || '全部' }))} />}
        <div className="holdings-tools">
          {closedCount > 0 && <button type="button" className="link" onClick={history}>已清仓 {closedCount}</button>}
          {positions.length > 0 && <Segmented ariaLabel="持仓布局" value={compact}
            onChange={value => {
              setCompact(value)
              if (!window.matchMedia('(max-width: 767px)').matches) localStorage.setItem('wealth.layout', value ? 'table' : 'cards')
            }}
            options={[{ value: false, label: '列表' }, { value: true, label: '紧凑对账表' }]} />}
        </div>
      </div>

      {!rows.length && !showCash ? <div className="empty">
        {!positions.length && closedCount > 0
          ? <><p>当前暂无持仓，已有 {closedCount} 个已清仓标的保存在交易历史中。</p><button type="button" onClick={history}>查看交易历史</button></>
          : activePlatform || activeCategory
            ? <><p>当前筛选下没有持仓记录</p><button type="button" onClick={() => { setPlatform(''); setCategory('') }}>重置筛选</button></>
            : <p>当前账本还没有持仓</p>}
      </div> : compact ? <div className="table-wrap" role="region" aria-label="紧凑对账表" tabIndex={0}>
        <table className="reconcile-table">
          <thead><tr><th>标的与账户</th><th>估值来源与状态</th><th className="num">原币市值与份额</th>
            {sortHeader('value', '人民币市值')}{sortHeader('pnl', '未实现盈亏')}<th className="num">操作</th></tr></thead>
          <tbody>
            {rows.flatMap(({ p, accounts }) => accounts.map(a => {
              const rate = hidden || p.kind === 'money' ? null : returnRate(a.cost_cny, a.unrealized_cny)
              const date = (a.valuation.business_date ?? a.valuation.as_of)?.slice(5, 10)
              return <tr key={p.product_id + ':' + a.account_id}>
                <td><div className="asset-cell"><i style={{ background: color(p.kind) }} aria-hidden="true" /><div>
                  <button type="button" className="link asset-name" onClick={() => open(p.product_id)}>{p.name}</button>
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
                <td className="num">{p.kind === 'money' && update ? updateButton(p, a.account_id)
                  : <button type="button" className="link" onClick={() => open(p.product_id)}>核对</button>}</td>
              </tr>
            }))}
          </tbody>
        </table>
      </div> : <div className="holding-scroll"><table className="holding-list">
        <thead><tr><th>标的</th><th className="num">占比</th><th className="num">现价或净值</th>{sortHeader('value', '人民币市值')}{sortHeader('pnl', '未实现盈亏')}</tr></thead>
        <tbody>
          {rows.map(({ p, accounts, value, quantity, cost, pnl }) => {
            const isMoney = p.kind === 'money'
            const lead = (accounts.find(a => a.valuation.status !== 'fresh') ?? accounts[0]).valuation
            const price = accounts.find(a => a.valuation.value != null)?.valuation.value
            const fx = p.currency === 'CNY' ? undefined : accounts.find(a => a.fx.status !== 'fresh')?.fx
            const rate = hidden || isMoney ? null : returnRate(cost, pnl)
            const degraded: ReactNode = <>{lead.status !== 'fresh' && <Status quote={lead} />}{fx && <> 汇率 <Status quote={fx} /></>}</>
            const profit = pnl == null ? isMoney ? '—' : '待估值' : <Pnl value={pnl} hidden={hidden} />
            return <tr className="holding" key={p.product_id} onClick={() => open(p.product_id)}>
              <td><div className="asset-cell"><i style={{ background: color(p.kind) }} aria-hidden="true" /><div>
                <button type="button" className="link asset-name" onClick={e => { e.stopPropagation(); open(p.product_id) }}>{p.name}</button>
                <small><AssetTag kind={p.kind} />{!isMoney && ' · ' + p.code} · {[...new Set(accounts.map(a => a.platform))].join('、')}{accounts.length > 1 && ` ${accounts.length} 个账户`}</small>
                <small className="narrow-only">{degraded}{isMoney && update && <> {updateButton(p, accounts.length === 1 ? accounts[0].account_id : undefined)}</>}</small>
              </div></div></td>
              <td className="num wide-only">{share(value)}</td>
              <td className="num wide-only">{isMoney
                ? <>{update ? updateButton(p, accounts.length === 1 ? accounts[0].account_id : undefined) : '手填余额'}<small>{lead.status === 'fresh' ? '校对 ' + ((lead.business_date ?? lead.as_of)?.slice(5, 10) ?? '—') : <Status quote={lead} />}</small></>
                : <>{price == null ? '待估值' : money(price, hidden, p.currency, false, priceDigits(p.kind))}
                  <small title={'来源 ' + sourceLabel(lead)}>{lead.status === 'fresh' ? quoteNote(lead) : lead.status === 'stale_fallback' ? <><Status quote={lead} /> {sourceLabel(lead)}</> : null}{fx && <> 汇率 <Status quote={fx} /></>}</small></>}</td>
              <td className="num"><strong className="holding-value">{value == null ? '待估值' : money(value, hidden)}</strong>
                {!isMoney && <small className="wide-only">{numberText(quantity, hidden)}{p.kind.endsWith('_stock') ? ' 股' : ' 份'}</small>}
                <small className="narrow-only">{profit} {rate && <Rate value={rate} />}</small></td>
              <td className="num wide-only">{profit}<small>{isMoney ? '累计收益' : rate && <Rate value={rate} />}</small></td>
            </tr>
          })}
          {showCash && <tr className="cash-row" onClick={funds}>
            <td><div className="asset-cell"><i style={{ background: color('cash') }} aria-hidden="true" /><div>
              <button type="button" className="link asset-name" onClick={e => { e.stopPropagation(); funds() }}>现金</button><small>各账户折合人民币</small></div></div></td>
            <td className="num wide-only">{share(totals.cash_cny)}</td><td className="wide-only" />
            <td className="num"><strong className="holding-value">{totals.cash_cny === null ? '待汇率' : money(totals.cash_cny, hidden)}</strong></td>
            <td className="wide-only" />
          </tr>}
        </tbody>
      </table></div>}
    </section>}
  </>
}
