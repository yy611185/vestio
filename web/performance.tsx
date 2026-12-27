import { CustomSelect } from './select'
import { motion, useReducedMotion } from 'motion/react'
import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react'
import type { Client, AssetKind } from './api'
import { assetLabels, Exact, money, numberText, sign } from './format'
import { useResource } from './resources'
import { AllocationBand } from './overview'
import { PillStrip, QuietSkeleton, Segmented, TRANSITION_DATA, TRANSITION_SWITCH } from './motion-primitives'
import { rangeStart, type TrendRange } from './trend'
import { AppIcon } from './icons'
import './insights.css'

type Value = string | null
type Period = { date: string; gain: Value; dividend: Value; fx: Value; stale?: boolean }
type Day = Period & { assets: Value; pnl: Value }
type Report = {
  days: Day[]; months: Period[]; years: Period[]
  allocation: Record<string, { value: Value; weight: Value }>
  twr: Value; xirr: Value; benchmark: Value; excess: Value; drawdown: Value
  dividend_total: Value; fx_total: Value
}
const percent = (v: Value, signed = false) => {
  if (v == null) return '—'
  const scaled = new Exact(v).times(100)
  return numberText(scaled.toFixed(), false, 2, '', signed) + '%'
}
const signedPercent = (v: Value) => {
  const dir = sign(v, 4)
  return <span className={dir > 0 ? 'gain' : dir < 0 ? 'loss' : ''}>{percent(v, true)}</span>
}
const amount = (v: Value) => money(v, false)
const signedCell = (v: Value) => {
  const dir = sign(v, 2)
  return <span className={dir > 0 ? 'gain' : dir < 0 ? 'loss' : ''}>{money(v, false, 'CNY', true)}</span>
}

function plot(days: Day[], field: 'assets' | 'pnl') {
  const start = days.findIndex(day => day[field] != null)
  if (start < 0) return null
  const span = days.slice(start)
  const values = span.map(d => d[field] == null ? null : new Exact(d[field]))
  const valid = values.filter(v => v != null)
  const low = valid.reduce((a, b) => a.lt(b) ? a : b)
  const high = valid.reduce((a, b) => a.gt(b) ? a : b)
  const range = high.minus(low)
  const points = values.map((v, i) => v == null ? null : [
    values.length === 1 ? 250 : i * 500 / (values.length - 1),
    range.isZero() ? 64 : high.minus(v).div(range).times(114).toNumber() + 8
  ] as [number, number])
  const path = points.map((p, i) => p ? (points[i - 1] ? 'L' : 'M') + p[0].toFixed(2) + ' ' + p[1].toFixed(2) : '').join(' ')

  // Build continuous area segments respecting null gaps.
  const areas: string[] = []
  let seg: [number, number][] = []
  const flush = () => {
    if (seg.length >= 2) {
      const line = seg.map((pt, idx) => (idx === 0 ? 'M' : 'L') + pt[0].toFixed(2) + ' ' + pt[1].toFixed(2)).join(' ')
      areas.push(`${line} L${seg[seg.length - 1][0].toFixed(2)} 124 L${seg[0][0].toFixed(2)} 124 Z`)
    }
    seg = []
  }
  for (const pt of points) {
    if (pt) seg.push(pt)
    else flush()
  }
  flush()

  const dots = points.flatMap((p, i) => p && !points[i - 1] && !points[i + 1] ?
    <circle key={i} cx={p[0]} cy={p[1]} r="3.5" fill="currentColor" /> : [])
  return { span, points, path, areaPath: areas.join(' '), dots, count: valid.length, low, high }
}

const ranges = [
  { value: '1m', label: '1 月' }, { value: '3m', label: '3 月' }, { value: 'ytd', label: '今年' },
  { value: '1y', label: '1 年' }, { value: 'all', label: '全部' },
] satisfies { value: TrendRange; label: string }[]

function Curve({ days, field, title, valuation, children }: {
  days: Day[]; field: 'assets' | 'pnl'; title: string; valuation?: ReactNode; children?: ReactNode
}) {
  const [range, setRange] = useState<TrendRange>('all')
  const visible = useMemo(() => {
    const start = rangeStart(days.at(-1)!.date, range)
    return start ? days.filter(d => d.date >= start) : days
  }, [days, range])
  const chart = useMemo(() => plot(visible, field), [visible, field])
  const [cursor, setCursor] = useState<number>()
  const gradientId = useId().replace(/:/g, '')
  const reduced = useReducedMotion()
  const scrub = useRef<{ id: number; startX: number; startY: number; locked: boolean } | null>(null)
  const span = chart?.span ?? visible
  const last = span.length - 1
  const index = Math.min(cursor ?? last, last)
  const selected = span[index]
  const point = chart?.points[index]
  const active = cursor !== undefined

  const indexAtClientX = (el: SVGSVGElement, clientX: number) => {
    const rect = el.getBoundingClientRect()
    if (!rect.width) return last
    const x = (clientX - rect.left) / rect.width * 510 - 5
    return Math.round(Math.max(0, Math.min(1, x / 500)) * last)
  }

  const main = field === 'pnl'
  const [whole, fraction] = money(selected[field], false, 'CNY', main).split('.')
  const prefix = whole.match(/^[+-]?¥/)?.[0] ?? ''
  return <section className={'panel insight-card insight-curve ' + (main ? 'income-curve' : 'assets-curve')}>
    <div className="split">
      <div className="insight-heading">
        <h2>{main ? '累计收益' : title}</h2>
        <small>{main && !active ? days[0].date.replaceAll('-', '.') + ' 至今' : selected.date}{selected.stale && ' · 沿用前值'}</small>
        {valuation}
      </div>
      {main && <PillStrip options={ranges} value={range} onChange={v => { setCursor(undefined); setRange(v) }} role="group" ariaLabel="累计收益走势区间" />}
    </div>
    <div className="insight-amount">{selected[field] == null ? '待估值' :
      <><span>{prefix}</span>{whole.slice(prefix.length)}<span>.{fraction}</span></>}</div>
    {children}
    {!chart ? <p className="muted">暂无完整估值，请核对行情和汇率。</p>
      : chart.count === 1 ? <p className="muted">仅 {span[0].date} 有估值，至少需要两天数据才能绘制曲线。</p>
      : <>
        <svg viewBox="-5 0 510 130" preserveAspectRatio="none" role="slider" tabIndex={0} aria-label={title}
          aria-valuemin={0} aria-valuemax={last} aria-valuenow={index}
          aria-valuetext={selected.date + ' ' + money(selected[field], false)}
          onKeyDown={e => {
            const keys: Record<string, number> = { ArrowLeft: index - 1, ArrowRight: index + 1, Home: 0, End: last }
            if (e.key in keys) {
              e.preventDefault()
              setCursor(Math.max(0, Math.min(last, keys[e.key])))
            }
          }}
          onBlur={() => setCursor(undefined)}
          onPointerDown={e => {
            scrub.current = { id: e.pointerId, startX: e.clientX, startY: e.clientY, locked: e.pointerType === 'mouse' }
            setCursor(indexAtClientX(e.currentTarget, e.clientX))
          }}
          onPointerMove={e => {
            const s = scrub.current
            if (s && s.id === e.pointerId) {
              if (!s.locked) {
                const dx = Math.abs(e.clientX - s.startX)
                const dy = Math.abs(e.clientY - s.startY)
                if (dx > 6 && dx > dy) {
                  s.locked = true
                  try { e.currentTarget.setPointerCapture(e.pointerId) } catch {}
                } else if (dy > 8 && dy > dx) {
                  scrub.current = null
                  setCursor(undefined)
                  return
                }
              }
              setCursor(indexAtClientX(e.currentTarget, e.clientX))
              return
            }
            if (e.pointerType === 'mouse') {
              setCursor(indexAtClientX(e.currentTarget, e.clientX))
            }
          }}
          onPointerUp={e => {
            if (scrub.current?.id === e.pointerId) {
              if (e.currentTarget.hasPointerCapture?.(e.pointerId)) {
                try { e.currentTarget.releasePointerCapture(e.pointerId) } catch {}
              }
              scrub.current = null
              if (e.pointerType !== 'mouse') setCursor(undefined)
            }
          }}
          onPointerCancel={e => {
            if (scrub.current?.id === e.pointerId) {
              scrub.current = null
              setCursor(undefined)
            }
          }}
          onPointerLeave={e => {
            if (!scrub.current || e.pointerType === 'mouse') {
              scrub.current = null
              setCursor(undefined)
            }
          }}>
          <defs>
            <linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="var(--gold)" stopOpacity="0.29" />
              <stop offset="100%" stopColor="var(--gold)" stopOpacity="0.03" />
            </linearGradient>
          </defs>
          {chart.areaPath && (
            <motion.path
              key={'area:' + chart.areaPath}
              d={chart.areaPath}
              fill={`url(#${gradientId})`}
              initial={reduced ? false : { opacity: 0 }}
              animate={{ opacity: 1 }}
              transition={{ duration: 0.24, ease: TRANSITION_DATA.ease }}
            />
          )}
          <motion.path
            key={'line:' + chart.path}
            fill="none"
            stroke="currentColor"
            strokeWidth="2"
            vectorEffect="non-scaling-stroke"
            strokeLinecap="round"
            strokeLinejoin="round"
            d={chart.path}
            initial={reduced ? false : { pathLength: 0 }}
            animate={{ pathLength: 1 }}
            transition={TRANSITION_DATA}
          />
          {chart.dots}
          {active && point && (
            <line
              x1={point[0]}
              y1={4}
              x2={point[0]}
              y2={125}
              stroke="currentColor"
              strokeWidth="1"
              strokeDasharray="2 2"
              opacity=".42"
            />
          )}
          {point && active && (
            <circle cx={point[0]} cy={point[1]} r="9" fill="currentColor" opacity=".18" />
          )}
          {point && (
            <circle
              cx={point[0]}
              cy={point[1]}
              r={active ? 4.2 : 3.5}
              fill="currentColor"
              stroke="var(--surface)"
              strokeWidth={active ? 1.6 : 1.2}
            />
          )}
        </svg>
        <div className="split"><small>{span[0].date} — {span[last].date}</small>
          <small>{amount(chart.low.toString())} 至 {amount(chart.high.toString())}</small></div>
      </>}
    {chart && chart.count < visible.length && <small>{visible.length - chart.count} 天缺少估值或汇率，未绘制。</small>}
  </section>
}

function ReturnChart({ rows, daily = false }: { rows: Period[]; daily?: boolean }) {
  const scroller = useRef<HTMLDivElement>(null)
  const [active, setActive] = useState<number>()
  const [focused, setFocused] = useState<number>()
  const series = useMemo(() => {
    // The API returns one observation per calendar day, including weekends and missing quotes.
    const points = daily ? rows.slice(-371) : rows
    const values = points.map(row => row.gain == null ? null : new Exact(row.gain).toDecimalPlaces(2))
    const high = values.reduce<InstanceType<typeof Exact>>((a, b) => b && b.gt(a) ? b : a, new Exact(0))
    const low = values.reduce<InstanceType<typeof Exact>>((a, b) => b && b.lt(a) ? b : a, new Exact(0))
    const max = Exact.max(high, low.abs())
    const span = high.minus(low)
    const offset = daily && points.length ? new Date(points[0].date + 'T00:00:00Z').getUTCDay() : 0
    const zero = span.isZero() ? 50 : low.abs().div(span).times(100).toNumber()
    const units = max.gte(10000) ? 10000 : 1
    const marks = points.map(({ date, gain, stale }, i) => {
      const v = values[i]
      const x = daily ? Math.floor((i + offset) / 7) : i
      const y = daily ? (i + offset) % 7 : 0
      const size = !v || v.isZero() ? 0 : daily ? 18 + 66 * Math.sqrt(v.abs().div(max).toNumber()) : v.abs().div(span).times(100).toNumber()
      const label = date + ' ' + (v == null ? '待估值' : money(gain, false, 'CNY', true)) + (stale ? ' · 沿用前值' : '')
      const month = (!daily || date.endsWith('-01')) && ((i === 0 || date.slice(5, 7) === '01' ? date.slice(0, 4) + '.' : '') + Number(date.slice(5, 7)) + '月')
      return { date, v, x, y, size, label, month }
    })
    return { marks, units, zero }
  }, [rows, daily])
  const { marks, units, zero } = series
  useEffect(() => {
    if (scroller.current) scroller.current.scrollLeft = scroller.current.scrollWidth
  }, [marks.length])
  const selected = marks[active ?? focused ?? -1]
  const title = daily ? '每日收益' : '每月收益'
  return <section className="panel insight-card return-chart">
    <div className="split">
      <h2 className="insight-heading"><AppIcon name={daily ? 'grid' : 'analysis'} tier="sm" />{title}</h2>
      <small>{selected?.label ?? (daily ? '近 53 周 · 实心为盈，空心为亏，方块越大金额越大' : units === 1 ? '单位 · 元' : '单位 · 万元')}</small>
    </div>
    <div ref={scroller} className="return-scroll">
      <div className={daily ? 'daily-returns' : 'monthly-returns'} role="group" aria-label={title}
        style={daily ? { maxWidth: ((marks.at(-1)?.x ?? 0) + 1) * 24 } : undefined}
        onPointerLeave={() => setActive(undefined)} onBlur={() => setFocused(undefined)}
        onKeyDown={e => {
          const index = focused ?? marks.length - 1
          const step = daily ? 7 : 1
          const keys: Record<string, number> = { ArrowLeft: index - step, ArrowRight: index + step, Home: 0, End: marks.length - 1 }
          if (daily) { keys.ArrowUp = index - 1; keys.ArrowDown = index + 1 }
          if (e.key in keys) {
            e.preventDefault()
            setActive(undefined)
            const next = Math.max(0, Math.min(marks.length - 1, keys[e.key]))
            e.currentTarget.querySelectorAll('button')[next]?.focus()
          }
        }}>
        {!daily && <i className="returns-zero" style={{ bottom: zero + '%' }} />}
        {marks.map(({ date, v, x, y, size, label, month }, i) => {
          const positive = v?.gt(0)
          const color = positive ? 'var(--gain)' : 'var(--loss)'
          return <button type="button" key={date} aria-label={label} title={label} tabIndex={i === (focused ?? marks.length - 1) ? 0 : -1}
            onPointerEnter={() => setActive(i)} onFocus={() => setFocused(i)} onClick={() => setActive(i)}
            style={{ gridColumn: x + 1, gridRow: y + 1 }}>
            {month && <small style={daily ? { top: -24 - y * 22 } : undefined}>{month}</small>}
            {daily ? v == null ? <span className="missing">–</span> : size === 0 ? <i className="zero-day" /> :
              <i className="return-square" style={{ width: size + '%', borderColor: color, background: positive ? color : 'transparent' }} /> :
              <i className="return-column" style={{ height: size + '%', bottom: (positive ? zero : zero - size) + '%', background: color }}>
                <span className={v?.lt(0) ? 'below' : ''}>{v == null ? '—' : numberText(v.div(units).toFixed(), false, units === 1 ? 2 : 1)}</span>
              </i>}
          </button>
        })}
      </div>
    </div>
  </section>
}

function Comparison({ twr, benchmark, updating }: { twr: Value; benchmark: Value; updating: boolean }) {
  const values = [twr, benchmark].flatMap(v => v == null ? [] : [new Exact(v).abs()])
  const scale = values.length ? Exact.max(...values) : null
  return <dl className="metrics return-comparison">
    {([['我的 TWR', twr], ['同期基准', benchmark]] as const).map(([label, value], i) => (
      <div key={label}>
        <dt>{label}</dt>
        <dd>
          <span>{value != null && scale && !scale.isZero() && <i style={{
            width: new Exact(value).abs().div(scale).times(100).toNumber() + '%',
            background: sign(value) < 0 ? 'var(--loss)' : i ? 'var(--k4)' : 'var(--accent)',
          }} />}</span>
          {i ? <span>{updating ? '计算中…' : percent(value)}</span> : signedPercent(value)}
        </dd>
      </div>
    ))}
  </dl>
}

export function Performance({ client, path, version, valuation }: { client: Client; path: string; version: number; valuation?: ReactNode }) {
  const [target, setTarget] = useState('3')
  const [period, setPeriod] = useState<'days' | 'months' | 'years'>('months')
  const [page, setPage] = useState(0)
  const [retry, setRetry] = useState(0)
  const { data, error } = useResource<Report>(client, path + '/analysis?benchmark=' + target, version + retry)
  const [cached, setCached] = useState<{ client: Client; path: string; version: number; report: Report }>()

  useEffect(() => {
    if (data) setCached({ client, path, version, report: data })
  }, [client, data, path, version])

  const r = data ?? (!error && cached?.client === client && cached.path === path && cached.version === version ? cached.report : undefined)
  const updating = Boolean(r && !data && !error)

  if (error && !r) return <div role="alert" className="actions panel">{error} <button onClick={() => setRetry(n => n + 1)}>重试</button></div>
  if (!r) return <QuietSkeleton label="正在计算收益…" lines={2} />
  if (!r.days.length) return <section className="panel insight-card empty"><div className="split"><h2>累计收益</h2>{valuation}</div>暂无历史记录。账本有交易或资金流水后可查看收益分析。</section>
  const rows = r[period]
  const end = rows.length - page * 10
  const allocation = Object.entries(r.allocation).sort(([, a], [, b]) =>
    a.value == null || b.value == null ? Number(a.value == null) - Number(b.value == null) : new Exact(b.value).comparedTo(a.value))
  return <div className="performance">
    <div className="insight-grid">
      <Curve days={r.days} field="pnl" title="累计净盈亏" valuation={valuation}>
        <div className="insight-facts">
          <span>累计持仓汇兑 {signedCell(r.fx_total)}</span>
          <span>累计净分红 {signedCell(r.dividend_total)}</span>
        </div>
      </Curve>
      <div className="insight-stack">
        <section className="panel insight-card annual-return">
          <h2>年化收益率 <small>XIRR</small></h2>
          <strong>{signedPercent(r.xirr)}</strong>
          <small>计入每笔资金进出的时间</small>
        </section>
        <section className="panel insight-card">
          <div className="split comparison">
            <h2>对比基准</h2>
            <CustomSelect label="年化基准" value={target} onChange={setTarget}
              options={[0, 3, 5, 8, 10].map(n => ({ value: String(n), label: n + '%' }))} />
          </div>
          <Comparison twr={r.twr} benchmark={data?.benchmark ?? null} updating={updating} />
          <div className="split">
            <small>时间加权，剔除出入金影响</small>
            <span>超额收益 {data ? signedPercent(data.excess) : '—'}</span>
          </div>
          {error && <small className="error">{error} <button type="button" className="link" onClick={() => setRetry(n => n + 1)}>重试</button></small>}
        </section>
        <section className="panel insight-card split drawdown">
          <div><h2>最大回撤</h2><small>从高点到低点的最大跌幅</small></div>
          <strong>{percent(r.drawdown == null || sign(r.drawdown) === 0 ? r.drawdown : new Exact(r.drawdown).abs().neg().toFixed())}</strong>
        </section>
      </div>
    </div>
    <ReturnChart rows={r.months} />
    <ReturnChart rows={r.days} daily />
    <Curve days={r.days} field="assets" title="含现金总资产" />
    <div className="analysis-detail">
      <section className="panel insight-card">
        <div className="split">
          <h2>收益明细 <small>人民币</small></h2>
          <Segmented value={period} ariaLabel="统计周期" onChange={k => { setPeriod(k); setPage(0) }}
            options={[{ value: 'days', label: '按日' }, { value: 'months', label: '按月' }, { value: 'years', label: '按年' }]} />
        </div>
        <motion.div
          key={period + ':' + page}
          initial={{ opacity: 0.45 }}
          animate={{ opacity: 1 }}
          transition={TRANSITION_SWITCH}
          style={{ overflowX: 'auto' }}
        >
          <table><thead><tr><th>期间</th><th className="num">净收益</th><th className="num">持仓汇兑</th><th className="num">净分红</th></tr></thead>
            <tbody>{rows.slice(Math.max(0, end - 10), end).reverse().map(d => <tr key={d.date}>
              <td>{d.date}{d.stale && <small>沿用前值</small>}</td>
              <td className="num">{signedCell(d.gain)}</td><td className="num">{signedCell(d.fx)}</td><td className="num">{amount(d.dividend)}</td></tr>)}</tbody></table>
        </motion.div>
        {rows.length > 10 && <div className="split">
          <button disabled={!page} onClick={() => setPage(page - 1)}>较新</button>
          <small>{page + 1} / {Math.ceil(rows.length / 10)}</small>
          <button disabled={end <= 10} onClick={() => setPage(page + 1)}>更早</button>
        </div>}
      </section>
      <section className="panel insight-card">
        <h2>当前资产配置 <small>人民币</small></h2>
        {!allocation.length && <p className="muted">暂无持仓或现金余额</p>}
        {allocation.length > 0 && (() => {
          const weights = allocation.map(([, a]) => a.weight == null ? null : new Exact(a.weight))
          const totalWeight = weights.every((w): w is InstanceType<typeof Exact> => w != null)
            ? weights.reduce((s, w) => s.plus(w), new Exact(0))
            : null
          const canDrawChart = weights.every((w): w is InstanceType<typeof Exact> => w != null && w.gte(0) && w.lte(1))
            && totalWeight != null && totalWeight.gt(0) && totalWeight.lte('1.005')
          return <>
            {canDrawChart
              ? <AllocationBand slices={allocation.map(([key], i) => ({ key, share: weights[i]! }))} />
              : <p className="muted">含缺值或负余额，暂不绘制占比图，仅列示各项数值。</p>}
            <div>{allocation.map(([key, a], i) => <div key={key} className="allocation-row tnum">
              <i style={{ background: canDrawChart ? `var(--k${i + 1})` : 'var(--border)' }} aria-hidden="true" />
              <span>{key === 'cash' ? '现金' : assetLabels[key as AssetKind]}</span>
              <span>{amount(a.value)}</span><strong>{percent(a.weight)}</strong>
            </div>)}</div>
          </>
        })()}
      </section>
    </div>
    <small>{r.days[0].date} — {r.days.at(-1)!.date} · 收益率按总资产扣除外部资金流计算，含现金汇兑。净盈亏沿用总览口径。缺值或无法计算时显示 —。</small>
  </div>
}
