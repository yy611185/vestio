import { ProductChart } from './product-chart'
import { CustomSelect } from './select'
import { AnimatePresence, motion } from 'motion/react'
import { valuationAlerts } from './valuation'
import { useState, type ReactNode } from 'react'
import { ledgerPath, query } from './api'
import { useTrades } from './use-trades'
import type { AccountPosition, Amount, AssetKind, Client, Portfolio, Position, Quote, Trade } from './api'
import { assetLabels, costLabels, Exact, localTimestamp, money, numberText, sessionLabels, sign, sourceLabel, statusLabels, tradeLabels } from './format'
import { AppIcon } from './icons'
import { Banner, Collapsible, EASE_EXIT, SpinIcon, TRANSITION_ENTER, TRANSITION_SWITCH } from './motion-primitives'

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
export const tags: Record<AssetKind, string> = { us_stock: '美股', hk_stock: '港股', qdii: 'QDII', fund: '公募', money: '货基' }
const monogramText: Record<AssetKind, string> = { us_stock: 'US', hk_stock: 'HK', qdii: 'QD', fund: '公', money: '¥' }
export function AssetTag({ kind }: { kind: AssetKind }) {
  return <span className={'asset-tag ' + kind} title={assetLabels[kind]}>{tags[kind]}</span>
}
export function AssetMonogram({ kind, size = 'md' }: { kind: AssetKind; size?: 'md' | 'sm' }) {
  return <span className={'monogram ' + kind + (size === 'sm' ? ' sm' : '')} title={assetLabels[kind]} aria-hidden="true">{monogramText[kind]}</span>
}
export const priceDigits = (kind: AssetKind) => kind === 'hk_stock' ? 3 : kind === 'fund' || kind === 'qdii' ? 4 : 2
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
          <div className="asset-id">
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
            <div className="table-wrap"><table><thead><tr><th>业务日 / 类型</th><th className="num">剩余份额</th><th className="num">原币单位成本</th><th className="num">原币成本</th><th className="num">业务日汇率</th><th className="num">人民币成本</th></tr></thead>
              <tbody>{a.lots.map((lot, index) => <tr key={index}><td>{lot.date} · {(p.kind === 'us_stock' || p.kind === 'hk_stock') ? tradeLabels[lot.kind] : '加权平均成本'}</td>
                <td className="num">{numberText(lot.quantity, hidden)}</td><td className="num">{money(lot.unit_cost, hidden, p.currency, false, 4)}</td>
                <td className="num">{money(lot.cost, hidden, p.currency)}</td><td className="num">{numberText(lot.fx_rate, hidden, 4)}</td><td className="num">{money(lot.cost_cny, hidden)}</td></tr>)}</tbody>
            </table></div>
          </Collapsible>
        )}
        {!!a.reinvestments.length && (
          <Collapsible defaultOpen title="分红再投记录">
            <div className="table-wrap"><table>
              <thead><tr><th>业务日期</th><th className="num">净分红再投金额</th><th className="num">新增份额</th></tr></thead>
              <tbody>{a.reinvestments.map(r => <tr key={r.trade_id}><td>{r.date}</td><td className="num">{money(r.amount, hidden, p.currency)}</td>
                <td className="num">{numberText(r.quantity, hidden)}</td></tr>)}</tbody>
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
