import { AnimatePresence, motion } from 'motion/react'
import { useState } from 'react'
import type { Client, AssetKind } from './api'
import { assetLabels, Exact, numberText } from './format'
import { useResource } from './pages'
import { AppIcon } from './icons'
import { EASE_EXIT, EASE_QUINT, Segmented } from './motion-primitives'

type Value = string | null
type Period = { date: string; gain: Value; dividend: Value; fx: Value; stale?: boolean }
type Day = Period & { assets: Value; pnl: Value }
type Report = {
  days: Day[]; months: Period[]; years: Period[]
  allocation: Record<string, { value: Value; weight: Value }>
  twr: Value; xirr: Value; benchmark: Value; excess: Value; drawdown: Value
  dividend_total: Value; fx_total: Value
}
const percent = (v: Value) => v == null ? '—' : new Exact(v).times(100).toFixed(2) + '%'
const amount = (v: Value) => numberText(v, false, 2)

function Curve({ days, field, title }: { days: Day[]; field: 'assets' | 'pnl'; title: string }) {
  const [cursor, setCursor] = useState<number>()
  const selected = days[cursor ?? days.length - 1] ?? days.at(-1)!
  const values = days.map(d => d[field] == null ? null : new Exact(d[field]))
  const valid = values.filter(v => v != null)
  if (!valid.length) return <p>{title} · 待估值</p>
  const low = valid.reduce((a,b) => a.lt(b) ? a : b)
  const high = valid.reduce((a,b) => a.gt(b) ? a : b)
  const points = values.map((v,i) => v == null ? null : [
    values.length === 1 ? 250 : i * 500 / (values.length - 1),
    low.eq(high) ? 64 : high.minus(v).div(high.minus(low)).times(116).toNumber() + 6
  ])
  return <div>
    <div className="split"><b>{title}</b><strong>¥ {amount(selected[field])}</strong></div>
    <small>{selected.date} {selected.stale && '· 沿用前值'}</small>
    <svg viewBox="-5 0 510 130" role="img" aria-label={title} onPointerLeave={() => setCursor(undefined)}
      onPointerMove={e => {
        const rect = e.currentTarget.getBoundingClientRect()
        setCursor(Math.round(Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width)) * (days.length-1)))
      }}>
      {[6,64,122].map(y => <path key={y} d={`M0 ${y}h500`} stroke="currentColor" opacity=".12"/>)}
      <path fill="none" stroke="currentColor" strokeWidth="2.5" d={points.map((p,i) =>
        p ? (points[i-1] ? 'L' : 'M') + p.join(' ') : '').join(' ')}/>
      {points.map((p,i) => p && (cursor === i || (!points[i-1] && !points[i+1])) &&
        <circle key={i} cx={p[0]} cy={p[1]} r="4" fill="currentColor"/>)}
    </svg>
    <div className="split"><small>{days[0].date} — {days.at(-1)!.date}</small>
      <small>{amount(low.toString())} 至 {amount(high.toString())}</small></div>
  </div>
}

export function Performance({ client, path, version }: { client: Client; path: string; version: number }) {
  const [open, setOpen] = useState(false)
  const [target, setTarget] = useState('3')
  const [period, setPeriod] = useState<'days'|'months'|'years'>('months')
  const [page, setPage] = useState(0)
  const {data:r, error} = useResource<Report>(client, open && path ? path+'/analysis?benchmark='+target : null, version)
  const rows = r?.[period].slice().reverse() ?? []
  return <section className="panel performance">
    <button type="button" className="collapsible-btn" aria-expanded={open} onClick={() => setOpen(!open)}>
      <AppIcon name="chevronDown" tier="xs" size={15} className={'chevron' + (open ? ' open' : '')} />
      <span>{open ? '收起' : '展开'}收益分析</span>
    </button>
    <AnimatePresence initial={false}>
      {open && (
        <motion.div
          key="perf-body"
          initial={{ height: 0, opacity: 0 }}
          animate={{ height: 'auto', opacity: 1, transition: { duration: 0.24, ease: EASE_QUINT } }}
          exit={{ height: 0, opacity: 0, transition: { duration: 0.16, ease: EASE_EXIT } }}
          style={{ overflow: 'hidden' }}
        >
          <div style={{ display: 'grid', gap: 12, paddingTop: 6 }}>
            {!r ? <p>{error ?? '正在计算…'}</p> : !rows.length ? <p>暂无历史记录</p> : <>
              <div className="trends"><Curve days={r.days} field="assets" title="含现金总资产"/>
                <Curve days={r.days} field="pnl" title="累计净盈亏"/></div>
              <div className="actions"><label>年化基准 <select value={target} onChange={e=>setTarget(e.target.value)}>
                {[0,3,5,8,10].map(n=><option key={n} value={n}>{n}%</option>)}</select></label>
                <span>同期 {percent(r.benchmark)}</span><span>超额 {percent(r.excess)}</span></div>
              <div className="actions"><b>TWR {percent(r.twr)}</b><b>XIRR {percent(r.xirr)}</b>
                <b>最大回撤 {percent(r.drawdown)}</b><span>累计净分红 ¥{amount(r.dividend_total)}</span>
                <span>累计持仓汇兑 ¥{amount(r.fx_total)}</span></div>
              <p>收益率按总资产扣除外部资金流计算，含现金汇兑。净盈亏沿用总览口径。缺值或无法计算时显示 —。</p>
              <h3>当前资产配置 · 人民币</h3>
              {Object.entries(r.allocation).map(([k,a]) => <div key={k} className="split">
                <span>{k === 'cash' ? '现金' : assetLabels[k as AssetKind]}</span>
                <span>{amount(a.value)}　{percent(a.weight)}</span></div>)}
              <div className="actions">
                <Segmented
                  value={period}
                  onChange={k => { setPeriod(k); setPage(0) }}
                  options={[
                    { value: 'days', label: '按日' },
                    { value: 'months', label: '按月' },
                    { value: 'years', label: '按年' },
                  ]}
                />
              </div>
              <div style={{overflowX:'auto'}}><table><thead><tr><th>期间</th><th>净收益</th><th>持仓汇兑</th><th>净分红</th></tr></thead>
                <tbody>{rows.slice(page*10,page*10+10).map(d=><tr key={d.date}><td>{d.date}{d.stale && ' · 沿用前值'}</td>
                  <td>{amount(d.gain)}</td><td>{amount(d.fx)}</td><td>{amount(d.dividend)}</td></tr>)}</tbody></table></div>
              {page>0 && <button onClick={()=>setPage(page-1)}>更新</button>}
              {rows.length>(page+1)*10 && <button onClick={()=>setPage(page+1)}>更早</button>}
            </>}
          </div>
        </motion.div>
      )}
    </AnimatePresence>
  </section>
}
