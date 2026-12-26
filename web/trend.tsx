import { useEffect, useMemo, useRef, useState } from 'react'
import type { Amount } from './api'
import { Exact, money } from './format'
import { PillStrip } from './motion-primitives'

export type TrendDay = { date: string; assets: Amount; gain: Amount; stale?: boolean }
type Range = '1m' | '3m' | 'ytd' | '1y' | 'all'
const ranges: { value: Range; label: string }[] = [
  { value: '1m', label: '1 月' }, { value: '3m', label: '3 月' }, { value: 'ytd', label: '今年' },
  { value: '1y', label: '1 年' }, { value: 'all', label: '全部' },
]

/** Pure calendar arithmetic on business dates; clamps to the end of shorter months. */
export function rangeStart(last: string, range: Range) {
  if (range === 'all') return ''
  const [year, month, day] = last.split('-').map(Number)
  if (range === 'ytd') return `${year}-01-01`
  const index = year * 12 + month - 1 - { '1m': 1, '3m': 3, '1y': 12 }[range]
  const [y, m] = [Math.floor(index / 12), index % 12 + 1]
  const d = Math.min(day, new Date(Date.UTC(y, m, 0)).getUTCDate())
  return `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`
}

const PAD = 8
function plot(days: TrendDay[], width: number, height: number) {
  const values = days.map(d => d.assets == null ? null : new Exact(d.assets))
  const valid = values.filter(v => v != null)
  if (valid.length < 2 || !width) return null
  const low = valid.reduce((a, b) => a.lt(b) ? a : b)
  const span = valid.reduce((a, b) => a.gt(b) ? a : b).minus(low)
  const points = values.map((v, i) => v && {
    x: PAD + i * (width - PAD * 2) / (days.length - 1),
    y: span.isZero() ? height / 2 : PAD + (1 - v.minus(low).div(span).toNumber()) * (height - PAD * 2),
  })
  let line = '', area = '', open: number | null = null
  const dots: { x: number; y: number }[] = []
  points.forEach((p, i) => {
    if (!p) return
    const joined = Boolean(points[i - 1]), last = !points[i + 1]
    line += `${joined ? 'L' : 'M'}${p.x.toFixed(1)} ${p.y.toFixed(1)}`
    area += joined ? `L${p.x.toFixed(1)} ${p.y.toFixed(1)}` : `M${p.x.toFixed(1)} ${height}L${p.x.toFixed(1)} ${p.y.toFixed(1)}`
    if (!joined) open = p.x
    if (last) {
      area += `L${p.x.toFixed(1)} ${height}L${open!.toFixed(1)} ${height}Z`
      if (!joined) dots.push(p)
    }
  })
  return { points, line, area, dots, missing: days.length - valid.length }
}

export function AssetTrend({ days, loading, error, retry }: {
  days?: TrendDay[]; loading?: boolean; error?: string; retry: () => void
}) {
  const [range, setRange] = useState<Range>('1y')
  const [cursor, setCursor] = useState<number>()
  const [size, setSize] = useState({ width: 0, height: 0 })
  const frame = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => setSize({ width: entry.contentRect.width, height: entry.contentRect.height }))
    observer.observe(frame.current!)
    return () => observer.disconnect()
  }, [])
  const shown = useMemo(() => {
    if (!days?.length) return []
    const start = rangeStart(days[days.length - 1].date, range)
    const inside = days.filter(d => d.date >= start)
    // Leading days without a valuation are not a gap in the series, only its absence.
    const first = inside.findIndex(d => d.assets != null)
    return first < 0 ? [] : inside.slice(first)
  }, [days, range])
  const chart = useMemo(() => plot(shown, size.width, size.height), [shown, size])
  const last = shown.length - 1
  const index = Math.min(cursor ?? last, last)
  const point = chart?.points[index]
  const day = shown[index]
  const locate = (clientX: number) => {
    const rect = frame.current!.getBoundingClientRect()
    setCursor(Math.round(Math.max(0, Math.min(1, (clientX - rect.left - PAD) / (rect.width - PAD * 2))) * last))
  }
  const value = day && (day.assets == null ? '待估值' : money(day.assets, false))
  return <section className="asset-trend" aria-label="净资产走势" aria-busy={loading}>
    <h2>净资产走势，含资金进出</h2>
    <div className="asset-trend-frame" ref={frame}>
      {chart ? <>
        <svg width={size.width} height={size.height} role="slider" tabIndex={0} aria-label="净资产走势"
          aria-valuemin={0} aria-valuemax={last} aria-valuenow={index} aria-valuetext={`${day.date} ${value}`}
          onPointerDown={e => locate(e.clientX)} onPointerMove={e => locate(e.clientX)}
          onPointerLeave={() => setCursor(undefined)} onPointerCancel={() => setCursor(undefined)} onBlur={() => setCursor(undefined)}
          onKeyDown={e => {
            const next: Record<string, number> = { ArrowLeft: index - 1, ArrowRight: index + 1, Home: 0, End: last }
            if (!(e.key in next)) return
            e.preventDefault()
            setCursor(Math.max(0, Math.min(last, next[e.key])))
          }}>
          <path d={chart.area} fill="currentColor" opacity=".06" />
          <path d={chart.line} fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" strokeLinecap="round" />
          {chart.dots.map(p => <circle key={p.x} cx={p.x} cy={p.y} r="2.5" fill="currentColor" />)}
          {cursor !== undefined && point && <line x1={point.x} x2={point.x} y1="0" y2={size.height} stroke="currentColor" opacity=".35" />}
          {point && <circle cx={point.x} cy={point.y} r="4" fill="currentColor" stroke="var(--surface)" strokeWidth="2" />}
        </svg>
        {cursor !== undefined && <div className="trend-readout tnum" style={{ left: `clamp(0px, ${point?.x ?? PAD + index * (size.width - PAD * 2) / Math.max(1, last)}px - 88px, calc(100% - 176px))` }}>
          <strong>{value}</strong><span>{day.date}{day.stale ? ' 沿用前值' : ''}</span>
        </div>}
      </> : <p className="muted" role="status">
        {error && !days ? <>走势暂时无法加载：{error} <button type="button" className="link" onClick={retry}>重试</button></>
          : !days ? '正在加载走势…' : '该时间范围内至少需要两天有效估值才能绘制走势。'}
      </p>}
    </div>
    <div className="asset-trend-axis tnum">
      <span>{shown[0]?.date}</span>
      <PillStrip ariaLabel="走势时间范围" value={range} options={ranges} onChange={next => { setRange(next); setCursor(undefined) }} />
      <span>{shown[last]?.date}</span>
    </div>
    {chart && chart.missing > 0 && <small>{chart.missing} 天缺少估值或汇率，未绘制。</small>}
  </section>
}
