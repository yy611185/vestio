import { CustomSelect, labelOptions } from './select'
import { AnimatePresence, motion, useReducedMotion, usePresenceData } from 'motion/react'
import { useState } from 'react'
import { type Account, type Client, type Ledger, type Product, type Quote, ledgerPath, query } from './api'
import { Exact, localTimestamp, money, newRequestId, normalizeDecimal, numberText, today, errorText, exactPattern } from './format'
import { Input, Form, field } from './forms'
import { AppIcon } from './icons'
import { useResource } from './resources'
import { Status } from './portfolio'
import { Banner, Collapsible, ConfirmDialog, ExpandSection, QuietSkeleton, TRANSITION_ENTER, TRANSITION_EXIT } from './motion-primitives'

type Props = { client: Client; accounts: Account[]; done: (s: string) => void; owner: boolean; version: number }
type Entry = { id: number; account_id: number; target_id?: number; product_id?: number; kind: string; currency: string;
  amount: string; received?: string; target_currency?: string; rate?: string; quantity?: string; date: string;
  recorded_at: string; origin: string; note: string }
type Check = Entry & {
  metric: string; actual: string; expected: string; difference: string; sources: (Quote & { label: string })[]
  original_ledger_id?: number | null; original_account_id?: number | null
  original_platform?: string | null; original_account_name?: string | null
}
type RemovalPreview = {
  token: string
  changes: { account_id: number; currency: string; old_start: string | null; new_start: string | null
    before: string; after: string; excluded_trades: number }[]
}
type Pocket = { account_id: number; currency: string; amount: string; amount_cny: string | null; start: string; fx: Quote }
type Report = { balances: Pocket[]; entries: Entry[]; checks: Check[]; totals: { cash_cny: string | null; cash_income_cny: string | null } }
const kinds: Record<string, string> = { opening:'期初现金', deposit:'入金', withdrawal:'出金', transfer:'账户转账', exchange:'换汇',
  stock_transfer:'股票转仓', interest:'现金利息', fee:'独立费用', tax:'独立税费' }
const auto: Record<string, string> = { buy:'买入扣款', sell:'卖出到账', dividend:'净分红' }
const metrics: Record<string, string> = { cash:'现金余额', quantity:'持仓份额', cost:'剩余成本', market_value:'持仓市值', dividends:'累计净分红', net_assets_cny:'账户总资产（人民币）' }
const currencies = ['CNY','USD','HKD']
const currencyOptions = currencies.map(value => ({ value, label: value }))
const accountLabel = (a: Account) => a.platform + ' · ' + a.name + (a.archived ? '（已归档）' : '')
const accountIdentity = (a: Account) => accountLabel(a) + ' #' + a.id
const ledgerIdentity = (l: Ledger) => l.name + ' #' + l.id
const accountOptions = (rows: Account[]) => rows.map(a => ({ value: String(a.id), label: accountIdentity(a) }))
const validDecimal = new RegExp('^' + exactPattern + '$')

function formatExchangeRate(fromCurrency: string, toCurrency: string | undefined, paidRaw: string, gotRaw: string | undefined, hidden: boolean) {
  if (!toCurrency || !gotRaw) return null
  if (hidden) return '****'
  const paid = new Exact(paidRaw)
  const got = new Exact(gotRaw)
  if (!paid.gt(0) || !got.gt(0)) return null
  return fromCurrency === 'CNY'
    ? `1 ${toCurrency} ≈ ${paid.div(got).toFixed(4)} CNY`
    : `1 ${fromCurrency} ≈ ${got.div(paid).toFixed(4)} ${toCurrency}`
}

export type PendingFundsEntry = {
  mode: 'funds' | 'checks'
  requestId: string
  body: Record<string, unknown>
  date: string
  label: string
  value: string
  currency: string
  isQuantity: boolean
  isStock: boolean
  inFlight: boolean
  error: string
}

type PendingControls = {
  pendingEntry?: PendingFundsEntry
  onSubmitPending: (entry: PendingFundsEntry) => Promise<void>
  onDiscardPending: () => void
}

function PendingNotice({ entry, hidden, retry, discard }: {
  entry: PendingFundsEntry; hidden: boolean; retry: () => void; discard: () => void
}) {
  const value = entry.isQuantity
    ? numberText(entry.value, hidden) + (hidden ? '' : entry.isStock ? ' 股' : ' 份')
    : money(entry.value, hidden, entry.currency)
  return <section className="subpanel pending-funds">
    {entry.inFlight ? <Banner tone="info" role="status">正在提交原请求，请稍候…</Banner>
      : <Banner tone="warn" role="alert">{entry.error}</Banner>}
    <small>待确认请求：{entry.date} · {entry.label} · {value}</small>
    {!entry.inFlight && <div className="actions">
      <button type="button" className="primary" onClick={retry}>重试原请求</button>
      <button type="button" onClick={discard}>已核对流水，放弃原请求</button>
    </div>}
  </section>
}

type DialogControls = {
  onDirty: (dirty: boolean) => void
  onBusy: (busy: boolean) => void
  onCancel: () => void
}

export function FundsForm(props: PendingControls & DialogControls & {
  accounts: Account[]; products: Product[]; hidden: boolean
}) {
  const { accounts, products, hidden, pendingEntry, onSubmitPending, onDiscardPending, onBusy, onDirty, onCancel } = props
  const [requestId, resetId] = useState(newRequestId)
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState('')
  const activeAccounts = accounts.filter(a => !a.archived)
  // Preserve the mounted form through a definitive rejection. Unknown outcomes must retry the frozen payload.
  if ((pendingEntry && !submitting) || !activeAccounts.length) return <>
    <div className="dialog-body">
      {pendingEntry ? <PendingNotice entry={pendingEntry} hidden={hidden} retry={async () => {
        onBusy(true)
        try { await onSubmitPending(pendingEntry) }
        catch (e) { setError(errorText(e)); resetId(newRequestId()) }
        finally { onBusy(false) }
      }} discard={() => { onDiscardPending(); resetId(newRequestId()); onDirty(false) }} />
        : <p className="muted">请先在「设置 → 账本与账户」中添加或恢复投资账户。</p>}
    </div>
    <footer className="dialog-footer"><button type="button" disabled={pendingEntry?.inFlight} onClick={onCancel}>关闭</button></footer>
  </>
  return <EntryForm accounts={activeAccounts} products={products} hidden={hidden} check={false} requestId={requestId}
    dialog={{ onBusy, onDirty, onCancel }} error={error} onSubmitEntry={async entry => {
      setError('')
      setSubmitting(true)
      try { await onSubmitPending(entry); onDirty(false) }
      finally { setSubmitting(false) }
    }} />
}

function EntryForm({ accounts, products, hidden: masked, check, requestId, onSubmitEntry, dialog, error }: {
  accounts: Account[]; products: Product[]; hidden: boolean; check: boolean; requestId: string
  onSubmitEntry: (entry: PendingFundsEntry) => Promise<void>
  dialog?: DialogControls; error?: string
}) {
  const hidden = Boolean(usePresenceData()) || masked
  const [kind, setKind] = useState(check ? 'cash' : dialog ? 'deposit' : 'opening')
  const [date, setDate] = useState(today)
  const [target, setTarget] = useState('')
  const [account, choose] = useState(String(accounts[0]?.id ?? ''))
  const effectiveAccount = accounts.some(a => String(a.id) === account) ? account : ''
  const [currency, setCurrency] = useState('CNY')
  const [targetCurrency, setTargetCurrency] = useState('USD')
  const [instrument, pick] = useState('')
  const [amountInput, setAmountInput] = useState('')
  const [receivedInput, setReceivedInput] = useState('')
  const custody = kind === 'stock_transfer'
  const needsProduct = custody || (check && !['cash', 'net_assets_cny'].includes(kind))
  const paired = custody || kind === 'transfer'
  const productOptions = products.filter(p => (custody ? p.kind.endsWith('_stock') : !(check && kind === 'quantity' && p.kind === 'money')))
  const product = productOptions.find(p => String(p.id) === instrument)
  const ccy = needsProduct ? product?.currency : kind === 'net_assets_cny' ? 'CNY' : currency
  const effectiveTargetCurrency = targetCurrency === currency ? currencies.find(c => c !== currency)! : targetCurrency
  const cleanPaid = normalizeDecimal(amountInput)
  const cleanReceived = normalizeDecimal(receivedInput)
  const exchangeRateText = kind === 'exchange' && validDecimal.test(cleanPaid) && validDecimal.test(cleanReceived)
    ? formatExchangeRate(currency, effectiveTargetCurrency, cleanPaid, cleanReceived, false) : null
  const dirty = () => dialog?.onDirty(true)
  const changed = (update: (value: string) => void) => (next: string) => { dirty(); update(next) }
  const amountField = (name: string, label: string, value: string, onChange: (v: string) => void) => <Input key={kind + name} name={name} label={label}
    type={hidden ? 'password' : 'text'} required inputMode="decimal" placeholder="支持粘贴含逗号数字"
    value={value} onChange={e => changed(onChange)(e.target.value)} />
  if (!accounts.length) return <p className="muted">请先在「设置 → 账本与账户」中添加或恢复投资账户。</p>
  const needsTwoAccounts = paired && accounts.length < 2
  const hint = check ? '差额为对账单数值减去系统日末数值。保存结果不会调整持仓。' : custody
    ? '转仓保留原批次和成本，不产生卖出收益。'
    : '现金从期初或第一笔资金流水当日开始统计，自动计入买卖净额和现金分红。费用和税费只记未计入交易的部分。'
  const source = accounts.find(a => String(a.id) === effectiveAccount)
  const destination = accounts.find(a => String(a.id) === target)
  return <Form label={check ? '计算差额并保存' : '保存流水'} onBusy={dialog?.onBusy} onCancel={dialog?.onCancel}
    footerHint={dialog ? '按业务日期记录，保存后可在财务查看' : undefined} onSave={async data => {
    if (needsTwoAccounts) throw new Error(`至少需要两个未归档的投资账户，才能执行${kinds[kind]}`)
    if (!effectiveAccount) throw new Error('请选择投资账户')
    const body: Record<string, unknown> = { date: field(data,'date'), account_id: Number(effectiveAccount), currency: ccy, note: field(data,'note') }
    body[check ? 'metric' : 'kind'] = kind
    if (needsProduct) body.product_id = Number(instrument)
    if (paired) body.target_id = Number(field(data,'target'))
    for (const k of ['actual','quantity','amount','received']) {
      if (data.has(k)) {
        const clean = normalizeDecimal(field(data, k))
        if (!validDecimal.test(clean)) throw new Error('请输入有效的十进制数字')
        body[k] = clean
      }
    }
    if (data.has('target_currency')) body.target_currency = field(data, 'target_currency')
    await onSubmitEntry({
      mode: check ? 'checks' : 'funds',
      requestId,
      body,
      date: String(body.date),
      label: check ? metrics[kind] : kinds[kind],
      value: String(body.actual ?? body.quantity ?? body.amount ?? ''),
      currency: ccy ?? 'CNY',
      isQuantity: custody || (check && kind === 'quantity'),
      isStock: custody || Boolean(product?.kind.endsWith('_stock')),
      inFlight: true,
      error: '',
    })
  }}>
    <div className={dialog ? 'trade-entry funds-entry' : 'inline-funds-entry'}>
      <div className={dialog ? 'trade-fields' : undefined}>
        {error && <Banner tone="error" role="alert">{error}</Banner>}
        <div className={dialog ? 'trade-numbers' : 'entry-grid'}>
          <CustomSelect label={check ? '核对项目' : '变动类型'} value={kind} options={labelOptions(check ? metrics : kinds)}
            onChange={changed(next => { setKind(next); pick(''); setTarget(''); setAmountInput(''); setReceivedInput('') })} />
          {!needsTwoAccounts && <>
            <Input label="业务日期" name="date" required type="date" value={date} onChange={e => changed(setDate)(e.target.value)} max={today()} min="1900-01-01" />
            <CustomSelect label={paired ? '转出账户' : '投资账户'} value={effectiveAccount} required onChange={changed(next => { choose(next); setTarget('') })} options={accountOptions(accounts)} />
            {paired && <CustomSelect key={effectiveAccount} label="转入账户" name="target" value={target} onChange={changed(setTarget)} required
              options={[{ value: '', label: '请选择账户' }, ...accountOptions(accounts.filter(a => String(a.id) !== effectiveAccount))]} />}
            {needsProduct ? <CustomSelect label="标的" value={instrument} onChange={changed(pick)} required
              options={[{ value: '', label: '请选择标的' }, ...productOptions
                .map(p => ({ value: String(p.id), label: p.code + ' · ' + p.name }))]} /> :
              kind !== 'net_assets_cny' && <CustomSelect label={kind === 'exchange' ? '付出币种' : '币种'} value={currency}
                onChange={changed(setCurrency)} options={currencyOptions} />}
            {amountField(check ? 'actual' : custody ? 'quantity' : 'amount', (check ? '对账单数值' : custody ? '转仓股数' : kind === 'exchange' ? '实际付出' : '金额') +
              (custody || kind === 'quantity' ? '' : ' ' + (ccy ?? '')), amountInput, setAmountInput)}
            {kind === 'exchange' && <><CustomSelect label="到账币种" name="target_currency" value={effectiveTargetCurrency}
              onChange={changed(setTargetCurrency)} options={currencyOptions.filter(o => o.value !== currency)} />
              {amountField('received','实际到账 ' + effectiveTargetCurrency, receivedInput, setReceivedInput)}</>}
            <Input label="备注（选填）" name="note" maxLength={500} placeholder="可选备注说明" type={hidden ? 'password' : 'text'} onChange={dirty} />
          </>}
        </div>
        <AnimatePresence initial={false}>
          {needsTwoAccounts && <Banner key="two-acc-warn" tone="warn">至少需要两个未归档的投资账户，才能执行{kinds[kind]}。你也可以切换上方的「变动类型」。</Banner>}
        </AnimatePresence>
        {!dialog && <ExpandSection key={String(hidden)} open={Boolean(exchangeRateText && !hidden)}>
          {exchangeRateText && !hidden && <p className="muted">折算汇率参考：{exchangeRateText}</p>}
        </ExpandSection>}
        {!dialog && <small>{hint}</small>}
      </div>
      {dialog && <aside className="trade-preview funds-preview" aria-label="录入预览" aria-live="polite">
        <h3><AppIcon name="funds" /> {kinds[kind]}</h3>
        <div><small>{custody ? '转仓股数' : kind === 'exchange' ? '实际付出' : '金额 · ' + currency}</small>
          <p className="tnum">{!validDecimal.test(cleanPaid) ? '—' : custody ? numberText(cleanPaid, hidden) + ' 股' : money(cleanPaid, hidden, currency)}</p></div>
        <dl>
          <div><dt>业务日期</dt><dd>{date || '—'}</dd></div>
          <div><dt>{paired ? '转出账户' : '投资账户'}</dt><dd>{source ? accountLabel(source) : '—'}</dd></div>
          {paired && <div><dt>转入账户</dt><dd>{destination ? accountLabel(destination) : '—'}</dd></div>}
          {custody && <div><dt>标的</dt><dd>{product ? product.code + ' · ' + product.name : '—'}</dd></div>}
          {kind === 'exchange' && <>
            <div><dt>实际到账</dt><dd>{validDecimal.test(cleanReceived) ? money(cleanReceived, hidden, effectiveTargetCurrency) : '—'}</dd></div>
            <div><dt>折算汇率参考</dt><dd>{hidden ? '****' : exchangeRateText || '—'}</dd></div>
          </>}
        </dl>
        <small>{hint}</small>
      </aside>}
    </div>
  </Form>
}

export function MoneyDesk(props: Props & PendingControls & {
  section: 'cash' | 'checks'
  path: string; products: Product[]; hidden: boolean; onRefresh?: () => void
  onRevoked?: (msg: string) => void
  ledgerNames?: Record<number, string>
}) {
  const reduced = useReducedMotion()
  const { client, path, accounts, owner, version, hidden, products, done, onRefresh, pendingEntry, onSubmitPending, onDiscardPending, onRevoked } = props
  const { data, error } = useResource<Report>(client, path ? path + '/funds' : null, version)
  const [mode, setMode] = useState<'none'|'funds'|'checks'>('none')
  const [draftIds, setDraftIds] = useState(() => ({ funds: newRequestId(), checks: newRequestId() }))
  const [notice, notify] = useState('')
  const [revoking, setRevoking] = useState<(Entry & { preview?: RemovalPreview }) | null>(null)
  const [busy, setBusy] = useState(false)
  const account = (id: number) => {
    const a = accounts.find(a => a.id === id)
    if (!a) return '账户 #' + id
    return path === '/family'
      ? (props.ledgerNames?.[a.ledger_id] ?? '账本 #' + a.ledger_id) + ' · ' + accountIdentity(a)
      : accountIdentity(a)
  }
  async function prepareRemoval(entry: Entry) {
    if (!owner || busy || pendingEntry) return
    notify('')
    if (entry.kind === 'stock_transfer') return setRevoking(entry)
    setBusy(true)
    try {
      const preview = await client.request<RemovalPreview>(
        path + '/funds/' + entry.id + '/removal-preview' + query({ revision: entry.recorded_at }))
      if (!preview.token || !preview.changes?.length) throw new Error('无法取得撤销影响，请刷新后重试')
      setRevoking({ ...entry, preview })
    } catch (e) {
      notify(errorText(e))
    } finally {
      setBusy(false)
    }
  }
  const productObj = (id?: number) => products.find(p => p.id === id)
  const product = (id?: number) => productObj(id)?.code
  const actionsLocked = Boolean(pendingEntry)
  const toggleMode = (next: 'none'|'funds'|'checks') => {
    if (actionsLocked) return
    setMode(m => m === next ? 'none' : next)
  }
  const checks = props.section === 'checks'
  const entryMode = checks ? 'checks' : 'funds'
  if (!path) return null
  if (!data) return error ? <Banner tone="error" role="alert">{error} {onRefresh && <button type="button" onClick={onRefresh}>重试</button>}</Banner> : <QuietSkeleton label="正在读取资金记录…" lines={2} />
  return <>
    {error && <Banner tone="error" role="alert">刷新失败，当前显示为上次加载结果：{error} {onRefresh && <button type="button" onClick={onRefresh}>重试</button>}</Banner>}
    <section className="panel funds-summary">
      <div className="split">
        <h2><AppIcon name={checks ? 'verify' : 'landmark'} />{checks ? '资金对账' : '现金余额'}</h2>
        <div className="actions">
          {owner && <button type="button" className={'icon-btn' + (mode === entryMode ? '' : ' primary')} aria-pressed={mode === entryMode}
            disabled={actionsLocked || busy} onClick={() => toggleMode(entryMode)}>
            <AppIcon name={checks ? 'plus' : 'funds'} tier="sm" />{checks ? '新建对账' : '记录资金或转仓'}
          </button>}
          {owner && mode === entryMode && !pendingEntry && <button type="button" onClick={() => toggleMode('none')}>收起</button>}
          {onRefresh && <button type="button" className="icon-btn" disabled={busy || Boolean(pendingEntry?.inFlight)} onClick={onRefresh}><AppIcon name="refresh" tier="sm" />刷新</button>}
        </div>
      </div>
      <div className="fund-kpi-grid">
        <div className="fund-kpi-card"><small>现金合计 · 人民币</small><h2 className="tnum">{data.totals.cash_cny == null ? '待估值' : money(data.totals.cash_cny, hidden)}</h2></div>
        {checks ? <div className="fund-kpi-card"><small>已保存对账记录</small><h2 className="tnum">{data.checks.length} 笔</h2></div>
          : <div className="fund-kpi-card"><small>利息减独立费用及税费</small><h2 className="tnum">{data.totals.cash_income_cny == null ? '待估值' : money(data.totals.cash_income_cny, hidden)}</h2></div>}
      </div>
      {checks ? <small>选择账户和业务日期，核对对账单与系统日末数值。保存结果不会调整持仓。</small>
        : data.balances.length ? <small>总盈亏包含利息并扣除独立费用和税费，未计入现金汇兑损益。</small>
        : <p className="muted">尚未启用现金统计。按账户和币种录入期初现金或首笔资金变动后，系统会自动结算当日及之后的买卖与现金分红。</p>}
      {owner && pendingEntry && <PendingNotice entry={pendingEntry} hidden={hidden}
        retry={() => { void onSubmitPending(pendingEntry).catch(e => notify(errorText(e))) }}
        discard={() => {
          const modeKey = pendingEntry.mode
          onDiscardPending()
          setMode('none')
          setDraftIds(prev => ({ ...prev, [modeKey]: newRequestId() }))
          notify('已放弃原待确认请求，请先核对流水后再决定是否重新录入。')
        }} />}
      <AnimatePresence custom={hidden} mode="wait" initial={false}>
        {/* Keep the submitting form mounted so a delayed rejection preserves fields and feedback. */}
        {owner && mode === entryMode && (!pendingEntry || (pendingEntry.inFlight && pendingEntry.requestId === draftIds[mode])) && (
          <motion.div
            key={mode}
            initial={reduced ? false : { height: 0, opacity: 0 }}
            animate={{ height: 'auto', opacity: 1, transition: TRANSITION_ENTER }}
            exit={reduced ? { opacity: 0, transition: { duration: 0 } } : { height: 0, opacity: 0, transition: TRANSITION_EXIT }}
            style={{ overflow: 'hidden' }}
          >
            <EntryForm
              accounts={mode === 'checks' ? accounts : accounts.filter(a => !a.archived)}
              products={products}
              hidden={hidden}
              check={mode === 'checks'}
              requestId={draftIds[mode]}
              onSubmitEntry={async entry => {
                const modeKey = entry.mode
                await onSubmitPending(entry)
                setMode('none')
                setDraftIds(prev => ({ ...prev, [modeKey]: newRequestId() }))
                notify('')
              }}
            />
          </motion.div>
        )}
      </AnimatePresence>
    </section>
    <AnimatePresence initial={false}>
      {notice && <Banner key="funds-notice" tone="error" role="alert" onDismiss={() => notify('')}>{notice}</Banner>}
    </AnimatePresence>
    {!checks && !!data.balances.length && <section className="panel funds-pockets">
      <h2><AppIcon name="layers" />分账户余额</h2>
      <div className="pocket-row pocket-head"><span>投资账户</span><span>币种</span><span>原币余额</span><span>折算汇率</span><span>人民币余额</span></div>
      {data.balances.map(b => <div className="pocket-row tnum" key={b.account_id + b.currency}>
        <div>{account(b.account_id)}<small>自 {b.start} 起</small></div>
        <span>{b.currency}</span>
        <div>{money(b.amount, hidden, b.currency)}</div>
        <div>{numberText(b.fx.value, hidden, 4)} <Status quote={b.fx} /></div>
        <strong>{b.amount_cny == null ? '待估值' : money(b.amount_cny, hidden)}</strong>
      </div>)}
    </section>}
    {checks ? <section className="panel funds-records"><h2><AppIcon name="verify" />对账中心</h2>
      <small>对账结果保留核对当时的日末数值。补录或更正流水后，请重新对账。</small>
      {data.checks.length === 0 && <small>暂无对账记录</small>}
      {data.checks.map(r => {
        const prod = productObj(r.product_id)
        const unit = prod?.kind.endsWith('_stock') ? ' 股' : ' 份'
        const fmt = (v: string, signed = false) => r.metric === 'quantity' ? numberText(v, hidden, undefined, '', signed) + (hidden ? '' : unit) : money(v, hidden, r.currency, signed)
        const matched = !hidden && /^-?0(\.0+)?$/.test(r.difference)
        return <div className="fund-line" key={r.id}><div>{account(r.account_id)}{prod ? ' · ' + prod.code : ''} · {metrics[r.metric]}
          <small>核对时 · {r.original_ledger_id != null && '账本 #' + r.original_ledger_id + ' · '}
            {r.original_platform && r.original_account_name
              ? r.original_platform + ' · ' + r.original_account_name : '原账户待核实'}
            {r.original_account_id != null && ' #' + r.original_account_id}</small>
          <small>{r.date} · 系统 {fmt(r.expected)} · 对账单 {fmt(r.actual)} {!hidden && r.note}</small>
          {!!r.sources?.length && (
            <Collapsible title={`估值依据 · ${r.sources.some(q => q.status === 'stale_fallback') ? '含沿用数据' : '当日数据'}`}>
              {r.sources.map(q => <small key={q.label}>{q.label} · {q.source || '—'} · {numberText(q.value,hidden,6)} <Status quote={q} />
                <br/>所属 {localTimestamp(q.as_of ?? q.business_date)} · 获取 {localTimestamp(q.fetched_at)}</small>)}
            </Collapsible>
          )}</div>
          {matched ? <span className="badge info">一致</span>
            : <strong className={hidden ? '' : 'diff-warn'}>{'差额 ' + (hidden ? '****' : r.difference + (r.metric === 'quantity' ? unit : ' ' + r.currency))}</strong>}</div>
      })}
    </section> :
    <section className="panel funds-records"><h2><AppIcon name="history" />资金与转仓记录</h2>
      {!data.entries.length && <small>暂无流水</small>}
      {data.entries.map(r => {
        const exchText = r.kind === 'exchange' ? formatExchangeRate(r.currency, r.target_currency, r.amount, r.received, hidden) : null
        const outflowKind = ['withdrawal', 'fee', 'tax'].includes(r.kind)
        const displayAmount = outflowKind && !r.amount.startsWith('-') ? '-' + r.amount : r.amount
        return <div className="fund-line" key={r.origin+r.id}>
          <div>{kinds[r.kind] ?? auto[r.kind]} · {account(r.account_id)}{r.target_id && ' → ' + account(r.target_id)}
            <small>{r.date}{product(r.product_id) ? ' · ' + product(r.product_id) : ''} · {r.origin === 'trade' ? '交易联动' : '手工记录'} {!hidden && r.note}</small></div>
          <div>{r.kind === 'stock_transfer' ? numberText(r.quantity,hidden)+' 股' : money(displayAmount,hidden,r.currency)}
            {r.received && <small>到账 {money(r.received,hidden,r.target_currency)}{exchText ? ' · ' + exchText : ''}</small>}
            {owner && r.origin === 'manual' && <button type="button" className="link danger" disabled={actionsLocked || busy} onClick={() => prepareRemoval(r)}>撤销</button>}
          </div>
        </div>
      })}
    </section>}
    <ConfirmDialog
      open={owner && Boolean(revoking)}
      title="撤销资金或转仓流水？"
      message={revoking && <>
        <p>将撤销 {revoking.date} 的「{kinds[revoking.kind] ?? revoking.kind}」（{revoking.kind === 'stock_transfer' ? numberText(revoking.quantity, hidden) + ' 股' : money(revoking.amount, hidden, revoking.currency)}）。</p>
        {revoking.preview?.changes.map(c => <p key={c.account_id + c.currency}>
          <strong>{account(c.account_id)} · {c.currency}</strong><br />
          余额 {numberText(c.before, hidden)} → {c.new_start ? numberText(c.after, hidden) : '未启用'}<br />
          结算起点 {c.old_start} → {c.new_start ?? '未启用'}<br />
          {c.excluded_trades > 0 ? c.excluded_trades + ' 笔交易退出现金结算，交易记录保留。' : '没有交易退出现金结算。'}
        </p>)}
        {revoking.kind === 'stock_transfer' && <p>{account(revoking.account_id)} → {account(revoking.target_id!)}，撤销后重算双方持仓。</p>}
      </>}
      confirmLabel="确认撤销"
      busy={busy}
      onCancel={() => setRevoking(null)}
      onConfirm={async () => {
        if (!owner || !revoking || busy) return
        setBusy(true)
        try {
          await client.request(path + '/funds/' + revoking.id + query({
            revision: revoking.recorded_at, preview_token: revoking.preview?.token,
          }), 'DELETE')
          setRevoking(null)
          notify('')
          if (onRevoked) onRevoked('已撤销流水')
          else done('已撤销流水')
        } catch (e) {
          setRevoking(null)
          notify(errorText(e))
        } finally {
          setBusy(false)
        }
      }}
    />
  </>
}

export function MaintenanceTools({ client, accounts, owner, done, ledger, ledgers, selectLedger, version }: Props & {
  ledger?: Ledger; ledgers: Ledger[]; selectLedger: (id:number) => void
}) {
  const archived = useResource<Ledger[]>(client, '/archived-ledgers', version)
  const [source, setSource] = useState('')
  const [target, setTarget] = useState('')
  const [message, notify] = useState('')
  const [busy, lock] = useState(false)
  const [pendingAction, setPendingAction] = useState<{ id: number; action: string; title: string; body: string; label: string; danger: boolean } | null>(null)
  const account = accounts.find(a => String(a.id) === source)
  const book = !source
  const others = ledgers.filter(l => l.id !== ledger?.id && l.role === 'owner')
  const mergeTargets = book ? others : accounts.filter(a => !a.archived && a.id !== account?.id)
  const entity = book ? '账本' : '账户'
  async function execute(id: number, action: string, name?: string) {
    if (busy) return
    lock(true)
    try {
      await client.request(ledgerPath(id)+(book || id !== ledger?.id ? '' : '/accounts/'+source)+'/manage','POST',
        { action, name, target_id: action === 'merge' ? Number(target) : undefined })
      if (book && ['archive','delete','merge'].includes(action)) {
        const nextId = action === 'merge' ? Number(target) : others[0]?.id
        if (nextId != null) selectLedger(nextId)
      }
      setSource(''); setTarget(''); notify(''); setPendingAction(null); done('账本与账户已更新')
    } catch(e) { setPendingAction(null); notify(errorText(e)) } finally { lock(false) }
  }
  function requestAction(id: number, action: string) {
    if (busy) return
    if (action === 'restore') return void execute(id, action)
    if (!ledger || (!book && !account)) return
    const label = book ? ledgerIdentity(ledger) : accountIdentity(account!)
    const targetLedger = others.find(l => l.id === Number(target))
    const targetAccount = accounts.find(a => a.id === Number(target))
    const choice = book ? targetLedger && ledgerIdentity(targetLedger) : targetAccount && accountIdentity(targetAccount)
    if (action === 'archive') {
      setPendingAction({
        id, action, title: `归档${entity}「${label}」？`, danger: false, label: '确认归档',
        body: book ? '归档后将撤销此账本全部共享和邀请，并移出家庭汇总。之后可随时恢复。' : '历史资产仍计入总览，暂停新增交易和资金流水。之后可随时恢复。',
      })
    } else if (action === 'merge') {
      if (!choice) return notify('目标已变化，请重新选择')
      const scope = book ? '将迁移源账本的 ' + accounts.length + ' 个账户并撤销源账本共享与邀请。' : '将迁移源账户的交易和对账记录，保留原核对身份。'
      setPendingAction({
        id, action, title: `确认合并${entity}？`, danger: true, label: '确认合并',
        body: `将「${label}」合并至「${choice}」？${scope}原${entity}将被移除。此操作不可撤销。`,
      })
    } else if (action === 'delete') {
      setPendingAction({
        id, action, title: `永久删除空${entity}？`, danger: true, label: '确认删除',
        body: `永久移除空${entity}「${label}」？删除后无法恢复。`,
      })
    }
  }
  return <>
    {owner && ledger && <div className="settings">
      <CustomSelect label="管理对象" value={source} onChange={next => { setSource(next); setTarget(''); notify('') }}
        options={[{ value: '', label: '当前账本 · ' + ledgerIdentity(ledger) },
          ...accounts.map(a => ({ value: String(a.id), label: accountLabel(a) + ' #' + a.id }))]} />
      {account && <Form key={account.id} label="保存账户" onSave={async data => {
          await client.request(ledgerPath(ledger.id) + '/accounts/' + account.id, 'PUT', { platform: field(data, 'platform'), name: field(data, 'name') })
          done('账户资料已更新')
        }}>
          <Input label="平台" name="platform" defaultValue={account.platform} required maxLength={120} />
          <Input label="账户名称" name="name" defaultValue={account.name} required maxLength={120} />
        </Form>}
      {book && <Form key={ledger.id} label="保存账本名称" onSave={async form => execute(ledger.id, 'rename', field(form,'name'))}>
        <Input name="name" label="账本名称" required defaultValue={ledger.name} maxLength={120}/>
      </Form>}
      <div className="actions">
        <button type="button" disabled={busy} onClick={() => requestAction(ledger.id, account?.archived ? 'restore' : 'archive')}>{account?.archived ? '恢复' : '归档'}{entity}</button>
        <button type="button" className="danger-subtle" disabled={busy} onClick={() => requestAction(ledger.id, 'delete')}>删除空{entity}</button>
      </div>
      {mergeTargets.length > 0 && <Collapsible title={`合并${entity}`}>
        <CustomSelect label="合并至" value={target} onChange={setTarget}
          options={[{ value: '', label: '请选择目标' + entity }, ...(book
            ? others.map(l => ({ value: String(l.id), label: ledgerIdentity(l) }))
            : accountOptions(accounts.filter(a => !a.archived && a.id !== account?.id)))]} />
        <button type="button" className="danger" disabled={busy || !target} onClick={() => requestAction(ledger.id,'merge')}>确认合并</button>
      </Collapsible>}
    </div>}
    <AnimatePresence initial={false}>
      {archived.error && <Banner key="archived-err" tone="error" role="alert">{archived.error}</Banner>}
    </AnimatePresence>
    {archived.data?.map(l=><div key={l.id} className="split"><span>{l.name} · 已归档</span><button disabled={busy} onClick={()=>execute(l.id,'restore')}>恢复账本</button></div>)}
    <AnimatePresence initial={false}>
      {message && <Banner key="maint-err" tone="error" role="alert" onDismiss={() => notify('')}>{message}</Banner>}
    </AnimatePresence>
    <ConfirmDialog
      open={Boolean(pendingAction)}
      title={pendingAction?.title ?? ''}
      message={pendingAction?.body}
      confirmLabel={pendingAction?.label ?? '确认'}
      danger={pendingAction?.danger ?? true}
      busy={busy}
      onCancel={() => setPendingAction(null)}
      onConfirm={() => { if (pendingAction) void execute(pendingAction.id, pendingAction.action) }}
    />
  </>
}
