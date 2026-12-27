import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useReducedMotion } from 'motion/react'
import type { Amount, Client, ProductChartEvent, ProductChartPoint as Point, ProductChartResponse as Chart } from './api'
import { Exact, money, numberText, sign, tradeLabels } from './format'
import { QuietSkeleton, Segmented } from './motion-primitives'
import { useResource } from './resources'
import { CustomSelect } from './select'

const periods = [
  { value: 'holding', label: '持有期' },
  { value: '3m', label: '近3月' },
  { value: '1y', label: '近1年' },
  { value: 'all', label: '全部' },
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
    <div className="pc-toolbar">
      <div className="pc-heading">
        <h2>标的走势与收益</h2>
        {chart && <small>{stock ? '前复权收盘价' : '单位净值'}</small>}
        {chart?.product.split_adjusted && <span className="pc-tag">已前复权</span>}
      </div>
      {chart && <div className="pc-controls">
        <Segmented options={options} value={period} onChange={setPeriod} ariaLabel="走势区间" />
        {chart.accounts.length >= 2 && <CustomSelect aria-label="账户筛选" value={account} onChange={setAccount}
          options={[{ value: '', label: '全部账户' }, ...chart.accounts.map(a => ({
            value: String(a.account_id),
            label: [ledgerNames?.[a.ledger_id], a.platform, a.account_name, a.closed && '已清仓'].filter(Boolean).join(' · ')
          }))]} />}
      </div>}
    </div>
    {error ? <div role="alert" className="error">{error} <button className="link" onClick={() => setRetry(n => n + 1)}>重试</button></div>
      : !chart ? <QuietSkeleton label="正在加载标的走势" /> :
      <div className={updating ? 'is-updating' : ''} style={{ transition: reduced ? undefined : 'opacity var(--dur-switch)' }}>
        {!valid.length ? <p className="muted">暂无历史净值或行情，请先刷新估值。</p> :
          <Series key={period + ':' + account} chart={chart} points={points}
            digits={digits} only={valid.length === 1 ? valid[0] : undefined} />}
        {!!missing && <small className="pc-note">区间内有 {missing} 天缺少行情、净值或人民币盈亏，缺值处断开显示。</small>}
        {period === 'all' && chart.product.closed && !chart.product.post_close_tracking &&
          <p className="muted pc-note">清仓后未持续拉取行情，展示至最后有效记录。</p>}
      </div>}
  </section>
}

const labels = { ...tradeLabels, transfer_in: '转入', transfer_out: '转出' }
type TradeBadgeKind = 'B' | 'S' | 'B/S'
type CorpBadgeKind = 'D' | '×'

function eventBadgeKind(kind: ProductChartEvent['kind']): 'B' | 'S' | 'D' | '×' {
  switch (kind) {
    case 'sell': case 'transfer_out': return 'S'
    case 'dividend': return 'D'
    case 'split': return '×'
    default: return 'B'
  }
}

function classifyEvents(events: ProductChartEvent[]): { trade: TradeBadgeKind | null; corp: CorpBadgeKind[] } {
  let hasB = false, hasS = false, hasD = false, hasX = false
  for (const e of events) {
    const k = eventBadgeKind(e.kind)
    if (k === 'B') hasB = true
    else if (k === 'S') hasS = true
    else if (k === 'D') hasD = true
    else hasX = true
  }
  const trade: TradeBadgeKind | null = hasB && hasS ? 'B/S' : hasB ? 'B' : hasS ? 'S' : null
  const corp: CorpBadgeKind[] = []
  if (hasD) corp.push('D')
  if (hasX) corp.push('×')
  return { trade, corp }
}

function buildScale(
  values: Amount[],
  yTop: number,
  yBottom: number,
  options?: { padRatio?: string; clampMinZero?: boolean; includeZero?: boolean },
) {
  const valid = values.flatMap(v => v == null ? [] : [new Exact(v)])
  if (options?.includeZero) valid.push(new Exact(0))
  const rawLow = valid.reduce((a, b) => a.lt(b) ? a : b)
  const rawHigh = valid.reduce((a, b) => a.gt(b) ? a : b)
  const rawRange = rawHigh.minus(rawLow)
  let low = rawLow
  let high = rawHigh
  if (rawRange.isZero()) {
    const delta = rawHigh.isZero() ? new Exact(1) : rawHigh.abs().times('0.06')
    low = options?.clampMinZero && rawLow.minus(delta).lt(0) ? new Exact(0) : rawLow.minus(delta)
    high = rawHigh.plus(delta)
  } else if (options?.padRatio) {
    const pad = rawRange.times(options.padRatio)
    const paddedLow = rawLow.minus(pad)
    low = options.clampMinZero && rawLow.gte(0) && paddedLow.lt(0) ? new Exact(0) : paddedLow
    high = rawHigh.plus(pad)
  }
  const range = high.minus(low)
  const span = Math.max(1, yBottom - yTop)
  function y(v: string | InstanceType<typeof Exact>) {
    return range.isZero() ? (yTop + yBottom) / 2 : high.minus(v).div(range).times(span).plus(yTop).toNumber()
  }
  return { rawLow, rawHigh, rawRange, low, high, range, y }
}

function makeTicks(low: InstanceType<typeof Exact>, high: InstanceType<typeof Exact>, count: number) {
  const range = high.minus(low)
  const out: InstanceType<typeof Exact>[] = []
  for (let i = 0; i < count; i++) {
    out.push(high.minus(range.times(i).div(count - 1)))
  }
  return out
}

function buildCurve(
  values: Amount[],
  xs: number[],
  y: (v: string) => number,
  base: number,
) {
  const coords = values.map(v => v == null ? null : y(v))
  const lines: string[] = []
  const areas: string[] = []
  const singleDots: { i: number; x: number; y: number }[] = []
  let segment = ''
  let start = 0
  for (let i = 0; i < coords.length; i++) {
    const cy = coords[i]
    if (cy == null) continue
    if (!segment) start = i
    segment += (segment ? 'L' : 'M') + xs[i].toFixed(2) + ' ' + cy.toFixed(2)
    if (coords[i + 1] != null) continue
    if (start === i) {
      singleDots.push({ i, x: xs[i], y: cy })
    } else {
      lines.push(segment)
      areas.push(segment + 'L' + xs[i].toFixed(2) + ' ' + base.toFixed(2) + 'L' + xs[start].toFixed(2) + ' ' + base.toFixed(2) + 'Z')
    }
    segment = ''
  }
  return { coords, linePath: lines.join(''), areaPath: areas.join(''), singleDots }
}

function formatAxisPnl(value: InstanceType<typeof Exact>) {
  if (value.isZero()) return '¥0'
  const abs = value.abs()
  const signText = value.lt(0) ? '-' : '+'
  if (abs.gte('100000000')) {
    return signText + '¥' + abs.div('100000000').toFixed(2) + '亿'
  }
  if (abs.gte('100000')) {
    const scaled = abs.div('10000')
    return signText + '¥' + scaled.toFixed(scaled.gte(100) ? 1 : 2) + '万'
  }
  const precision = abs.gte(1000) ? 0 : 2
  return money(value.toFixed(), false, 'CNY', true, precision)
}

function signed(value: Amount, currency = 'CNY') {
  const direction = sign(value)
  return <span className={direction > 0 ? 'gain' : direction < 0 ? 'loss' : ''}>{money(value, false, currency, true)}</span>
}

function useObservedWidth() {
  const [node, setNode] = useState<HTMLDivElement | null>(null)
  const [width, setWidth] = useState(760)
  const ref = useCallback((el: HTMLDivElement | null) => {
    setNode(el)
  }, [])
  useLayoutEffect(() => {
    if (!node) return
    const update = () => {
      const next = Math.round(node.getBoundingClientRect().width)
      if (next > 0) setWidth(prev => Math.abs(prev - next) >= 1 ? next : prev)
    }
    update()
    if (typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(update)
    ro.observe(node)
    return () => ro.disconnect()
  }, [node])
  return { ref, width }
}

interface PlacedTradeMarker {
  index: number
  kind: TradeBadgeKind
  x: number
  anchorY: number
  y: number
  width: number
  height: number
}

interface PlacedCorpMarker {
  index: number
  kind: CorpBadgeKind
  x: number
  y: number
}

const BADGE_H = 14

function layoutTradeMarkers(
  points: Point[],
  xs: number[],
  priceCoords: (number | null)[],
  costCoords: (number | null)[],
  minY: number,
  maxY: number,
): PlacedTradeMarker[] {
  const placed: PlacedTradeMarker[] = []
  const fallbackY = (minY + maxY) / 2
  const baseOffsets = [14, -14, 30, -30, 46, -46, 62, -62, 78, -78, 94, -94]

  for (let i = 0; i < points.length; i++) {
    const { trade } = classifyEvents(points[i].events)
    if (!trade) continue
    const w = trade === 'B/S' ? 21 : 14
    const anchorY = priceCoords[i] ?? costCoords[i] ?? fallbackY
    const order = trade === 'B' ? baseOffsets : baseOffsets.map(v => -v)
    let bestY = Math.max(minY, Math.min(maxY, anchorY + order[0]))
    let bestScore = Number.POSITIVE_INFINITY

    for (const offset of order) {
      const cy = Math.max(minY, Math.min(maxY, anchorY + offset))
      let overlapArea = 0
      for (const other of placed) {
        const ox = Math.max(0, (w + other.width) / 2 + 2 - Math.abs(xs[i] - other.x))
        const oy = Math.max(0, BADGE_H + 2 - Math.abs(cy - other.y))
        overlapArea += ox * oy
      }
      const distPenalty = Math.abs(cy - anchorY) * 0.25
      const score = overlapArea * 100 + distPenalty
      if (score < bestScore) {
        bestScore = score
        bestY = cy
      }
      if (overlapArea === 0) break
    }
    placed.push({ index: i, kind: trade, x: xs[i], anchorY, y: bestY, width: w, height: BADGE_H })
  }
  return placed
}

function layoutCorpMarkers(
  points: Point[],
  xs: number[],
  trackY: number,
  minTrackY: number,
): { markers: PlacedCorpMarker[]; topY: number } {
  const placed: PlacedCorpMarker[] = []
  const rowStep = 14
  let topY = trackY

  for (let i = 0; i < points.length; i++) {
    const { corp } = classifyEvents(points[i].events)
    if (!corp.length) continue
    // Keep corporate actions anchored at exact date X; stack vertically if colliding.
    const x = xs[i]
    for (const kind of corp) {
      let chosenY = trackY
      let bestOverlap = Number.POSITIVE_INFINITY
      for (let row = 0; row < 4; row++) {
        const cy = Math.max(minTrackY, trackY - row * rowStep)
        let overlap = 0
        for (const other of placed) {
          const ox = Math.max(0, 14 - Math.abs(x - other.x))
          const oy = Math.max(0, 13 - Math.abs(cy - other.y))
          overlap += ox * oy
        }
        if (overlap < bestOverlap) {
          bestOverlap = overlap
          chosenY = cy
        }
        if (overlap === 0) break
      }
      topY = Math.min(topY, chosenY)
      placed.push({ index: i, kind, x, y: chosenY })
    }
  }
  return { markers: placed, topY }
}

function clientXToSvgX(svg: SVGSVGElement | null, clientX: number, svgWidth: number) {
  if (!svg) return 0
  const ctm = svg.getScreenCTM()
  if (ctm && typeof DOMPoint !== 'undefined') {
    const pt = new DOMPoint(clientX, 0).matrixTransform(ctm.inverse())
    if (Number.isFinite(pt.x)) return pt.x
  }
  const rect = svg.getBoundingClientRect()
  if (!rect.width) return 0
  return (clientX - rect.left) * (svgWidth / rect.width)
}

function Series({ chart, points, digits, only }: { chart: Chart; points: Point[]; digits: number; only?: Point }) {
  const id = useId().replace(/:/g, '')
  const { ref: frameRef, width: containerWidth } = useObservedWidth()
  const svgRef = useRef<SVGSVGElement>(null)
  const [cursor, setCursor] = useState<number>()
  const gesture = useRef<{ id: number; x: number; y: number; locked: boolean } | null>(null)

  const { currency, kind } = chart.product
  const stock = kind.endsWith('_stock')
  const title = stock ? '收盘价' : '单位净值'
  const quote = (v: Amount) => money(v, false, currency, false, digits)
  const compact = containerWidth < 520

  const layout = useMemo(() => {
    const W = Math.max(240, containerWidth)
    const hasCorp = points.some(pt => classifyEvents(pt.events).corp.length > 0)
    const priceH = compact ? 182 : 216
    const pnlH = compact ? 92 : 104
    const xAxisH = compact ? 20 : 22
    const totalH = priceH + pnlH + xAxisH

    const priceYTop = 20
    const corpTrackY = priceH - 11
    const priceYBottom = priceH - (hasCorp ? 30 : 18)
    const pnlYTop = priceH + 24
    const pnlYBottom = priceH + pnlH - 10

    const priceScale = buildScale(
      points.flatMap(pt => [pt.price, pt.avg_cost]),
      priceYTop,
      priceYBottom,
      { padRatio: '0.07', clampMinZero: true },
    )
    const profit = points.map(pt => pt.pnl_cny)
    const observedPnl = profit.filter(v => v != null)
    const hasPnl = observedPnl.length > 0
    const pnlBounds = hasPnl ? buildScale(observedPnl, pnlYTop, pnlYBottom) : null
    const pnlScale = buildScale(profit, pnlYTop, pnlYBottom, { padRatio: '0.08', includeZero: true })
    const baseline = pnlScale.y(new Exact(0))

    // Deduplicate formatted price ticks (guards against flat or ultra-narrow NAV ranges)
    const rawPriceTicks = priceScale.rawRange.isZero()
      ? [priceScale.rawHigh]
      : makeTicks(priceScale.low, priceScale.high, compact ? 4 : 5)
    const priceTicks: { val: InstanceType<typeof Exact>; y: number; label: string }[] = []
    const seenPriceLabels = new Set<string>()
    for (const val of rawPriceTicks) {
      const label = quote(val.toFixed())
      if (seenPriceLabels.has(label)) continue
      seenPriceLabels.add(label)
      priceTicks.push({ val, y: priceScale.y(val), label })
    }

    // Only synthesize non-zero PnL axis ticks when non-zero PnL observations actually exist
    const pnlTicks: { val: InstanceType<typeof Exact>; y: number; label: string; isZero: boolean }[] = []
    if (!hasPnl || pnlScale.rawRange.isZero()) {
      pnlTicks.push({ val: new Exact(0), y: baseline, label: '¥0', isZero: true })
    } else {
      const pnlRawTicks = [pnlScale.high, new Exact(0), pnlScale.low]
      const seenPnlLabels = new Set<string>()
      for (const val of pnlRawTicks) {
        const ty = pnlScale.y(val)
        const isZero = val.isZero()
        const label = formatAxisPnl(val)
        if (!isZero && Math.abs(ty - baseline) < 15) continue
        if (pnlTicks.some(t => Math.abs(t.y - ty) < 14) || seenPnlLabels.has(label)) continue
        seenPnlLabels.add(label)
        pnlTicks.push({ val, y: ty, label, isZero })
      }
      if (!pnlTicks.some(t => t.isZero)) {
        pnlTicks.push({ val: new Exact(0), y: baseline, label: '¥0', isZero: true })
      }
    }

    // Last valid price for horizontal reference line & right-axis tag
    let lastValidPriceIdx = -1
    for (let i = points.length - 1; i >= 0; i--) {
      if (points[i].price != null) { lastValidPriceIdx = i; break }
    }
    const lastPriceLabel = lastValidPriceIdx >= 0 ? quote(points[lastValidPriceIdx].price) : ''
    const maxPnlLabel = pnlBounds
      ? Math.max(formatAxisPnl(pnlBounds.rawHigh).length, formatAxisPnl(pnlBounds.rawLow).length)
      : 2

    const maxChars = Math.max(
      ...priceTicks.map(t => t.label.length),
      ...pnlTicks.map(t => t.label.length),
      lastPriceLabel.length,
      maxPnlLabel,
      6,
    )
    const maxAxisW = Math.min(compact ? 94 : 112, Math.floor(W * 0.36))
    const axisW = Math.max(compact ? 56 : 66, Math.min(maxAxisW, Math.ceil(maxChars * 6.5) + 16))
    const padL = compact ? 8 : 12
    const padR = 8
    const axisX = W - axisW
    const plotLeft = padL
    const plotRight = Math.max(plotLeft + 60, axisX - padR)
    const plotW = plotRight - plotLeft

    const xs = points.map((_, i) => plotLeft + (points.length <= 1 ? plotW / 2 : i * plotW / (points.length - 1)))
    const priceCurve = buildCurve(points.map(pt => pt.price), xs, priceScale.y, priceYBottom)
    const costCurve = buildCurve(points.map(pt => pt.avg_cost), xs, priceScale.y, priceYBottom)
    const pnlCurve = buildCurve(profit, xs, pnlScale.y, baseline)

    // Peak and trough annotations on actual price observations
    let peakIdx = -1, troughIdx = -1
    let peakVal: InstanceType<typeof Exact> | null = null
    let troughVal: InstanceType<typeof Exact> | null = null
    for (let i = 0; i < points.length; i++) {
      const pv = points[i].price
      if (pv == null) continue
      const ex = new Exact(pv)
      if (!peakVal || ex.gt(peakVal)) { peakVal = ex; peakIdx = i }
      if (!troughVal || ex.lt(troughVal)) { troughVal = ex; troughIdx = i }
    }
    const showExtrema = peakIdx >= 0 && troughIdx >= 0 && peakVal != null && troughVal != null && !peakVal.eq(troughVal)

    const corpLayout = hasCorp
      ? layoutCorpMarkers(points, xs, corpTrackY, priceYTop + 14)
      : { markers: [], topY: priceH }
    const tradeMaxY = hasCorp ? Math.max(priceYTop + 10, corpLayout.topY - 14) : priceH - 10
    const tradeMarkers = layoutTradeMarkers(
      points,
      xs,
      priceCurve.coords,
      costCurve.coords,
      10,
      tradeMaxY,
    )

    // Evenly spaced X-axis date ticks
    const tickCount = Math.min(points.length, compact ? 3 : 5)
    const xTickIndices: number[] = []
    if (tickCount === 1) xTickIndices.push(0)
    else {
      for (let t = 0; t < tickCount; t++) {
        const idx = Math.round(t * (points.length - 1) / (tickCount - 1))
        if (!xTickIndices.includes(idx)) xTickIndices.push(idx)
      }
    }

    return {
      W, totalH, priceH, pnlH, xAxisH, axisW, axisX, plotLeft, plotRight, plotW,
      priceYTop, priceYBottom, pnlYTop, pnlYBottom, hasCorp, hasPnl,
      priceScale, pnlScale, pnlBounds, baseline,
      priceTicks, pnlTicks,
      xs, priceCurve, costCurve, pnlCurve,
      peakIdx, troughIdx, peakVal, troughVal, showExtrema,
      lastValidPriceIdx, tradeMarkers, corpMarkers: corpLayout.markers, corpTopY: corpLayout.topY,
      xTickIndices,
    }
  }, [points, containerWidth, compact, currency, digits])

  const last = points.length - 1
  const index = Math.min(cursor ?? last, last)
  const p = only ?? points[index]
  const active = cursor != null

  function move(clientX: number) {
    const svgX = clientXToSvgX(svgRef.current, clientX, layout.W)
    const ratio = (svgX - layout.plotLeft) / Math.max(1, layout.plotW)
    setCursor(Math.round(Math.min(1, Math.max(0, ratio)) * last))
  }
  function clear() {
    gesture.current = null
    setCursor(undefined)
  }

  const activeX = layout.xs[index]
  const activePriceY = layout.priceCurve.coords[index]
  const activeCostY = layout.costCurve.coords[index]
  const activePnlY = layout.pnlCurve.coords[index]
  const lastPriceY = layout.lastValidPriceIdx >= 0 ? layout.priceCurve.coords[layout.lastValidPriceIdx] : null
  const lastPriceVal = layout.lastValidPriceIdx >= 0 ? points[layout.lastValidPriceIdx].price : null
  const activePnlDir = sign(p.pnl_cny)
  const activePnlColor = !activePnlDir ? 'var(--secondary)' : activePnlDir < 0 ? 'var(--loss)' : 'var(--gain)'
  const activePnlPillBg = !activePnlDir ? 'var(--secondary)' : activePnlDir < 0 ? 'var(--chart-pill-loss)' : 'var(--chart-pill-gain)'
  const activePnlPillFg = !activePnlDir ? 'var(--surface)' : 'var(--chart-pill-fg)'

  const hideLatestPill = active && activePriceY != null && lastPriceY != null && Math.abs(activePriceY - lastPriceY) < 18
  const datePillW = 72
  const datePillX = layout.plotW <= datePillW
    ? layout.plotLeft + layout.plotW / 2
    : Math.max(layout.plotLeft + datePillW / 2, Math.min(layout.plotRight - datePillW / 2, activeX))

  const renderExtremum = (idx: number, val: InstanceType<typeof Exact>, isPeak: boolean) => {
    const ex = layout.xs[idx]
    const ey = layout.priceCurve.coords[idx]
    if (ey == null) return null
    const text = quote(val.toFixed())
    const textW = Math.ceil(text.length * 6.4) + 2
    const stemLen = 10
    const gap = 3
    const minY = 10
    const maxY = layout.hasCorp ? Math.max(minY, layout.corpTopY - 12) : layout.priceH - 8
    const preferLeft = ex > layout.plotLeft + layout.plotW * 0.65
    const sides = preferLeft ? [true, false] : [false, true]
    const dyOffsets = isPeak ? [-2, -10, 8, -16] : [4, 12, -8, 16]

    let best = { left: preferLeft, y: Math.max(minY, Math.min(maxY, ey + (isPeak ? -2 : 4))), score: Number.POSITIVE_INFINITY }
    for (const dy of dyOffsets) {
      const cy = Math.max(minY, Math.min(maxY, ey + dy))
      for (const left of sides) {
        const stemEnd = left ? ex - stemLen : ex + stemLen
        const boxLeft = left ? stemEnd - gap - textW : stemEnd + gap
        const boxRight = boxLeft + textW
        if (boxLeft < layout.plotLeft || boxRight > layout.plotRight) continue
        const boxTop = cy - 6
        const boxBottom = cy + 6
        let overlap = 0
        for (const m of layout.tradeMarkers) {
          const mLeft = m.x - m.width / 2 - 3
          const mRight = m.x + m.width / 2 + 3
          const mTop = m.y - m.height / 2 - 3
          const mBottom = m.y + m.height / 2 + 3
          const ox = Math.max(0, Math.min(boxRight, mRight) - Math.max(boxLeft, mLeft))
          const oy = Math.max(0, Math.min(boxBottom, mBottom) - Math.max(boxTop, mTop))
          overlap += ox * oy
        }
        const score = overlap * 10 + Math.abs(dy)
        if (score < best.score) {
          best = { left, y: cy, score }
          if (overlap === 0 && Math.abs(dy) <= 4) break
        }
      }
      if (best.score <= 4) break
    }

    const stemEnd = best.left ? ex - stemLen : ex + stemLen
    const textX = best.left ? stemEnd - gap : stemEnd + gap
    return <g className="pc-extremum" aria-hidden="true">
      <line x1={ex} y1={ey} x2={stemEnd} y2={best.y} stroke="var(--muted)" strokeWidth="1" />
      <text
        x={textX} y={best.y + 3.5}
        textAnchor={best.left ? 'end' : 'start'}
        fontSize="10.5"
        fill="var(--secondary)"
        stroke="var(--surface)"
        strokeWidth="3"
        strokeLinejoin="round"
        paintOrder="stroke"
      >
        {text}
      </text>
    </g>
  }

  const badgeColors: Record<TradeBadgeKind, string> = {
    B: 'var(--chart-buy)',
    S: 'var(--chart-sell)',
    'B/S': 'var(--chart-both)',
  }

  return <>
    <div className="pc-hud">
      <div className="pc-hud-date">
        <strong>{p.date}</strong>
        {p.stale && <span className="pc-tag warn">沿用前值</span>}
        {p.price == null && <span className="pc-tag warn">待估值</span>}
        {p.avg_cost == null && <span className="pc-tag">空仓</span>}
      </div>
      <div className="pc-hud-metrics">
        <span className="pc-metric"><span className="pc-metric-label"><i className="pc-swatch price" />{title}</span><strong>{quote(p.price)}</strong></span>
        <span className="pc-metric"><span className="pc-metric-label"><i className="pc-swatch cost" />持仓均价</span><strong>{p.avg_cost == null ? '空仓' : quote(p.avg_cost)}</strong></span>
        <span className="pc-metric"><span className="pc-metric-label">累计净盈亏</span><strong>{signed(p.pnl_cny)}</strong></span>
        <span className="pc-metric"><span className="pc-metric-label">较上点</span><strong>{signed(p.gain_cny)}</strong></span>
        {currency !== 'CNY' && <span className="pc-metric"><span className="pc-metric-label">原币盈亏</span><strong>{signed(p.pnl, currency)}</strong></span>}
      </div>
    </div>

    {only ? <p className="muted">仅 {only.date} 有数据，至少需要两天数据才能绘制走势曲线。</p> :
      <>
        <div
          ref={frameRef}
          className="pc-frame"
          role="slider"
          tabIndex={0}
          aria-label={title + '与累计净盈亏'}
          aria-valuemin={0}
          aria-valuemax={last}
          aria-valuenow={index}
          aria-valuetext={p.date + ' ' + title + quote(p.price) + ' 持仓均价' + (p.avg_cost == null ? '空仓' : quote(p.avg_cost)) + ' 累计净盈亏' + money(p.pnl_cny, false)}
          onKeyDown={e => {
            const next = new Map([['ArrowLeft', index - 1], ['ArrowRight', index + 1], ['Home', 0], ['End', last]]).get(e.key)
            if (next == null) return
            e.preventDefault()
            setCursor(Math.max(0, Math.min(last, next)))
          }}
          onBlur={clear}
          onPointerCancel={clear}
          onPointerDown={e => {
            gesture.current = { id: e.pointerId, x: e.clientX, y: e.clientY, locked: e.pointerType === 'mouse' }
            move(e.clientX)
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
            move(e.clientX)
          }}
          onPointerUp={e => {
            if (gesture.current?.id !== e.pointerId) return
            try {
              if (e.currentTarget.hasPointerCapture(e.pointerId)) e.currentTarget.releasePointerCapture(e.pointerId)
            } catch {}
            gesture.current = null
          }}
          onPointerLeave={e => { if (e.pointerType === 'mouse') clear() }}
        >
          <svg
            ref={svgRef}
            width={layout.W}
            height={layout.totalH}
            viewBox={`0 0 ${layout.W} ${layout.totalH}`}
            aria-hidden="true"
          >
            <defs>
              <linearGradient id={id + 'area'} x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stopColor="var(--soft-ink)" stopOpacity="0.16" />
                <stop offset="100%" stopColor="var(--soft-ink)" stopOpacity="0.01" />
              </linearGradient>
              <clipPath id={id + 'plot'}>
                <rect x="0" y="0" width={Math.max(0, layout.axisX - 2)} height={layout.priceH + layout.pnlH} />
              </clipPath>
              <clipPath id={id + 'axis'}>
                <rect x={layout.axisX + 1} y="0" width={Math.max(0, layout.axisW - 2)} height={layout.priceH + layout.pnlH} />
              </clipPath>
              <clipPath id={id + 'gain'}>
                <rect x={layout.plotLeft - 2} y={layout.priceH} width={layout.plotW + 4} height={Math.max(0, layout.baseline - layout.priceH)} />
              </clipPath>
              <clipPath id={id + 'loss'}>
                <rect x={layout.plotLeft - 2} y={layout.baseline} width={layout.plotW + 4} height={Math.max(0, layout.priceH + layout.pnlH - layout.baseline)} />
              </clipPath>
            </defs>

            {/* Price pane horizontal gridlines & right Y-axis labels */}
            {layout.priceTicks.map((tick, idx) => (
              <g key={'pt' + idx}>
                <line x1={0} y1={tick.y} x2={layout.axisX} y2={tick.y} stroke="var(--border)" strokeWidth="1" strokeDasharray={idx === 0 || idx === layout.priceTicks.length - 1 ? undefined : '2 3'} strokeOpacity="0.8" />
                <text x={layout.W - 6} y={tick.y + 3.5} textAnchor="end" fontSize="10.5" fill="var(--muted)" clipPath={`url(#${id}axis)`}>
                  {tick.label}
                </text>
              </g>
            ))}

            {/* Right Y-axis vertical divider & pane separators */}
            <line x1={layout.axisX} y1={0} x2={layout.axisX} y2={layout.priceH + layout.pnlH} stroke="var(--border)" strokeWidth="1" />
            <line x1={0} y1={layout.priceH} x2={layout.W} y2={layout.priceH} stroke="var(--border)" strokeWidth="1" />
            <line x1={0} y1={layout.priceH + layout.pnlH} x2={layout.W} y2={layout.priceH + layout.pnlH} stroke="var(--border)" strokeWidth="1" />

            {/* Price area & line */}
            {layout.priceCurve.areaPath && <path d={layout.priceCurve.areaPath} fill={`url(#${id}area)`} />}
            {layout.priceCurve.linePath && <path d={layout.priceCurve.linePath} fill="none" stroke="var(--soft-ink)" strokeWidth="1.6" strokeLinejoin="round" strokeLinecap="round" />}
            {layout.priceCurve.singleDots.map(d => <circle key={'pd' + d.i} cx={d.x} cy={d.y} r="2.5" fill="var(--soft-ink)" />)}

            {/* Average cost dashed line */}
            {layout.costCurve.linePath && <path d={layout.costCurve.linePath} fill="none" stroke="var(--warn)" strokeWidth="1.25" strokeDasharray="4 3" strokeLinejoin="round" />}
            {layout.costCurve.singleDots.map(d => <circle key={'cd' + d.i} cx={d.x} cy={d.y} r="2" fill="var(--warn)" />)}

            {/* Latest price reference dashed line & right-axis pill */}
            {lastPriceY != null && lastPriceVal != null && <>
              <line x1={0} y1={lastPriceY} x2={layout.axisX} y2={lastPriceY} stroke="var(--soft-ink)" strokeWidth="1" strokeDasharray="2 3" strokeOpacity="0.6" />
              {!hideLatestPill && <g clipPath={`url(#${id}axis)`}>
                <g transform={`translate(${layout.axisX + 2}, ${Math.max(1, Math.min(layout.priceH - 18, lastPriceY - 8.5))})`}>
                  <rect width={layout.axisW - 4} height="17" rx="3" fill="var(--chart-pill-accent)" />
                  <text x={layout.axisW - 8} y="12" textAnchor="end" fontSize="10" fontWeight="600" fill="var(--chart-pill-fg)">
                    {quote(lastPriceVal)}
                  </text>
                </g>
              </g>}
            </>}

            {/* Peak & trough callouts */}
            {layout.showExtrema && renderExtremum(layout.peakIdx, layout.peakVal!, true)}
            {layout.showExtrema && renderExtremum(layout.troughIdx, layout.troughVal!, false)}

            {/* Trade markers (B / S / B/S) — compact Longbridge-style tags */}
            {layout.tradeMarkers.map(m => {
              const isSelected = active && index === m.index
              const fill = badgeColors[m.kind]
              const edgeY = m.y < m.anchorY ? m.y + m.height / 2 : m.y - m.height / 2
              return <g key={'tm' + m.index} className="pc-marker">
                <line x1={m.x} y1={m.anchorY} x2={m.x} y2={edgeY} stroke={fill} strokeWidth="1" strokeOpacity="0.5" />
                <circle cx={m.x} cy={m.anchorY} r="2" fill={fill} stroke="var(--surface)" strokeWidth="0.8" />
                <g transform={`translate(${m.x}, ${m.y})`}>
                  {isSelected && <rect x={-m.width / 2 - 2} y={-m.height / 2 - 2} width={m.width + 4} height={m.height + 4} rx="4.5" fill="none" stroke={fill} strokeWidth="1.5" strokeOpacity="0.55" />}
                  <rect x={-m.width / 2} y={-m.height / 2} width={m.width} height={m.height} rx="3" fill={fill} stroke="var(--surface)" strokeWidth="1" />
                  <text textAnchor="middle" y="3.2" fontSize={m.kind === 'B/S' ? '8' : '9'} fontWeight="700" fill="var(--chart-badge-fg)">{m.kind}</text>
                </g>
              </g>
            })}

            {/* Corporate action markers (D / ×) anchored at exact date X along bottom micro-track */}
            {layout.corpMarkers.map((m, idx) => {
              const isSelected = active && index === m.index
              const stroke = m.kind === 'D' ? 'var(--chart-div)' : 'var(--chart-split)'
              const bg = m.kind === 'D' ? 'var(--chart-div-bg)' : 'var(--chart-split-bg)'
              return <g key={'cm' + m.index + ':' + idx} transform={`translate(${m.x}, ${m.y})`}>
                <circle r="6.5" fill="var(--surface)" />
                <circle r="6.5" fill={bg} stroke={stroke} strokeWidth={isSelected ? '1.6' : '1'} />
                <text textAnchor="middle" y={m.kind === '×' ? '3.3' : '3'} fontSize={m.kind === '×' ? '9.5' : '8.5'} fontWeight="700" fill={stroke}>{m.kind}</text>
              </g>
            })}

            {/* PnL sub-pane inline header (like Longbridge VOL indicator bar) */}
            <text x={layout.plotLeft} y={layout.priceH + 14} fontSize={compact ? '9.5' : '10.5'} fill="var(--secondary)" clipPath={`url(#${id}plot)`}>
              <tspan fontWeight="600">累计净盈亏</tspan>
              {layout.pnlBounds ? <>
                <tspan fill="var(--muted)">{'  最高 '}</tspan>
                <tspan fill={sign(layout.pnlBounds.rawHigh.toFixed()) > 0 ? 'var(--gain)' : sign(layout.pnlBounds.rawHigh.toFixed()) < 0 ? 'var(--loss)' : 'var(--secondary)'}>
                  {compact ? formatAxisPnl(layout.pnlBounds.rawHigh) : money(layout.pnlBounds.rawHigh.toFixed(), false, 'CNY', true)}
                </tspan>
                <tspan fill="var(--muted)">{'  最低 '}</tspan>
                <tspan fill={sign(layout.pnlBounds.rawLow.toFixed()) > 0 ? 'var(--gain)' : sign(layout.pnlBounds.rawLow.toFixed()) < 0 ? 'var(--loss)' : 'var(--secondary)'}>
                  {compact ? formatAxisPnl(layout.pnlBounds.rawLow) : money(layout.pnlBounds.rawLow.toFixed(), false, 'CNY', true)}
                </tspan>
              </> : <tspan fill="var(--muted)">{'  待汇率或估值'}</tspan>}
            </text>

            {/* PnL sub-pane gridlines & right Y-axis ticks */}
            {layout.pnlTicks.map((t, idx) => <g key={'nt' + idx}>
              <line
                x1={0} y1={t.y} x2={layout.axisX} y2={t.y}
                stroke={t.isZero ? 'var(--muted)' : 'var(--border)'}
                strokeWidth="1"
                strokeDasharray={t.isZero ? '3 3' : '2 3'}
                strokeOpacity={t.isZero ? '0.85' : '0.65'}
              />
              <text x={layout.W - 6} y={t.y + 3.5} textAnchor="end" fontSize="10" fill={t.isZero ? 'var(--secondary)' : 'var(--muted)'} clipPath={`url(#${id}axis)`}>
                {t.label}
              </text>
            </g>)}

            {/* PnL clipped gain/loss fills and strokes */}
            {layout.hasPnl && (['gain', 'loss'] as const).map(side => (
              <g key={side} clipPath={`url(#${id}${side})`}>
                {layout.pnlCurve.areaPath && <path d={layout.pnlCurve.areaPath} fill={`var(--${side})`} fillOpacity="0.14" />}
                {layout.pnlCurve.linePath && <path d={layout.pnlCurve.linePath} fill="none" stroke={`var(--${side})`} strokeWidth="1.4" strokeLinejoin="round" />}
                {layout.pnlCurve.singleDots.map(d => <circle key={'nd' + side + d.i} cx={d.x} cy={d.y} r="2" fill={`var(--${side})`} />)}
              </g>
            ))}

            {/* Zero baseline above PnL fills */}
            <line x1={0} y1={layout.baseline} x2={layout.axisX} y2={layout.baseline} stroke="var(--muted)" strokeWidth="1" strokeDasharray="3 3" strokeOpacity="0.7" />

            {/* Shared X-axis date ticks */}
            {layout.xTickIndices.map((idx, pos) => {
              const anchor = pos === 0 ? 'start' : pos === layout.xTickIndices.length - 1 ? 'end' : 'middle'
              return <text key={'xt' + idx} x={layout.xs[idx]} y={layout.priceH + layout.pnlH + 14} textAnchor={anchor} fontSize="10.5" fill="var(--muted)">
                {points[idx].date}
              </text>
            })}

            {/* Synchronized crosshair across both panes + axis value pills */}
            {active && <>
              <line x1={activeX} y1={0} x2={activeX} y2={layout.priceH + layout.pnlH} stroke="var(--secondary)" strokeWidth="1" strokeDasharray="3 3" strokeOpacity="0.75" />
              {activePriceY != null && <>
                <line x1={0} y1={activePriceY} x2={layout.axisX} y2={activePriceY} stroke="var(--secondary)" strokeWidth="1" strokeDasharray="3 3" strokeOpacity="0.55" />
                <circle cx={activeX} cy={activePriceY} r="3.5" fill="var(--soft-ink)" stroke="var(--surface)" strokeWidth="1.5" />
                <g clipPath={`url(#${id}axis)`}>
                  <g transform={`translate(${layout.axisX + 2}, ${Math.max(1, Math.min(layout.priceH - 18, activePriceY - 8.5))})`}>
                    <rect width={layout.axisW - 4} height="17" rx="3" fill="var(--ink)" />
                    <text x={layout.axisW - 8} y="12" textAnchor="end" fontSize="10" fontWeight="600" fill="var(--surface)">
                      {quote(p.price)}
                    </text>
                  </g>
                </g>
              </>}
              {activeCostY != null && <circle cx={activeX} cy={activeCostY} r="3" fill="var(--warn)" stroke="var(--surface)" strokeWidth="1.4" />}
              {activePnlY != null && <>
                <line x1={0} y1={activePnlY} x2={layout.axisX} y2={activePnlY} stroke="var(--secondary)" strokeWidth="1" strokeDasharray="3 3" strokeOpacity="0.45" />
                <circle cx={activeX} cy={activePnlY} r="3.5" fill={activePnlColor} stroke="var(--surface)" strokeWidth="1.5" />
                {p.pnl_cny != null && <g clipPath={`url(#${id}axis)`}>
                  <g transform={`translate(${layout.axisX + 2}, ${Math.max(layout.priceH + 2, Math.min(layout.priceH + layout.pnlH - 18, activePnlY - 8.5))})`}>
                    <rect width={layout.axisW - 4} height="17" rx="3" fill={activePnlPillBg} />
                    <text x={layout.axisW - 8} y="12" textAnchor="end" fontSize="10" fontWeight="600" fill={activePnlPillFg}>
                      {formatAxisPnl(new Exact(p.pnl_cny))}
                    </text>
                  </g>
                </g>}
              </>}
              {/* Active X-axis date pill */}
              <g transform={`translate(${datePillX - datePillW / 2}, ${layout.priceH + layout.pnlH + 2})`}>
                <rect width={datePillW} height="17" rx="3" fill="var(--ink)" />
                <text x={datePillW / 2} y="12" textAnchor="middle" fontSize="10" fontWeight="600" fill="var(--surface)">
                  {p.date}
                </text>
              </g>
            </>}
          </svg>
        </div>

        <div className="pc-legend">
          <span><i className="pc-badge-sample buy">B</i>买入 / 期初 / 再投 / 转入</span>
          <span><i className="pc-badge-sample sell">S</i>卖出 / 转出</span>
          <span><i className="pc-badge-sample div">D</i>分红</span>
          <span><i className="pc-badge-sample split">×</i>拆股</span>
        </div>
      </>}

    {!!p.events.length && <div className="pc-events">
      {p.events.map(e => {
        const badge = eventBadgeKind(e.kind)
        const cls = badge === 'B' ? 'buy' : badge === 'S' ? 'sell' : badge === 'D' ? 'div' : 'split'
        return <div className="pc-event-chip" key={e.trade_id}>
          <i className={'pc-badge-sample ' + cls}>{badge}</i>
          <span>
            {chart.accounts.length > 1 && <small>{e.account_name} · </small>}
            <strong>{labels[e.kind]}</strong>
            {e.quantity != null && ' ' + numberText(e.quantity, false) + (stock ? ' 股' : ' 份')}
            {e.price != null && ' @ ' + quote(e.price)}
            {e.amount != null && ' ' + money(e.amount, false, currency)}
            {e.ratio != null && ' ' + numberText(e.ratio, false) + '×'}
            {!!sign(e.fee) && ' · 费用 ' + money(e.fee, false, currency)}
          </span>
        </div>
      })}
    </div>}
  </>
}
