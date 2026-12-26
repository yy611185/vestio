import { useEffect, useId, useMemo, useRef, useState } from 'react'
import type { Amount, Client, ProductChartResponse } from './api'
import { Exact, money } from './format'
import { PillStrip } from './motion-primitives'

export type TrendDay = { date: string; assets: Amount; gain: Amount; stale?: boolean }
export type TrendRange = '1m' | '3m' | 'ytd' | '1y' | 'all'
const ranges: { value: TrendRange; label: string }[] = [
  { value: '1m', label: '1 月' }, { value: '3m', label: '3 月' }, { value: 'ytd', label: '今年' },
  { value: '1y', label: '1 年' }, { value: 'all', label: '全部' },
]

/** Pure calendar arithmetic on business dates; clamps to the end of shorter months. */
export function rangeStart(last: string, range: TrendRange) {
  if (range === 'all') return ''
  const [year, month, day] = last.split('-').map(Number)
  if (range === 'ytd') return `${year}-01-01`
  const index = year * 12 + month - 1 - { '1m': 1, '3m': 3, '1y': 12 }[range]
  const [y, m] = [Math.floor(index / 12), index % 12 + 1]
  const d = Math.min(day, new Date(Date.UTC(y, m, 0)).getUTCDate())
  return `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`
}

const PAD = 8
function plot(series: Amount[], width: number, height: number, pad = PAD) {
  const values = series.map(value => value == null ? null : new Exact(value))
  const valid = values.filter(v => v != null)
  if (valid.length < 2 || !width) return null
  const low = valid.reduce((a, b) => a.lt(b) ? a : b)
  const span = valid.reduce((a, b) => a.gt(b) ? a : b).minus(low)
  const points = values.map((v, i) => v && {
    x: i * width / (series.length - 1),
    y: span.isZero() ? height / 2 : pad + (1 - v.minus(low).div(span).toNumber()) * (height - pad * 2),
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
  return { points, line, area, dots, missing: series.length - valid.length }
}

export function AssetTrend({ days, loading, error, retry, range, setRange }: {
  range: TrendRange; setRange: (value: TrendRange) => void
  days?: TrendDay[]; loading?: boolean; error?: string; retry: () => void
}) {
  const gradient = useId()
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
  const chart = useMemo(() => plot(shown.map(d => d.assets), size.width, size.height), [shown, size])
  const last = shown.length - 1
  const index = Math.min(cursor ?? last, last)
  const point = chart?.points[index]
  const day = shown[index]
  const locate = (clientX: number) => {
    const rect = frame.current!.getBoundingClientRect()
    setCursor(Math.round(Math.max(0, Math.min(1, (clientX - rect.left) / rect.width)) * last))
  }
  const value = day && (day.assets == null ? '待估值' : money(day.assets, false))
  return <section className="asset-trend" aria-label="净资产走势" aria-busy={loading}>
    <PillStrip ariaLabel="走势时间范围" value={range} options={ranges} onChange={next => { setRange(next); setCursor(undefined) }} />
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
          <title>净资产走势，含资金进出</title>
          <defs><linearGradient id={gradient} x1="0" y1="0" x2="0" y2="1">
            <stop stopColor="var(--trend-shade)" stopOpacity=".24" />
            <stop offset="1" stopColor="var(--trend-shade)" stopOpacity=".055" />
          </linearGradient></defs>
          {[.18, .5, .82].map(y => <line key={y} x1="0" x2="100%" y1={size.height * y} y2={size.height * y} stroke="var(--border)" strokeDasharray="3 6" />)}
          <path d={chart.area} fill={`url(#${gradient})`} />
          <path d={chart.line} fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" strokeLinecap="round" />
          {chart.dots.map(p => <circle key={p.x} cx={p.x} cy={p.y} r="2.5" fill="currentColor" />)}
          {cursor !== undefined && point && <line x1={point.x} x2={point.x} y1="0" y2={size.height} stroke="currentColor" opacity=".35" />}
          {point && <circle cx={Math.max(5, Math.min(point.x, size.width - 5))} cy={point.y} r="4" fill="var(--trend-gold)" stroke="var(--surface)" strokeWidth="2" />}
        </svg>
        {cursor !== undefined && <div className="trend-readout tnum" style={{ left: `clamp(0px, ${point?.x ?? index * size.width / Math.max(1, last)}px - 88px, calc(100% - 176px))` }}>
          <strong>{value}</strong><span>{day.date}{day.stale ? ' 沿用前值' : ''}</span>
        </div>}
      </> : <p className="muted" role="status">
        {error && !days ? <>走势暂时无法加载：{error} <button type="button" className="link" onClick={retry}>重试</button></>
          : !days ? '正在加载走势…' : '该时间范围内至少需要两天有效估值才能绘制走势。'}
      </p>}
    </div>
    <div className="asset-trend-axis tnum" title="净资产走势，含资金进出">
      {chart && [...new Set([0, .25, .5, .75, 1].map(f => Math.round(last * f)))].map(i =>
        <span key={i} title={shown[i].date}>{last > 180 ? shown[i].date.slice(0, 7).replace('-', '.') : shown[i].date.slice(5).replace('-', '.')}</span>)}
    </div>
    {chart && chart.missing > 0 && <small>{chart.missing} 天缺少估值或汇率，未绘制。</small>}
  </section>
}

// Product charts are full histories. Keep only the values needed by visible cards and
// release queued work as soon as a card leaves the viewport, including during filtering.
const waiting = new Set<() => void>()
let active = 0
function pump() {
  while (active < 2 && waiting.size) {
    const next = waiting.values().next().value!
    waiting.delete(next)
    next()
  }
}

export function useCardPreview<T, V>(client: Client, path: string, select: (data: T) => V) {
  const element = useRef<HTMLDivElement>(null)
  const [result, setResult] = useState<V>()
  useEffect(() => {
    if (!element.current || !('IntersectionObserver' in window)) return
    let visible = false, done = false
    let request: AbortController | undefined
    const start = () => {
      const controller = new AbortController()
      request = controller
      active++
      client.request<T>(path, 'GET', undefined, controller.signal).then(data => {
        if (!controller.signal.aborted) setResult(select(data))
      }).catch(() => {
        // A preview is optional. The card still links to the full detail and its retry controls.
      }).finally(() => {
        if (!controller.signal.aborted) {
          done = true
          observer.disconnect()
          document.removeEventListener('visibilitychange', sync)
        }
        active--
        pump()
      })
    }
    const stop = () => {
      waiting.delete(start)
      request?.abort()
      request = undefined
    }
    const sync = () => {
      if (done) return
      if (!visible || document.hidden) stop()
      else if (!request) {
        waiting.add(start)
        pump()
      }
    }
    const observer = new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting
      sync()
    })
    observer.observe(element.current)
    document.addEventListener('visibilitychange', sync)
    return () => {
      done = true
      observer.disconnect()
      document.removeEventListener('visibilitychange', sync)
      stop()
    }
  }, [client, path, select])
  return { element, result }
}

const prices = (data: ProductChartResponse) => plot(data.points.slice(-90).map(p => p.price), 400, 44, 4)

export function PriceTrend({ client, path }: { client: Client; path: string }) {
  const { element, result } = useCardPreview(client, path, prices)
  const gradient = useId()
  return <div ref={element} className="price-trend">
    {result && <svg viewBox="0 0 400 76" preserveAspectRatio="none" role="img" aria-label="近期价格走势">
      <defs><linearGradient id={gradient} x1="0" y1="0" x2="0" y2="1">
        <stop stopColor="currentColor" stopOpacity=".18" />
        <stop offset="1" stopColor="currentColor" stopOpacity=".07" />
      </linearGradient></defs>
      <path d={result.area} fill={`url(#${gradient})`} />
      <path d={result.line} fill="none" stroke="currentColor" strokeWidth="1.3" strokeLinejoin="round" vectorEffect="non-scaling-stroke" />
      {result.dots.map(p => <circle key={p.x} cx={p.x} cy={p.y} r="1.5" fill="currentColor" />)}
    </svg>}
  </div>
}
