import { ProductChart } from './product-chart'
import { CustomSelect } from './select'
import { AnimatePresence, motion } from 'motion/react'
import { valuationAlerts } from './valuation'
import { useEffect, useState, type ReactNode } from 'react'
import { query } from './api'
import { useTrades } from './use-trades'
import type { AccountPosition, Amount, AssetKind, Client, Portfolio, Position, Quote, Trade } from './api'
import { assetLabels, costLabels, Exact, localTimestamp, money, numberText, sessionLabels, sign, sourceLabel, statusLabels, tradeLabels } from './format'
import { AppIcon } from './icons'
import './insights.css'
import './product-detail.css'
import { Banner, Collapsible, EASE_EXIT, Segmented, SpinIcon, TRANSITION_ENTER, TRANSITION_SWITCH } from './motion-primitives'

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
function readDismissedAlerts(storage: Storage): string[] {
  try {
    const raw = JSON.parse(storage.getItem(DISMISSED_ALERTS_KEY) ?? '[]')
    if (!Array.isArray(raw)) return []
    // Legacy session keys appended quote reasons and dates after the product ID.
    return raw.filter((item): item is string => typeof item === 'string')
      .map(item => item.split('|', 2).join('|'))
      .filter(key => /^\d+:(?:\d+|family)\|\d+$/.test(key))
  } catch {
    return []
  }
}

export function useAlerts(report: Portfolio | undefined, scope: string) {
  const [dismissed, setDismissed] = useState(() => new Set([
    ...readDismissedAlerts(localStorage), ...readDismissedAlerts(sessionStorage),
  ]))
  const [saveFailed, setSaveFailed] = useState(false)
  function save(keys: Set<string>) {
    setDismissed(keys)
    try {
      localStorage.setItem(DISMISSED_ALERTS_KEY, JSON.stringify([...keys]))
      sessionStorage.removeItem(DISMISSED_ALERTS_KEY)
      setSaveFailed(false)
    } catch {
      setSaveFailed(true)
    }
  }
  useEffect(() => {
    if (sessionStorage.getItem(DISMISSED_ALERTS_KEY)) save(dismissed)
    function sync(event: StorageEvent) {
      if (event.key === DISMISSED_ALERTS_KEY || event.key === null) {
        setDismissed(new Set(readDismissedAlerts(localStorage)))
      }
    }
    window.addEventListener('storage', sync)
    return () => window.removeEventListener('storage', sync)
  }, [])

  const { visible, ignored } = valuationAlerts(report?.positions ?? [], scope, dismissed, report?.closed_positions)
  function update(keys: string[], ignore: boolean) {
    const next = saveFailed ? new Set(dismissed) : new Set(readDismissedAlerts(localStorage))
    for (const key of keys) {
      if (ignore) next.add(key)
      else next.delete(key)
    }
    save(next)
  }
  return {
    visible, ignored, saveFailed,
    dismiss: (keys: string[]) => update(keys, true),
    restore: (key: string) => update([key], false),
    restoreAll: () => update(ignored.map(item => item.key), false),
  }
}

export function AlertCenter({ alerts, open, onValuate, valuing }: {
  alerts: ReturnType<typeof useAlerts>; open: (id: number) => void; onValuate?: () => void; valuing?: boolean
}) {
  const { visible, ignored, dismiss, restore, restoreAll, saveFailed } = alerts
  const [showIgnored, setShowIgnored] = useState(false)
  const pending = visible.filter(item => item.pending).length
  const items = showIgnored ? ignored : visible
  return <section className="alert-center">
    <Segmented tabs ariaLabel="提醒分类" value={showIgnored} onChange={setShowIgnored} options={[
      { value: false, label: `待处理（${visible.length}）` },
      { value: true, label: `已忽略（${ignored.length}）` },
    ]} />
    {saveFailed && <p role="alert" className="error">无法保存到此浏览器，刷新后设置可能丢失。</p>}
    {showIgnored && !!ignored.length && <div className="split">
      <small>手动恢复前，这些标的不会再提醒。</small>
      <button type="button" onClick={() => { restoreAll(); setShowIgnored(false) }}>恢复已忽略</button>
    </div>}
    {!showIgnored && !!visible.length && <>
      <p>待估值 {pending} · 沿用历史有效值 {visible.length - pending}</p>
      <div className="actions">
        {onValuate && <button type="button" className="primary icon-btn" disabled={valuing} onClick={onValuate}>
          <SpinIcon spinning={Boolean(valuing)} tier="sm" />
          <span>{valuing ? '估值中…' : '立即刷新估值'}</span>
        </button>}
        <button type="button" onClick={() => dismiss(visible.map(item => item.key))}>全部忽略</button>
      </div>
    </>}
    <AnimatePresence initial={false}>
      {!items.length && (
        <motion.p
          key="alerts-empty"
          className="muted"
          initial={{ opacity: 0, y: -3 }}
          animate={{ opacity: 1, y: 0, transition: TRANSITION_SWITCH }}
          exit={{ opacity: 0, transition: { duration: 0.1, ease: EASE_EXIT } }}
        >
          {showIgnored ? '暂无已忽略的提醒' : ignored.length ? '暂无待处理提醒，可在「已忽略」中查看或恢复。' : '当前持仓估值状态正常，暂无待处理提醒'}
        </motion.p>
      )}
    </AnimatePresence>
    <AnimatePresence key={String(showIgnored)} initial={false}>
      {items.map(({ position: p, key, reasons, held }) => {
        const code = p?.code ?? '#' + key.split('|')[1]
        return <motion.article
          key={key}
          layout="position"
          className="subpanel"
          initial={{ opacity: 0, y: -4 }}
          animate={{ opacity: 1, y: 0, transition: TRANSITION_ENTER }}
          exit={{ opacity: 0, x: 10, height: 0, paddingTop: 0, paddingBottom: 0, overflow: 'hidden', transition: { duration: 0.14, ease: EASE_EXIT } }}
        >
          <div className="split">
            <h3>{p ? <><AssetTag kind={p.kind} /> {code} {p.name}</> : '标的 ' + code}</h3>
            {showIgnored ?
              <button type="button" aria-label={'恢复 ' + code + ' 估值提示'} onClick={() => restore(key)}>恢复</button> :
              <button type="button" className="icon-btn" aria-label={'忽略 ' + code + ' 估值提示'} onClick={() => dismiss([key])}>
                <AppIcon name="close" tier="sm" />
              </button>}
          </div>
          {Array.from(reasons, ([id, { label, quote }]) => <p key={id}>{label} <Status quote={quote} /></p>)}
          {!reasons.size && <p>{held ? '当前估值状态正常' : '当前未持有'}</p>}
          {p && <button type="button" onClick={() => open(p.product_id)}>查看溯源</button>}
        </motion.article>
      })}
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

function LotStrip({ account, currency }: { account: AccountPosition; currency: string }) {
  const total = account.lots.reduce((sum, lot) => sum.plus(lot.quantity), new Exact(0))
  if (!total.gt(0)) return null
  return <ol className="lot-strip" aria-label="剩余批次份额占比">
    {account.lots.map((lot, i) => {
      const value = numberText(lot.quantity, false)
      const cost = money(lot.unit_cost, false, currency, false, 4)
      return <li key={i} title={lot.date + ' · ' + value + ' · ' + cost}
        style={{ flexGrow: new Exact(lot.quantity).div(total).toNumber() }}>
        <b>{value}</b><small>{cost} · {lot.date}</small>
      </li>
    })}
  </ol>
}

export function Detail({ scopePath, client, version, positions, closedPositions, selected, selectedAccount, select, hidden, record, ledgerNames, showLedger }: {
  scopePath: string; client: Client; version: number; positions: Position[]; closedPositions: Position[]; selected: number | null; selectedAccount?: number; select: (id: number, account?: number) => void; hidden: boolean
  record?: (id: number, accountId?: number) => void; ledgerNames?: Record<number, string>; showLedger?: boolean
}) {
  const [original, setOriginal] = useState(false)
  const all = [...positions, ...closedPositions]
  const p = selected == null ? all[0] : all.find(row => row.product_id === selected)
  if (!p && selected != null) return <div className="panel empty" role="alert">所选标的已不在此账本中，请返回核对流水。
    <button type="button" onClick={() => select(selected, selectedAccount)}>刷新</button></div>
  if (!p) return <div className="panel empty">录入交易后可在这里核对标的与估值溯源</div>
  const closed = closedPositions.find(row => row.product_id === p.product_id)
  const accounts = closed && closed !== p ? [...p.accounts, ...closed.accounts] : p.accounts
  const missingAccount = selectedAccount != null && !accounts.some(a => a.account_id === selectedAccount)
  const ledgerTag = (id: number) => showLedger ? ' · ' + (ledgerNames?.[id] ?? '账本') : ''
  const native = original && p.currency !== 'CNY'
  const currency = native ? p.currency : 'CNY'
  const marketValue = (row: Position | AccountPosition, displayCurrency = currency) => {
    const value = displayCurrency === 'CNY' ? row.market_value_cny : row.market_value
    return value == null ? '待估值' : money(value, hidden, displayCurrency)
  }
  const balanceItems = (row: Position | AccountPosition): [string, ReactNode][] => [
    ['当前市值', marketValue(row)],
    ['持仓成本', money(native ? row.cost : row.cost_cny, hidden, currency)],
    ['未实现盈亏', <Pnl value={native ? row.unrealized : row.unrealized_cny} hidden={hidden} currency={currency} />],
    ['已实现盈亏', <Pnl value={native ? row.realized : row.realized_cny} hidden={hidden} currency={currency} />],
    ['累计净分红', money(native ? row.dividends : row.dividends_cny, hidden, currency)],
    ['总盈亏', <Pnl value={native ? row.total_pnl : row.total_pnl_cny} hidden={hidden} currency={currency} />],
  ]
  const isMoney = p.kind === 'money'
  const quote = p.accounts[0]?.valuation
  const commonPrice = quote && p.accounts.every(a => a.valuation.value === quote.value && a.valuation.business_date === quote.business_date)
  const stock = p.kind === 'us_stock' || p.kind === 'hk_stock'
  const showQuantity = p !== closed && !isMoney && p.quantity != null
  const quantity = numberText(p.quantity, hidden) + (stock ? ' 股' : ' 份')
  const pendingValue = (native ? p.market_value : p.market_value_cny) == null
  const alternateCurrency = native ? 'CNY' : p.currency
  const closedOnly = closedPositions.filter(row => !positions.some(a => a.product_id === row.product_id))
  return <>
    {positions.length + closedOnly.length > 1 && <div className="actions detail-switch"><CustomSelect label="当前标的" value={String(p.product_id)} onChange={id => select(Number(id))}
      options={[...positions, ...closedOnly].map(row => ({
        value: String(row.product_id), label: row.name + ' · ' + row.code,
        badge: closedOnly.includes(row) ? '已清仓' : '当前持仓',
      }))} /></div>}
    <motion.div
      key={p.product_id}
      initial={{ opacity: 0, y: 5 }}
      animate={{ opacity: 1, y: 0 }}
      transition={TRANSITION_SWITCH}
      className="product-detail"
    >
      <div className="insight-grid">
        <section className="panel insight-card product-summary">
          <div className="split product-heading">
            <div className="asset-id">
              <AssetMonogram kind={p.kind} />
              <div>
                <h2>{p.name} {closed && <span className="badge">{p === closed ? '已清仓' : '部分账户已清仓'}</span>}</h2>
                <p className="muted">{p.market} · {p.code} · {assetLabels[p.kind]}</p>
              </div>
            </div>
            {missingAccount && <span role="alert">所选账户已无此标的记录，请返回核对流水。</span>}
            {record && !missingAccount && <button className="primary icon-btn" onClick={() => record(p.product_id, selectedAccount ?? (p.accounts.length === 1 ? p.accounts[0].account_id : undefined))}>
              {p.kind === 'money' ? '更新余额' : <><AppIcon name="plus" tier="sm" strokeWidth={2.1} /><span>记一笔</span></>}</button>}
          </div>
          <div className="product-value">
            <div className="split">
              <span>{p === closed ? '清仓总盈亏 · ' + currency : pendingValue && showQuantity ? '持仓份额' : '合并市值 · ' + currency}</span>
              <span>{costLabels[p.kind]}</span>
            </div>
            <div className="insight-amount">
              {p === closed ? <Pnl value={native ? p.total_pnl : p.total_pnl_cny} hidden={hidden} currency={currency} /> :
                pendingValue && showQuantity ? quantity : marketValue(p)}
            </div>
            <div className="insight-facts">
              {showQuantity && !pendingValue && <span>持仓 {quantity}</span>}
              {p !== closed && p.currency !== 'CNY' && <span>{native ? '人民币' : '原币'}市值 {marketValue(p, alternateCurrency)}</span>}
              {p !== closed && (isMoney ?
                <span>累计收益 <Pnl value={p.total_pnl_cny} hidden={hidden} /></span> :
                commonPrice ? <span>{stock ? '原币价格' : '单位净值'} {money(quote.value, hidden, p.currency, false, priceDigits(p.kind))} {quote.business_date} <Status quote={quote} /></span>
                  : <span>按账户估值</span>)}
            </div>
          </div>
          {p.kind !== 'money' && (hidden ? (
            <p className="muted">隐私模式已隐藏标的走势图，关闭隐藏金额后可查看完整曲线。</p>
          ) : (
            <ProductChart key={scopePath + ':' + p.product_id}
              client={client} version={version} path={scopePath + '/products/' + p.product_id + '/chart'}
              digits={priceDigits(p.kind)} ledgerNames={showLedger ? ledgerNames : undefined} />
          ))}
        </section>
        <section className="panel insight-card position-sum">
          <div className="split">
            <h2>{p === closed ? '已清仓账户' : '持仓合计'}</h2>
            {p.currency !== 'CNY' && <Segmented ariaLabel="持仓金额币种" value={native} onChange={setOriginal}
              options={[{ value: false, label: '人民币' }, { value: true, label: p.currency }]} />}
          </div>
          {closed && p !== closed && <h3>持仓账户</h3>}
          <Metrics items={balanceItems(p)} />
          {closed && p !== closed && <><h3>已清仓账户</h3><Metrics items={balanceItems(closed)} /></>}
        </section>
      </div>
      <h2 className="insight-heading"><AppIcon name="landmark" />跨账户核对 <small>{currency}</small></h2>
      <div className="account-breakdown">
        {accounts.map(a => <section className="panel insight-card position-account" key={a.account_id}>
          <div className="split"><h3>{a.platform} · {a.account_name}{ledgerTag(a.ledger_id)} {closed?.accounts.includes(a) && <span className="badge">已清仓</span>}</h3>
            {record && <button type="button" className="link" aria-label={a.account_name + (isMoney ? '更新余额' : '记一笔')}
              onClick={() => record(p.product_id, a.account_id)}>{isMoney ? '更新余额' : '记一笔'}</button>}</div>
          {!!a.transfer_count && <small>转仓 {a.transfer_count} 笔 · 最近 {a.last_transfer_date}</small>}
          <div className="split account-market">
            <div>
              <small>当前市值 · {currency}</small>
              <div className="account-value">{marketValue(a)}</div>
              {p.currency !== 'CNY' && <small>{native ? '人民币' : '原币'}市值 {marketValue(a, alternateCurrency)}</small>}
            </div>
            <small>{a.snapshot_ready ? '今日快照已保存' : '今日快照待保存'}</small>
          </div>
          <Metrics items={[...(p.kind === 'money' ?
            [['累计货基收益', money(a.money_income, hidden)] as [string, ReactNode]] :
            [['持仓份额', numberText(a.quantity, hidden)], ['原币均价', money(a.average_cost, hidden, p.currency, false, 4)]] as [string, ReactNode][]),
            ...balanceItems(a).slice(1)]} />
          {!!a.lots.length && (
            <Collapsible defaultOpen title={stock ? 'FIFO 剩余成本批次 · ' + a.lots.length : '加权平均成本池'}>
              {!hidden && <LotStrip account={a} currency={p.currency} />}
              <div className="table-wrap" role="region" aria-label="成本批次明细" tabIndex={0}><table><thead><tr><th>业务日 / 类型</th><th className="num">剩余份额</th><th className="num">原币单位成本</th><th className="num">原币成本</th><th className="num">业务日汇率</th><th className="num">人民币成本</th></tr></thead>
                <tbody>{a.lots.map((lot, index) => <tr key={index}><td>{lot.date} · {(p.kind === 'us_stock' || p.kind === 'hk_stock') ? tradeLabels[lot.kind] : '加权平均成本'}</td>
                  <td className="num">{numberText(lot.quantity, hidden)}</td><td className="num">{money(lot.unit_cost, hidden, p.currency, false, 4)}</td>
                  <td className="num">{money(lot.cost, hidden, p.currency)}</td><td className="num">{numberText(lot.fx_rate, hidden, 4)}</td><td className="num">{money(lot.cost_cny, hidden)}</td></tr>)}</tbody>
              </table></div>
            </Collapsible>
          )}
          {!!a.reinvestments.length && (
            <Collapsible defaultOpen title="分红再投记录">
              <div className="table-wrap" role="region" aria-label="分红再投明细" tabIndex={0}><table>
                <thead><tr><th>业务日期</th><th className="num">净分红再投金额</th><th className="num">新增份额</th></tr></thead>
                <tbody>{a.reinvestments.map(r => <tr key={r.trade_id}><td>{r.date}</td><td className="num">{money(r.amount, hidden, p.currency)}</td>
                  <td className="num">{numberText(r.quantity, hidden)}</td></tr>)}</tbody>
              </table></div>
            </Collapsible>
          )}
          {!closed?.accounts.includes(a) && <div className="position-sources">
            <Provenance title={p.kind === 'money' ? '最近手工校对' : '估值溯源'} quote={a.valuation} hidden={hidden} moneyCurrency={p.currency} precision={priceDigits(p.kind)} />
            {p.currency === 'CNY' ? <section className="subpanel"><h3>人民币折算</h3><p>原币 CNY 无需折算</p></section> :
              <Provenance title={p.currency + '/CNY 折算参考汇率'} quote={a.fx} hidden={hidden} />}
            {a.public_yield && <Provenance title="公开万份收益" quote={a.public_yield} hidden={hidden} annualized />}
          </div>}
        </section>)}
      </div>
      <InvestmentHistory path={scopePath} key={p.product_id} position={{ ...p, accounts }} client={client} version={version} hidden={hidden} ledgerNames={ledgerNames} showLedger={showLedger} />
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

function InvestmentHistory({ path, position, client, version, hidden, ledgerNames, showLedger }: {
  path: string
  position: Position; client: Client; version: number; hidden: boolean; ledgerNames?: Record<number, string>; showLedger?: boolean
}) {
  const result = useTrades(client, path + '/trades' + query({ product_id: position.product_id }), version, 5)
  const accounts = new Map(position.accounts.map(a => [a.account_id, a]))
  const rows = result?.rows?.filter(t => t.product_id === position.product_id && accounts.has(t.account_id))
  return <section className="panel insight-card history" aria-label="投资历史">
    <div className="split"><h2 className="insight-heading"><AppIcon name="history" />投资历史</h2>{rows && <span className="muted">{result.count == null ? '已显示 ' + rows.length : '共 ' + result.count} 笔 · 最新在前</span>}</div>
    {result.error && !rows ? <Banner tone="error" role="alert">{result.error} <button onClick={result.loadMore}>重试</button></Banner> :
      !rows ? <p role="status">正在加载投资历史…</p> : !rows.length ? <p>暂无交易记录</p> :
      rows.map((t, idx) => {
        const a = accounts.get(t.account_id)!
        return <motion.article
          key={t.id}
          initial={idx >= 5 ? { opacity: 0, y: 4 } : false}
          animate={{ opacity: 1, y: 0 }}
          transition={TRANSITION_SWITCH}
        >
          <div>
            <span className={'badge kind-' + t.kind}>{tradeLabels[t.kind]}</span> <time>{t.date}</time> · {t.currency}
            <small>{a.platform} / {a.account_name}{showLedger ? ' · ' + (ledgerNames?.[a.ledger_id] ?? '账本') : ''}</small>
          </div>
          <Metrics items={tradeMetrics(t, hidden)} />
        </motion.article>
      })}
    {result.cursor && <>
      {result.error && <Banner tone="error" role="alert">{result.error}</Banner>}
      <button disabled={result.loading} onClick={result.loadMore}>
        {result.loading ? '加载中…' : result.error ? '重试加载' : '查看更多交易'}
      </button>
    </>}
  </section>
}
