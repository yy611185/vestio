import { ProductChart } from './product-chart'
import { CustomSelect } from './select'
import { AnimatePresence, motion } from 'motion/react'
import { valuationAlerts } from './valuation'
import { useState, type ReactNode } from 'react'
import { ledgerPath, query } from './api'
import { useTrades } from './use-trades'
import type { Account, AccountPosition, Amount, AssetKind, Client, Portfolio, Position, Quote, Trade } from './api'
import { assetLabels, costLabels, Exact, localTimestamp, money, numberText, sessionLabels, sign, sourceLabel, statusLabels, tradeLabels } from './format'
import { AppIcon } from './icons'
import { Banner, Collapsible, EASE_EXIT, IconSwap, MaskedValue, PillStrip, Segmented, SpinIcon, TRANSITION_ENTER, TRANSITION_SWITCH } from './motion-primitives'

export function Pnl({ value, hidden, currency }: { value: Amount; hidden: boolean; currency?: string }) {
  const direction = hidden ? 0 : sign(value, 2)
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
const monogramText: Record<AssetKind, string> = { us_stock: 'US', hk_stock: 'HK', qdii: 'QD', fund: '公', money: '¥' }
const kindColorVar: Record<AssetKind, string> = {
  us_stock: 'var(--us)', hk_stock: 'var(--hk)', qdii: 'var(--qdii)', fund: 'var(--fund)', money: 'var(--money)',
}

export function AssetTag({ kind }: { kind: AssetKind }) {
  return <span className={'asset-tag ' + kind} title={assetLabels[kind]}>{tags[kind]}</span>
}
export function AssetMonogram({ kind, size = 'md' }: { kind: AssetKind; size?: 'md' | 'sm' }) {
  return <span className={'monogram ' + kind + (size === 'sm' ? ' sm' : '')} title={assetLabels[kind]} aria-hidden="true">{monogramText[kind]}</span>
}
function ReturnBadge({ cost, pnl }: { cost: string; pnl: string }) {
  const rate = new Exact(pnl).div(cost).times(100)
  const label = (rate.gt(0) ? '+' : '') + rate.toFixed(2) + '%'
  return <span className={'return tnum' + (rate.gt(0) ? ' gain' : rate.lt(0) ? ' loss' : '')}
    title="未实现收益率" aria-label={'未实现收益率 ' + label}>{label}</span>
}
export const priceDigits = (kind: AssetKind) => kind === 'hk_stock' ? 3 : kind === 'fund' || kind === 'qdii' ? 4 : 2
const kinds = Object.keys(assetLabels) as AssetKind[]

function sumExact(values: Amount[]): Amount {
  if (!values.length || values.some(v => v == null)) return null
  return values.reduce((sum, v) => sum.plus(v!), new Exact(0)).toFixed()
}

function activeReturnTotals(positions: Position[]) {
  const nonMoney = positions.filter(p => p.kind !== 'money')
  if (!nonMoney.length) return null
  if (nonMoney.some(p => p.cost_cny == null || p.unrealized_cny == null)) return null
  const cost = nonMoney.reduce((sum, p) => sum.plus(p.cost_cny!), new Exact(0))
  if (!cost.gt(0)) return null
  const pnl = nonMoney.reduce((sum, p) => sum.plus(p.unrealized_cny!), new Exact(0))
  return { cost: cost.toFixed(), pnl: pnl.toFixed() }
}

function DistributionDonut({
  portfolio,
  hidden,
  selectedCategory,
  onSelectCategory,
}: {
  portfolio: Portfolio
  hidden: boolean
  selectedCategory: AssetKind | ''
  onSelectCategory: (kind: AssetKind | '') => void
}) {
  const allAccounts = portfolio.positions.flatMap(p => p.accounts)
  const unvaluedCount = allAccounts.filter(a => a.market_value_cny == null).length
  const isPartial = portfolio.totals.market_value_cny === null || unvaluedCount > 0
  const slices = kinds
    .map(kind => {
      const valued = portfolio.positions
        .filter(p => p.kind === kind)
        .flatMap(p => p.accounts)
        .filter((a): a is AccountPosition & { market_value_cny: string } => a.market_value_cny != null)
      const amount = valued.reduce((sum, a) => {
        const val = new Exact(a.market_value_cny)
        return val.gt(0) ? sum.plus(val) : sum
      }, new Exact(0))
      return { kind, amount }
    })
    .filter(item => item.amount.gt(0))
    .sort((a, b) => b.amount.comparedTo(a.amount))
  const total = slices.reduce((sum, item) => sum.plus(item.amount), new Exact(0))
  const r = 27
  const c = 2 * Math.PI * r

  if (hidden) {
    return (
      <div className="donut-layout">
        <svg className="donut-svg" viewBox="0 0 76 76" aria-hidden="true">
          <circle cx="38" cy="38" r={r} fill="none" stroke="var(--track)" strokeWidth="11" />
        </svg>
        <p className="donut-empty">隐私模式已隐藏资产占比</p>
      </div>
    )
  }

  if (!total.gt(0)) {
    return (
      <div className="donut-layout">
        <svg className="donut-svg" viewBox="0 0 76 76" aria-hidden="true">
          <circle cx="38" cy="38" r={r} fill="none" stroke="var(--track)" strokeWidth="11" />
        </svg>
        <p className="donut-empty">{unvaluedCount > 0 ? `${unvaluedCount} 项持仓待估值` : '暂无已估值持仓'}</p>
      </div>
    )
  }

  let offset = 0
  return (
    <div className="dist-body">
      <div className="donut-layout" aria-label={isPartial ? '按已估值部分统计资产占比' : '按已估值市值统计资产占比'}>
        <svg className="donut-svg" viewBox="0 0 76 76" aria-hidden="true">
          <circle cx="38" cy="38" r={r} fill="none" stroke="var(--track)" strokeWidth="11" />
          <g transform="rotate(-90 38 38)">
            {slices.map(slice => {
              const ratio = slice.amount.div(total).toNumber()
              const segLen = ratio * c
              const dashOffset = -offset
              offset += segLen
              const dimmed = selectedCategory && selectedCategory !== slice.kind
              return (
                <circle
                  key={slice.kind}
                  cx="38"
                  cy="38"
                  r={r}
                  fill="none"
                  stroke={kindColorVar[slice.kind]}
                  strokeWidth="11"
                  strokeDasharray={`${segLen} ${c}`}
                  strokeDashoffset={dashOffset}
                  opacity={dimmed ? 0.28 : 1}
                />
              )
            })}
          </g>
        </svg>
        <div className="donut-legend">
          {slices.map(slice => {
            const pct = slice.amount.div(total).times(100)
            const active = selectedCategory === slice.kind
            return (
              <button
                key={slice.kind}
                type="button"
                className={'donut-legend-item' + (active ? ' active' : '')}
                aria-pressed={active}
                onClick={() => onSelectCategory(active ? '' : slice.kind)}
              >
                <span className="donut-legend-left">
                  <i className={'donut-dot ' + slice.kind + '-dot'} aria-hidden="true" />
                  <span>{tags[slice.kind]}</span>
                </span>
                <span className="donut-pct tnum">{pct.toFixed(1)}%</span>
              </button>
            )
          })}
        </div>
      </div>
      {isPartial && (
        <p className="profit-footnote tnum">仅统计已估值部分（{unvaluedCount} 项待估值未计入）</p>
      )}
    </div>
  )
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

export function Overview({ report, hidden, toggleHidden, history, open, update, hideEmptyHoldings }: {
  report: Portfolio; accounts: Account[]; hidden: boolean; toggleHidden: () => void
  history: () => void; open: (id: number) => void; update?: (id: number, accountId?: number) => void; hideEmptyHoldings?: boolean
}) {
  const [platform, setPlatform] = useState('')
  const [compact, setCompact] = useState(() => !window.matchMedia('(max-width: 767px)').matches && localStorage.getItem('wealth.layout') === 'table')
  const closedCount = report.closed_positions?.length ?? 0
  const { totals, positions } = report
  const platforms = [...new Set(positions.flatMap(p => p.accounts.map(a => a.platform)))]
  const activeKinds = kinds.filter(k => positions.some(p => p.kind === k))
  const [category, setCategory] = useState<AssetKind | ''>('')
  const effectivePlatform = platforms.includes(platform) ? platform : ''
  const effectiveCategory = category && activeKinds.includes(category) ? category : ''
  const shown = positions
    .filter(p => !effectiveCategory || p.kind === effectiveCategory)
    .map(p => ({ p, rows: p.accounts.filter(a => !effectivePlatform || a.platform === effectivePlatform) }))
    .filter(row => row.rows.length)
  const hasCash = totals.cash_cny === null || totals.cash_income_cny === null || !new Exact(totals.cash_cny).eq(0) || !new Exact(totals.cash_income_cny).eq(0)
  const hasFilters = Boolean(effectivePlatform || effectiveCategory)
  const heroReturn = !hidden ? activeReturnTotals(positions) : null

  return <>
    <section className="overview-matrix" aria-label="资产总览指标">
      <div className="hero-card">
        <div className="hero-top">
          <span className="hero-label">总资产市值 (CNY)</span>
          <div className="actions">
            {totals.market_value_cny === null
              ? <span className="badge warn">部分待估值</span>
              : heroReturn && <ReturnBadge cost={heroReturn.cost} pnl={heroReturn.pnl} />}
            <button type="button" className="icon-btn hero-privacy" aria-pressed={hidden} onClick={toggleHidden}>
              <IconSwap name={hidden ? 'eye' : 'eyeOff'} tier="sm" />
              <span>{hidden ? '显示' : '隐藏'}</span>
            </button>
          </div>
        </div>
        <div>
          <strong className="hero-value">
            <MaskedValue hidden={hidden}>
              {totals.market_value_cny === null ? '部分资产待估值' : money(totals.market_value_cny, hidden)}
            </MaskedValue>
          </strong>
          {totals.market_value_cny === null && (
            <p className="hero-subline tnum">已估值部分 {money(totals.known_market_value_cny, hidden)}</p>
          )}
        </div>
        {(totals.cash_cny === null || totals.cash_income_cny === null) && (
          <p className="hero-fx warn">部分现金缺少汇率，暂无法折算，请在资金与对账中查看。</p>
        )}
        <div className="hero-foot">
          <div className="hero-pnl-group">
            <span className="hero-pnl-label">总盈亏</span>
            <strong className="hero-pnl-val">
              <MaskedValue hidden={hidden}><Pnl value={totals.net_pnl_cny} hidden={hidden} /></MaskedValue>
            </strong>
          </div>
          {hasCash ? (
            <span className="hero-cash-summary tnum">
              含现金总资产 {money(totals.net_assets_cny, hidden)} · 现金 {money(totals.cash_cny, hidden)}
            </span>
          ) : (
            <span className="hero-cash-summary tnum">
              当前持仓 {positions.length} 项{closedCount > 0 ? ` · 已清仓 ${closedCount} 项` : ''}
            </span>
          )}
        </div>
      </div>

      <div className="dist-card">
        <div className="bento-card-head">
          <h2>资产分布</h2>
          <div className="actions">
            {!hidden && totals.market_value_cny === null && positions.some(p => p.accounts.some(a => a.market_value_cny != null)) && (
              <span className="badge warn">仅已估值</span>
            )}
            {effectiveCategory && (
              <button type="button" className="link" onClick={() => setCategory('')}>清除</button>
            )}
          </div>
        </div>
        <DistributionDonut
          portfolio={report}
          hidden={hidden}
          selectedCategory={effectiveCategory}
          onSelectCategory={setCategory}
        />
      </div>

      <div className="profit-card">
        <div className="bento-card-head">
          <h2>收益构成</h2>
        </div>
        <div className="profit-rows">
          <div className="profit-row">
            <span>未实现盈亏</span>
            <strong className="tnum"><MaskedValue hidden={hidden}><Pnl value={totals.unrealized_cny} hidden={hidden} /></MaskedValue></strong>
          </div>
          <div className="profit-row">
            <span>已实现盈亏</span>
            <strong className="tnum"><MaskedValue hidden={hidden}><Pnl value={totals.realized_cny} hidden={hidden} /></MaskedValue></strong>
          </div>
          <div className="profit-row">
            <span>累计净分红</span>
            <strong className="tnum"><MaskedValue hidden={hidden}>{money(totals.dividends_cny, hidden)}</MaskedValue></strong>
          </div>
        </div>
        {hasCash && (
          <p className="profit-footnote tnum">
            总盈亏含现金净收益 {money(totals.cash_income_cny, hidden)}，不含现金汇兑
          </p>
        )}
      </div>
    </section>

    {(!hideEmptyHoldings || positions.length > 0 || closedCount > 0) && <>
      <div className="overview-toolbar">
        <div className="toolbar-left">
          {positions.length > 0 && platforms.length > 1 && (
            <PillStrip
              className="scrollable"
              ariaLabel="平台筛选"
              value={effectivePlatform}
              onChange={value => setPlatform(prev => prev === value ? '' : value)}
              options={['', ...platforms].map(value => ({ value, label: value || '全部' }))}
            />
          )}
          {positions.length > 0 && activeKinds.length > 1 && (
            <CustomSelect
              className="category-select"
              aria-label="资产类别筛选"
              value={effectiveCategory}
              onChange={value => setCategory(value as AssetKind | '')}
              searchable={false}
              options={[
                { value: '', label: '全部类别' },
                ...activeKinds.map(k => ({ value: k, label: assetLabels[k] })),
              ]}
            />
          )}
          <div className="toolbar-meta tnum">
            <span>持仓明细 ({shown.length})</span>
            {closedCount > 0 && positions.length > 0 && (
              <>
                <span aria-hidden="true">·</span>
                <button type="button" className="link" onClick={history}>已清仓 {closedCount} ›</button>
              </>
            )}
          </div>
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

      {!positions.length && closedCount > 0 ? (
        <section className="panel empty">
          <p>当前暂无持仓，已有 {closedCount} 个已清仓标的保存在交易历史中。</p>
          <button onClick={history}>查看交易历史</button>
        </section>
      ) : !shown.length ? (
        <div className="panel empty">
          <p>{hasFilters ? '当前筛选下没有持仓记录' : '当前账本还没有持仓'}</p>
          {hasFilters && <button type="button" onClick={() => { setPlatform(''); setCategory('') }}>重置筛选</button>}
        </div>
      ) : compact ? (
        <motion.section
          key="holdings-table"
          className="reconcile-table-card"
          aria-label="紧凑对账表"
          initial={{ opacity: 0, y: 4 }}
          animate={{ opacity: 1, y: 0 }}
          transition={TRANSITION_SWITCH}
        >
          <table className="reconcile-table">
            <thead>
              <tr>
                <th>标的与账户</th>
                <th>估值来源与状态</th>
                <th className="num-col">原币市值与份额</th>
                <th className="num-col">人民币市值</th>
                <th className="num-col">未实现盈亏 / 收益率</th>
                <th className="num-col">操作</th>
              </tr>
            </thead>
            <tbody>
              {shown.flatMap(({ p, rows }) => rows.map(a => {
                const digits = priceDigits(p.kind)
                const rate = !hidden && p.kind !== 'money' && a.cost_cny != null && a.unrealized_cny != null && new Exact(a.cost_cny).gt(0)
                  ? <ReturnBadge cost={a.cost_cny} pnl={a.unrealized_cny} /> : null
                const unitLabel = p.kind.endsWith('_stock') ? ' 股' : ' 份'
                const valDate = (a.valuation.business_date ?? a.valuation.as_of)?.slice(5)
                return (
                  <tr key={p.product_id + ':' + a.account_id}>
                    <td>
                      <div className="reconcile-cell-asset">
                        <AssetMonogram kind={p.kind} size="sm" />
                        <div className="reconcile-cell-stack">
                          <button type="button" className="link asset-name" onClick={() => open(p.product_id)}>{p.name}</button>
                          <small className="tnum">{p.kind === 'money' ? '货币基金' : p.code} · {a.platform} / {a.account_name}</small>
                        </div>
                      </div>
                    </td>
                    <td>
                      {p.kind === 'money' ? (
                        <div className="reconcile-cell-stack">
                          <span className="tnum">
                            {a.valuation.status === 'pending_valuation' ? <Status quote={a.valuation} /> : valDate ? '校对 ' + valDate : '手工校对'}
                          </span>
                          <small>余额核对模式</small>
                        </div>
                      ) : (
                        <div className="quote-line">
                          {a.valuation.status !== 'fresh' && <Status quote={a.valuation} />}
                          <span className="tnum">
                            {a.valuation.status === 'pending_valuation'
                              ? '等待行情或净值'
                              : `${p.kind === 'fund' || p.kind === 'qdii' ? '净值 ' : ''}${money(a.valuation.value, hidden, p.currency, false, digits)}`}
                          </span>
                          <small>{sourceLabel(a.valuation)}{valDate ? ' · ' + valDate : ''}</small>
                          {p.currency !== 'CNY' && a.fx.status !== 'fresh' && <small>汇率 <Status quote={a.fx} /></small>}
                        </div>
                      )}
                    </td>
                    <td className="num-col">
                      <div className="reconcile-cell-stack end">
                        <span className="tnum">{money(a.market_value, hidden, p.currency)}</span>
                        <small className="tnum">{p.kind === 'money' ? '人民币本位' : numberText(a.quantity, hidden) + unitLabel}</small>
                      </div>
                    </td>
                    <td className="num-col">
                      <strong className="tnum">{a.market_value_cny == null ? '待估值' : money(a.market_value_cny, hidden)}</strong>
                    </td>
                    <td className="num-col">
                      {p.kind === 'money' ? (
                        <div className="reconcile-pnl-pair">
                          <strong className="tnum"><Pnl value={a.money_income} hidden={hidden} /></strong>
                          <small>累计收益</small>
                        </div>
                      ) : (
                        <div className="reconcile-pnl-pair">
                          <strong className="tnum">{a.unrealized_cny == null ? '待估值' : <Pnl value={a.unrealized_cny} hidden={hidden} />}</strong>
                          {rate}
                        </div>
                      )}
                    </td>
                    <td className="num-col">
                      {p.kind === 'money' && update ? (
                        <button type="button" className="reconcile-action-link info" onClick={() => update(p.product_id, a.account_id)}>更新余额</button>
                      ) : (
                        <button type="button" className="reconcile-action-link" onClick={() => open(p.product_id)}>核对 ›</button>
                      )}
                    </td>
                  </tr>
                )
              }))}
            </tbody>
          </table>
        </motion.section>
      ) : (
        <motion.div
          key={shown.length > 16 ? `bento:${effectivePlatform}:${effectiveCategory}` : 'bento-live'}
          className="bento"
          initial={shown.length > 16 ? { opacity: 0 } : false}
          animate={{ opacity: 1 }}
          transition={TRANSITION_SWITCH}
        >
          {shown.map(({ p, rows }) => {
            const fullMatch = rows.length === p.accounts.length
            const mvCny = fullMatch ? p.market_value_cny : rows.length === 1 ? rows[0].market_value_cny : sumExact(rows.map(r => r.market_value_cny))
            const qty = fullMatch ? p.quantity : rows.length === 1 ? rows[0].quantity : sumExact(rows.map(r => r.quantity))
            const cost = fullMatch ? p.cost_cny : rows.length === 1 ? rows[0].cost_cny : sumExact(rows.map(r => r.cost_cny))
            const pnl = fullMatch ? p.unrealized_cny : rows.length === 1 ? rows[0].unrealized_cny : sumExact(rows.map(r => r.unrealized_cny))
            const moneyIncome = p.kind === 'money' ? sumExact(rows.map(r => r.money_income)) : null
            const pending = rows.flatMap(a => [a.valuation, a.fx]).find(q => q.status === 'pending_valuation')
            const stale = rows.flatMap(a => [a.valuation, a.fx]).find(q => q.status === 'stale_fallback')
            const rate = !hidden && p.kind !== 'money' && cost != null && pnl != null && new Exact(cost).gt(0)
              ? <ReturnBadge cost={cost} pnl={pnl} /> : null
            const uniquePlatforms = [...new Set(rows.map(a => a.platform))]
            const digits = priceDigits(p.kind)
            const leadQuote = rows.find(a => a.valuation.value != null)?.valuation ?? rows[0]?.valuation
            const latestDate = rows
              .map(a => a.valuation.business_date ?? a.valuation.as_of)
              .filter((d): d is string => Boolean(d))
              .sort()
              .at(-1)
            const degradedRows = rows.filter(a => a.valuation.status !== 'fresh' || (p.currency !== 'CNY' && a.fx.status !== 'fresh'))

            const middleLabel = p.kind === 'money'
              ? '校对状态'
              : (p.kind === 'fund' || p.kind === 'qdii') ? '最新净值' : '现价 / 份额'
            const middleValue = p.kind === 'money'
              ? (latestDate ? '校对 ' + latestDate.slice(5) : '待校对')
              : (p.kind === 'fund' || p.kind === 'qdii')
                ? (leadQuote?.value == null ? '待估值' : '净值 ' + money(leadQuote.value, hidden, p.currency, false, digits))
                : `${leadQuote?.value == null ? '待估值' : money(leadQuote.value, hidden, p.currency, false, digits)} · ${numberText(qty, hidden)}股`

            return (
              <article
                className="holding-card"
                key={p.product_id}
                onClick={() => open(p.product_id)}
              >
                <div className="holding-card-head">
                  <div className="holding-card-id">
                    <AssetMonogram kind={p.kind} />
                    <div className="holding-card-titles">
                      <button type="button" className="link asset-name" onClick={e => { e.stopPropagation(); open(p.product_id) }}>
                        {p.name}
                      </button>
                      <span className="holding-card-sub tnum">
                        {p.kind === 'money' ? '货币基金' : p.code} · {uniquePlatforms.join(' + ')}{rows.length > 1 ? ` (${rows.length}账户)` : ''}
                      </span>
                    </div>
                  </div>
                  <div className="holding-card-badges">
                    {p.kind === 'money' && update ? (
                      <>
                        {pending ? <Status quote={pending} /> : stale && <Status quote={stale} />}
                        <button type="button" className="pill-action" onClick={e => { e.stopPropagation(); update(p.product_id, rows.length === 1 ? rows[0].account_id : undefined) }}>
                          更新余额
                        </button>
                      </>
                    ) : (
                      <>
                        {pending ? <Status quote={pending} /> : stale && <Status quote={stale} />}
                        {!pending && rate}
                      </>
                    )}
                  </div>
                </div>

                <div className="holding-card-metrics">
                  <div className="holding-metric metric-value">
                    <span className="holding-metric-label">人民币市值</span>
                    <span className="holding-metric-val tnum">{mvCny == null ? '待估值' : money(mvCny, hidden)}</span>
                  </div>
                  <div className="holding-metric metric-detail">
                    <span className="holding-metric-label">{middleLabel}</span>
                    <span className="holding-metric-val sub tnum">{middleValue}</span>
                  </div>
                  <div className="holding-metric metric-pnl align-right">
                    <span className="holding-metric-label">{p.kind === 'money' ? '累计收益' : '未实现盈亏'}</span>
                    <span className="holding-metric-val tnum">
                      {p.kind === 'money'
                        ? (moneyIncome == null ? '—' : <Pnl value={moneyIncome} hidden={hidden} />)
                        : (pnl == null ? '待估值' : <Pnl value={pnl} hidden={hidden} />)}
                    </span>
                  </div>
                </div>

                {degradedRows.length > 0 && p.kind !== 'money' && (
                  <div className="holding-provenance">
                    {degradedRows.map(a => valuationSummary(a, p, hidden))}
                  </div>
                )}
              </article>
            )
          })}
        </motion.div>
      )}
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
    ...(quote.as_of ? [['行情时间', localTimestamp(quote.as_of)] as [string, ReactNode]] : []),
    ...(quote.session ? [['交易时段', sessionLabels[quote.session] ?? quote.session] as [string, ReactNode]] : []),
    ['服务端获取时间', quote.fetched_at ? localTimestamp(quote.fetched_at) : '待获取'],
    ...(annualized ? [['七日年化', quote.annualized == null ? '—' : numberText(quote.annualized, hidden, 4) + '%'] as [string, ReactNode]] : []),
  ]
  return <section className="subpanel">
    <div className="split"><h3>{title}</h3><Status quote={quote} /></div>
    {quote.status === 'pending_valuation' && <p className="muted">正在等待下次行情或净值任务拉取。</p>}
    <Metrics items={items} />
  </section>
}

export function Detail({ scopePath, client, version, positions, closedPositions, selected, select, hidden, record, ledgerNames, showLedger }: {
  scopePath: string; client: Client; version: number; positions: Position[]; closedPositions: Position[]; selected: number | null; select: (id: number) => void; hidden: boolean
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
    {all.length > 1 && <div className="actions"><CustomSelect label="当前标的" value={String(p.product_id)} onChange={id => select(Number(id))}
      options={[...positions, ...closedOnly].map(row => ({
        value: String(row.product_id), label: row.name + ' · ' + row.code,
        badge: closedOnly.includes(row) ? '已清仓' : '当前持仓',
      }))} /></div>}
    <motion.div
      key={p.product_id}
      initial={{ opacity: 0, y: 5 }}
      animate={{ opacity: 1, y: 0 }}
      transition={TRANSITION_SWITCH}
      style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr)', gap: 12 }}
    >
      <section className="panel">
        <div className="split">
          <div className="holding-card-id">
            <AssetMonogram kind={p.kind} />
            <div>
              <h2>{p.name} {closed && <span className="badge">{p === closed ? '已清仓' : '部分账户已清仓'}</span>} <small>{p.market} · {p.code}</small></h2>
              <p className="muted">{assetLabels[p.kind]} · {costLabels[p.kind]} · {p.currency}</p>
            </div>
          </div>
          {record && <button className="primary icon-btn" onClick={() => record(p.product_id, p.accounts.length === 1 ? p.accounts[0].account_id : undefined)}>
            {p.kind === 'money' ? '更新余额' : <><AppIcon name="plus" tier="sm" strokeWidth={2.1} /><span>记录该标的</span></>}</button>}
        </div>
        {closed && p !== closed && <h3>持仓账户</h3>}
        <Metrics items={balanceItems(p)} />
        {closed && p !== closed && <><h3>已清仓账户</h3><Metrics items={balanceItems(closed)} /></>}
      </section>
      {p.kind !== 'money' && (hidden ? (
        <section className="panel"><p className="muted">隐私模式已隐藏标的走势图，关闭隐藏金额后可查看完整曲线。</p></section>
      ) : (
        <ProductChart key={scopePath + ':' + p.product_id}
          client={client} version={version} path={scopePath + '/products/' + p.product_id + '/chart'}
          digits={priceDigits(p.kind)} ledgerNames={showLedger ? ledgerNames : undefined} />
      ))}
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
            <Provenance title={p.currency + '/CNY 折算参考汇率'} quote={a.fx} hidden={hidden} />}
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
    }
    if (t.kind === 'sell') fields.push(['人民币已实现盈亏', <Pnl value={t.realized_cny} hidden={hidden} />])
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
