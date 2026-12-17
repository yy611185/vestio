import { useEffect, useId, useMemo, useRef, useState } from 'react'
import { useReducedMotion } from 'motion/react'
import type { Amount, Client, ProductChartEvent, ProductChartPoint as Point, ProductChartResponse as Chart } from './api'
import { Exact, money, numberText, sign, tradeLabels } from './format'
import { QuietSkeleton, Segmented } from './motion-primitives'
import { useResource } from './pages'
import { CustomSelect } from './select'

const periods = [
  { value: 'holding', label: '持有期' }, { value: '3m', label: '近3月' },
  { value: '1y', label: '近1年' }, { value: 'all', label: '全部' },
]

function sliceChart({ points, product }: Chart, period: string) {
  if (period === 'holding' && product.closed && product.closed_date)
    return points.filter(p => p.date <= product.closed_date!)
  if (points.length && (period === '3m' || period === '1y')) {
    const cutoff = Date.parse(points.at(-1)!.date) - (period === '3m' ? 90 : 365) * 86400000
    return points.filter(p => Date.parse(p.date) >= cutoff)
  }
  return points
}

type Props = { client: Client; path: string; version: number; digits: number; ledgerNames?: Record<number, string> }

export function ProductChart({ client, path, version, digits, ledgerNames }: Props) {
  const [account, setAccount] = useState('')
  const [retry, setRetry] = useState(0)
  const [period, setPeriod] = useState('holding')
  const reduced = useReducedMotion()
  const { data, error } = useResource<Chart>(client, path + (account ? '?account_id=' + account : ''), version + retry)
  const [previous, setPrevious] = useState<Chart>()
  useEffect(() => { if (data) setPrevious(data) }, [data])
  const chart = data ?? previous
  const updating = !data && !error
  const options = useMemo(() => periods.filter(({ value }) => {
    if (value === 'all') return !!chart?.product.closed
    if (!chart || value === 'holding') return true
    const window = sliceChart(chart, value)
    return window.length >= 2 && window.length < chart.points.length
  }), [chart])
  useEffect(() => {
    if (!options.some(o => o.value === period)) setPeriod('holding')
  }, [options, period])
  const points = useMemo(() => chart ? sliceChart(chart, period) : [], [chart, period])
  const valid = useMemo(() => points.filter(p => p.price != null), [points])
  const missing = useMemo(() => points.filter(p => p.price == null || p.pnl_cny == null).length, [points])
  const stock = chart?.product.kind.endsWith('_stock')
  return <section className="panel product-chart" aria-busy={updating}>
    <div className="pc-row">
      <h2>标的走势与收益</h2>
      {chart && <small>{stock ? '前复权收盘价' : '单位净值'}</small>}
      {chart?.product.split_adjusted && <span className="pc-tag">已前复权</span>}
    </div>
    {chart && <div className="pc-row pc-controls">
      <Segmented options={options} value={period} onChange={setPeriod} ariaLabel="走势区间" />
      {chart.accounts.length >= 2 && <CustomSelect label="账户筛选" value={account} onChange={setAccount}
        options={[{ value: '', label: '全部账户' }, ...chart.accounts.map(a => ({
          value: String(a.account_id),
          label: [ledgerNames?.[a.ledger_id], a.platform, a.account_name, a.closed && '已清仓'].filter(Boolean).join(' · ')
        }))]} />}
    </div>}
    {error ? <div role="alert" className="error">{error} <button className="link" onClick={() => setRetry(n => n + 1)}>重试</button></div>
      : !chart ? <QuietSkeleton label="正在加载标的走势" /> :
      <div className={updating ? 'is-updating' : ''} style={{ transition: reduced ? undefined : 'opacity var(--dur-switch)' }}>
        {!valid.length ? <p className="muted">暂无历史净值或行情，请先刷新估值。</p> :
          <Series key={period + ':' + account} chart={chart} points={points}
            digits={digits} only={valid.length === 1 ? valid[0] : undefined} />}
        {!!missing && <small>区间内有 {missing} 天缺少行情、净值或人民币盈亏，缺值处断开显示。</small>}
        {period === 'all' && chart.product.closed && !chart.product.post_close_tracking &&
          <p className="muted">清仓后未持续拉取行情，展示至最后有效记录。</p>}
      </div>}
  </section>
}

const labels = { ...tradeLabels, transfer_in: '转入', transfer_out: '转出' }
function marker(events: ProductChartEvent[]) {
  const types = new Set(events.map(e => {
    switch (e.kind) {
      case 'sell': case 'transfer_out': return 'S'
      case 'dividend': return 'D'
      case 'split': return '×'
      default: return 'B'
    }
  }))
  return types.has('B') ? types.has('S') ? 'B/S' : 'B' : types.has('S') ? 'S' : types.has('D') ? 'D' : '×'
}

function axis(values: Amount[], bottom: number) {
  const valid = values.flatMap(v => v == null ? [] : [new Exact(v)])
  const low = valid.reduce((a, b) => a.lt(b) ? a : b)
  const high = valid.reduce((a, b) => a.gt(b) ? a : b)
  const range = high.minus(low)
  function y(v: string) {
    return range.isZero() ? (bottom + 12) / 2 : high.minus(v).div(range).times(bottom - 12).plus(12).toNumber()
  }
  return { low, high, y }
}

function curve(values: Amount[], x: number[], y: (v: string) => number, base: number, color: string, fill?: string) {
  const coords = values.map(v => v == null ? null : y(v))
  const lines: string[] = [], areas: string[] = [], dots = []
  let segment = ''
  let start = 0
  for (const [i, cy] of coords.entries()) {
    if (cy == null) continue
    if (!segment) start = i
    segment += (segment ? 'L' : 'M') + x[i].toFixed(3) + ' ' + cy.toFixed(3)
    if (coords[i + 1] != null) continue
    if (start === i) dots.push(<circle key={i} cx={x[i]} cy={cy} r="2" fill={color} />)
    else {
      lines.push(segment)
      if (fill) areas.push(segment + 'L' + x[i] + ' ' + base + 'L' + x[start] + ' ' + base + 'Z')
    }
    segment = ''
  }
  return { coords, shape: <>
    {fill && <path d={areas.join('')} fill={fill} fillOpacity={fill === 'currentColor' ? .12 : 1} />}
    <path d={lines.join('')} fill="none" stroke={color} strokeWidth="1.8" vectorEffect="non-scaling-stroke"
      strokeDasharray={fill ? undefined : '4 3'} strokeLinejoin="round" />
    {dots}
  </> }
}

const blue = 'var(--soft-ink)', amber = 'var(--warn)'
function plot(points: Point[], id: string) {
  const x = points.map((_, i) => i * 500 / Math.max(1, points.length - 1))
  const scale = axis(points.flatMap(p => [p.price, p.avg_cost]), 144)
  const profit = points.map(p => p.pnl_cny)
  // Keep the observed extrema separate from the axis, which always includes zero.
  const observed = profit.filter(v => v != null)
  const bounds = observed.length ? axis(observed, 86) : null
  const zero = axis([...profit, '0'], 86)
  const baseline = zero.y('0')
  const price = curve(points.map(p => p.price), x, scale.y, 144, blue, 'url(#' + id + ')')
  const cost = curve(points.map(p => p.avg_cost), x, scale.y, 144, amber)
  const pnl = curve(profit, x, zero.y, baseline, 'currentColor', 'currentColor')
  const markers = points.map((p, i) => {
    if (!p.events.length) return null
    const text = marker(p.events)
    const width = text === 'B/S' ? 22 : 15
    return <g key={i} transform={'translate(' + x[i] + ' ' + (price.coords[i] ?? cost.coords[i] ?? 144) + ')'}>
      <rect x={-width / 2} y="-7.5" width={width} height="15" rx="7.5" fill="var(--secondary)" stroke="var(--surface)" />
      <text textAnchor="middle" y="3" fontSize="9" fill="var(--surface)">{text}</text>
    </g>
  })
  return { x, scale, bounds, price, cost, pnl, markers, baseline }
}
function signed(value: Amount, currency = 'CNY') {
  const direction = sign(value)
  return <span className={direction > 0 ? 'gain' : direction < 0 ? 'loss' : ''}>{money(value, false, currency, true)}</span>
}

function Series({ chart, points, digits, only }: { chart: Chart; points: Point[]; digits: number; only?: Point }) {
  const id = useId().replace(/:/g, '')
  const [cursor, setCursor] = useState<number>()
  const gesture = useRef<{ id: number; x: number; y: number; locked: boolean } | null>(null)
  const { x, scale, bounds, price, cost, pnl, baseline, markers } = useMemo(() => plot(points, id), [points, id])
  const last = points.length - 1
  const index = Math.min(cursor ?? last, last)
  const p = only ?? points[index]
  const { currency, kind } = chart.product
  const stock = kind.endsWith('_stock')
  const title = stock ? '收盘价' : '单位净值'
  const quote = (v: Amount) => money(v, false, currency, false, digits)
  function move(el: HTMLDivElement, clientX: number) {
    const rect = el.getBoundingClientRect()
    if (!rect.width) return
    const pos = (clientX - rect.left) / rect.width * 530 - 15
    setCursor(Math.round(Math.min(1, Math.max(0, pos / 500)) * last))
  }
  function clear() {
    gesture.current = null
    setCursor(undefined)
  }
  const vertical = cursor != null && <path d={'M' + x[index] + ' 0v156'} stroke="var(--secondary)" strokeDasharray="3 3" />
  const dot = (cy: number | null, color: string) => cursor != null && cy != null &&
    <circle cx={x[index]} cy={cy} r="4" stroke="var(--surface)" strokeWidth="1.5" fill={color} />

  return <>
    <div className="pc-row">
      <strong>{p.date}</strong>
      {p.stale && <span className="pc-tag">沿用前值</span>}
      {p.price == null && <span className="pc-tag">待估值</span>}
      {p.avg_cost == null && <span className="pc-tag">空仓</span>}
    </div>
    <div className="pc-values">
      <div><small className="pc-price">{title}</small><strong>{quote(p.price)}</strong></div>
      <div><small className="pc-cost">持仓均价</small><strong>{p.avg_cost == null ? '空仓' : quote(p.avg_cost)}</strong></div>
      <div><small>累计净盈亏</small><strong>{signed(p.pnl_cny)}</strong></div>
      <div><small>较上点变动</small><strong>{signed(p.gain_cny)}</strong></div>
      {currency !== 'CNY' && <div><small>原币累计盈亏</small><strong>{signed(p.pnl, currency)}</strong></div>}
    </div>
    {only ? <p className="muted">仅 {only.date} 有数据，至少需要两天数据才能绘制走势曲线。</p> :
      <>
        <div className="pc-plots" role="slider" tabIndex={0} aria-label={title + '与累计净盈亏'}
          aria-valuemin={0} aria-valuemax={last} aria-valuenow={index}
          aria-valuetext={p.date + ' ' + title + quote(p.price) + ' 持仓均价' + quote(p.avg_cost) + ' 累计净盈亏' + money(p.pnl_cny, false)}
          onKeyDown={e => {
            const next = new Map([['ArrowLeft', index - 1], ['ArrowRight', index + 1], ['Home', 0], ['End', last]]).get(e.key)
            if (next == null) return
            e.preventDefault()
            setCursor(Math.max(0, Math.min(last, next)))
          }}
          onBlur={clear} onPointerCancel={clear}
          onPointerDown={e => {
            gesture.current = { id: e.pointerId, x: e.clientX, y: e.clientY, locked: e.pointerType === 'mouse' }
            move(e.currentTarget, e.clientX)
          }}
          onPointerMove={e => {
            const g = gesture.current
            if (g ? g.id !== e.pointerId : e.pointerType !== 'mouse') return
            if (g && !g.locked) {
              const dx = Math.abs(e.clientX - g.x), dy = Math.abs(e.clientY - g.y)
              if (Math.max(dx, dy) < 6) return
              if (dy >= dx) return clear()
              g.locked = true
              try { e.currentTarget.setPointerCapture(e.pointerId) } catch {}
            }
            move(e.currentTarget, e.clientX)
          }}
          onPointerUp={e => {
            if (gesture.current?.id !== e.pointerId) return
            try {
              if (e.currentTarget.hasPointerCapture(e.pointerId)) e.currentTarget.releasePointerCapture(e.pointerId)
            } catch {}
            gesture.current = null
          }}
          onPointerLeave={e => { if (e.pointerType === 'mouse') clear() }}>
          <small>{quote(scale.high.toFixed())}</small>
          <svg viewBox="-15 0 530 156" aria-hidden="true">
            <defs><linearGradient id={id} x2="0" y2="1">
              <stop stopColor={blue} stopOpacity=".16" /><stop offset="1" stopColor={blue} stopOpacity=".01" />
            </linearGradient></defs>
            {[12, 78, 144].map(y => <path key={y} d={'M0 ' + y + 'h500'} stroke="var(--border)" strokeDasharray="3 3" />)}
            {price.shape}{cost.shape}{vertical}{dot(price.coords[index], blue)}{dot(cost.coords[index], amber)}{markers}
          </svg>
          <small>{quote(scale.low.toFixed())}</small>
          {bounds && <small style={{ marginTop: 12 }}>累计净盈亏 · 最高 {signed(bounds.high.toFixed())}</small>}
          <svg viewBox="-15 0 530 98" aria-hidden="true">
            {['gain', 'loss'].map((side, i) => <g key={side} color={'var(--' + side + ')'}>
              <clipPath id={id + side}><rect x="-15" width="530" y={i ? baseline : 0} height={i ? 98 - baseline : baseline} /></clipPath>
              <g clipPath={'url(#' + id + side + ')'}>{pnl.shape}</g>
            </g>)}
            {/* Keep the zero line above both clipped fills and strokes. */}
            <path d={'M0 ' + baseline + 'h500'} stroke="var(--muted)" strokeDasharray="4 3" />
            <text y={baseline > 50 ? baseline - 4 : baseline + 12} fontSize="11" fill="var(--secondary)">¥0</text>
            {vertical}{dot(pnl.coords[index], !sign(p.pnl_cny) ? 'var(--secondary)' : sign(p.pnl_cny) < 0 ? 'var(--loss)' : 'var(--gain)')}
          </svg>
          {bounds && <small>最低 {signed(bounds.low.toFixed())}</small>}
        </div>
        <div className="split"><small>{points[0].date}</small><small>{points[last].date}</small></div>
        <small>B 买入 / 期初 / 再投 / 转入　 S 卖出 / 转出　 D 分红　 × 拆股</small>
      </>}
    {p.events.map(e => <div className="pc-event" key={e.trade_id}>
      {chart.accounts.length > 1 && <small>{e.account_name} · </small>}{labels[e.kind]}
      {e.quantity != null && ' ' + numberText(e.quantity, false) + (stock ? ' 股' : ' 份')}
      {e.price != null && ' @ ' + quote(e.price)}
      {e.amount != null && ' ' + money(e.amount, false, currency)}
      {e.ratio != null && ' ' + numberText(e.ratio, false) + '×'}
      {!!sign(e.fee) && ' · 费用 ' + money(e.fee, false, currency)}
    </div>)}
  </>
}
