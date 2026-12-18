import { CustomSelect } from './select'
import { motion, useReducedMotion } from 'motion/react'
import { useEffect, useId, useMemo, useRef, useState } from 'react'
import type { Client, AssetKind } from './api'
import { assetLabels, Exact, money, numberText, sign } from './format'
import { useResource } from './pages'
import { Metrics } from './portfolio'
import { QuietSkeleton, Segmented, TRANSITION_DATA, TRANSITION_SWITCH } from './motion-primitives'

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

function Curve({ days, field, title }: { days: Day[]; field: 'assets' | 'pnl'; title: string }) {
  const chart = useMemo(() => plot(days, field), [days, field])
  const [cursor, setCursor] = useState<number>()
  const gradientId = useId().replace(/:/g, '')
  const reduced = useReducedMotion()
  const scrub = useRef<{ id: number; startX: number; startY: number; locked: boolean } | null>(null)
  const span = chart?.span ?? days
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

  return <div className="trend">
    <h2>{title}</h2>
    <div className="split">
      <strong>{selected[field] == null ? '待估值' : field === 'pnl' ? signedCell(selected[field]) : money(selected[field], false)}</strong>
      <small>{selected.date} {selected.stale && '· 沿用前值'}</small>
    </div>
    {!chart ? <p className="muted">暂无完整估值，请核对行情和汇率。</p>
      : chart.count === 1 ? <p className="muted">仅 {span[0].date} 有估值，至少需要两天数据才能绘制曲线。</p>
      : <>
        <svg viewBox="-5 0 510 130" role="slider" tabIndex={0} aria-label={title}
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
              <stop offset="0%" stopColor="currentColor" stopOpacity="0.16" />
              <stop offset="100%" stopColor="currentColor" stopOpacity="0" />
            </linearGradient>
          </defs>
          {[8, 65, 122].map(y => (
            <path key={y} d={`M0 ${y}h500`} stroke="currentColor" strokeDasharray="2 3" opacity=".14" />
          ))}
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
    {chart && chart.count < days.length && <small>{days.length - chart.count} 天缺少估值或汇率，未绘制。</small>}
  </div>
}

export function Performance({ client, path, version }: { client: Client; path: string; version: number }) {
  const [target, setTarget] = useState('3')
  const [period, setPeriod] = useState<'days' | 'months' | 'years'>('months')
  const [page, setPage] = useState(0)
  const [retry, setRetry] = useState(0)
  const { data, error } = useResource<Report>(client, path + '/analysis?benchmark=' + target, version + retry)
  const [cached, setCached] = useState<{ path: string; version: number; report: Report }>()

  useEffect(() => {
    if (data) setCached({ path, version, report: data })
  }, [data, path, version])

  const r = data ?? (cached?.path === path && cached.version === version ? cached.report : undefined)
  const updating = Boolean(r && !data && !error)

  if (error && !r) return <div role="alert" className="actions panel">{error} <button onClick={() => setRetry(n => n + 1)}>重试</button></div>
  if (!r) return <QuietSkeleton label="正在计算收益…" lines={2} />
  if (!r.days.length) return <p className="panel empty">暂无历史记录。账本有交易或资金流水后可查看收益分析。</p>
  const rows = r[period]
  const end = rows.length - page * 10
  const allocation = Object.entries(r.allocation)
  return <div className="performance">
    <section className="panel">
      <div className="trends">
        <Curve days={r.days} field="assets" title="含现金总资产" />
        <Curve days={r.days} field="pnl" title="累计净盈亏" />
      </div>
      <Metrics items={[
        ['时间加权收益率 (TWR)', <>{signedPercent(r.twr)}<small>剔除出入金影响</small></>],
        ['年化内部收益率 (XIRR)', <>{signedPercent(r.xirr)}<small>综合资金进出时间</small></>],
        ['最大回撤', <>{percent(r.drawdown)}<small>高点至低点最大跌幅</small></>],
        ['累计净分红', money(r.dividend_total, false)],
        ['累计持仓汇兑', signedCell(r.fx_total)],
      ]} />
      <div className={'actions comparison' + (updating ? ' is-updating' : '')}>
        <CustomSelect label="年化基准" value={target} onChange={setTarget}
          options={[0, 3, 5, 8, 10].map(n => ({ value: String(n), label: n + '%' }))} />
        <span>同期基准 {data ? percent(data.benchmark) : updating ? '计算中…' : '—'}</span><span>超额收益 {data ? signedPercent(data.excess) : '—'}</span>
        <small>{r.days[0].date} — {r.days.at(-1)!.date}</small>
      </div>
      {error && <small className="error">{error} <button type="button" className="link" onClick={() => setRetry(n => n + 1)}>重试</button></small>}
      <small>收益率按总资产扣除外部资金流计算，含现金汇兑。净盈亏沿用总览口径。缺值或无法计算时显示 —。</small>
    </section>
    <div className="analysis-detail">
      <section className="panel">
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
          <table><thead><tr><th>期间</th><th>净收益</th><th>持仓汇兑</th><th>净分红</th></tr></thead>
            <tbody>{rows.slice(Math.max(0, end - 10), end).reverse().map(d => <tr key={d.date}>
              <td>{d.date}{d.stale && <small>沿用前值</small>}</td>
              <td>{signedCell(d.gain)}</td><td>{signedCell(d.fx)}</td><td>{amount(d.dividend)}</td></tr>)}</tbody></table>
        </motion.div>
        {rows.length > 10 && <div className="split">
          <button disabled={!page} onClick={() => setPage(page - 1)}>较新</button>
          <small>{page + 1} / {Math.ceil(rows.length / 10)}</small>
          <button disabled={end <= 10} onClick={() => setPage(page + 1)}>更早</button>
        </div>}
      </section>
      <section className="panel">
        <h2>当前资产配置 <small>人民币</small></h2>
        {!allocation.length && <p className="muted">暂无持仓或现金余额</p>}
        {allocation.length > 0 && (() => {
          const colorMap: Record<string, string> = {
            us_stock: 'var(--us)', hk_stock: 'var(--hk)', qdii: 'var(--qdii)',
            fund: 'var(--fund)', money: 'var(--money)', cash: 'var(--cash)',
          }
          const weights = allocation.map(([, a]) => a.weight == null ? null : new Exact(a.weight))
          const totalWeight = weights.every((w): w is InstanceType<typeof Exact> => w != null)
            ? weights.reduce((s, w) => s.plus(w), new Exact(0))
            : null
          const canDrawChart = weights.every((w): w is InstanceType<typeof Exact> => w != null && w.gte(0) && w.lte(1))
            && totalWeight != null && totalWeight.gt(0) && totalWeight.lte('1.005')
          const r = 27
          const c = 2 * Math.PI * r
          let offset = 0
          return <>
            {canDrawChart ? (
              <div className="donut-layout" style={{ paddingBottom: 4 }}>
                <svg className="donut-svg" viewBox="0 0 76 76" aria-hidden="true">
                  <circle cx="38" cy="38" r={r} fill="none" stroke="var(--track)" strokeWidth="11" />
                  <g transform="rotate(-90 38 38)">
                    {allocation.map(([k], idx) => {
                      const ratio = weights[idx]!.toNumber()
                      const segLen = ratio * c
                      const dashOffset = -offset
                      offset += segLen
                      return segLen > 0 ? <circle key={k} cx="38" cy="38" r={r} fill="none" stroke={colorMap[k] ?? 'var(--muted)'}
                        strokeWidth="11" strokeDasharray={`${segLen} ${c}`} strokeDashoffset={dashOffset} /> : null
                    })}
                  </g>
                </svg>
                <div className="donut-legend">
                  {allocation.map(([k, a]) => <div key={k} className="profit-row">
                    <span className="donut-legend-left"><i className={'donut-dot ' + k + '-dot'} aria-hidden="true" /><span>{k === 'cash' ? '现金' : assetLabels[k as AssetKind]}</span></span>
                    <strong className="tnum">{percent(a.weight)}</strong>
                  </div>)}
                </div>
              </div>
            ) : (
              <p className="muted">含缺值或负余额，暂不绘制占比图，仅列示各项数值。</p>
            )}
            {allocation.map(([k, a], idx) => {
              const w = weights[idx]
              return (
                <div key={k} className="allocation-item">
                  <div className="split">
                    <span className="donut-legend-left">
                      <i className={'donut-dot ' + k + '-dot'} aria-hidden="true" />
                      <span>{k === 'cash' ? '现金' : assetLabels[k as AssetKind]}</span>
                    </span>
                    <span className="tnum">{amount(a.value)}　{percent(a.weight)}</span>
                  </div>
                  {canDrawChart && w && (
                    <div className="allocation-track" aria-hidden="true">
                      <div className={'allocation-fill ' + k} style={{ width: w.times(100).toFixed(2) + '%' }} />
                    </div>
                  )}
                </div>
              )
            })}
          </>
        })()}
      </section>
    </div>
  </div>
}
