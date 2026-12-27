import { AssetTag } from './portfolio'
import { ComboboxInput, CustomSelect, labelOptions } from './select'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useId, useMemo, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { query, type Account, type Client, type DecimalField, type Ledger, type Portfolio, type Product, type Trade, type TradeInput, type TradeKind } from './api'
import { assetLabels, errorText, Exact, exactPattern, money, newRequestId, normalizeDecimal, numberText, today, tradeLabels } from './format'
import { AppIcon } from './icons'
import { ActionLabel, Banner, TRANSITION_SWITCH } from './motion-primitives'
import { ArrowRight } from 'lucide-react'
import { TradeSearch, TradeSymbol, shareUnit } from './trade-product'
import './trade-entry.css'

export function Form({ onSave, onBusy, onCancel, submitDisabled, children, footerHint, label = '保存', variant = 'primary' }: {
  onBusy?: (busy: boolean) => void
  onCancel?: () => void
  submitDisabled?: boolean
  footerHint?: ReactNode
  onSave: (data: FormData) => Promise<void>; children: ReactNode; label?: string; variant?: 'primary' | 'danger'
}) {
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy || submitDisabled) return
    const data = new FormData(event.currentTarget)
    setBusy(true)
    onBusy?.(true)
    setError('')
    try { await onSave(data) } catch (failure) { setError(errorText(failure)) }
    finally { setBusy(false); onBusy?.(false) }
  }
  const id = useId()
  const action = <button form={id} disabled={busy || submitDisabled} className={(variant === 'danger' ? 'danger-primary' : 'primary') + ' icon-btn'} type="submit">
    {busy ? <AppIcon name="refresh" tier="xs" className="spin" /> : onCancel && <AppIcon name="check" tier="xs" />}
    <ActionLabel>{busy ? '处理中…' : label}</ActionLabel>
  </button>
  const form = <form id={id} onSubmit={submit}><fieldset disabled={busy}>
    {children}
    {!footerHint && <>
      <AnimatePresence initial={false}>
        {error && <Banner key="form-error" tone="error" role="alert">{error}</Banner>}
      </AnimatePresence>
      {action}
    </>}
  </fieldset></form>
  if (!footerHint) return form
  return <>
    <div className="dialog-body">{form}</div>
    <footer className="dialog-footer">
      {error ? <span className="error" role="alert">{error}</span> : <span>{onCancel && <AppIcon name="info" tier="xs" />}{footerHint}</span>}
      {onCancel && <button type="button" className="trade-cancel" disabled={busy} onClick={onCancel}>取消</button>}
      {action}
    </footer>
  </>
}
export const field = (data: FormData, name: string) => String(data.get(name) ?? '').trim()
export function Input({ name, label, ...props }: React.ComponentProps<'input'> & { name: string; label: string }) {
  return <label>{label}<input name={name} {...props} /></label>
}
export function AccountSelect({ accounts, all, value, onChange }: {
  accounts: Account[]; all?: boolean; value: string; onChange: (value: string) => void
}) {
  return <CustomSelect label="投资账户" required={!all} name="account_id" value={value} onChange={onChange}
    options={[{ value: '', label: all ? '全部账户' : '请选择账户' },
      ...accounts.map(a => ({ value: String(a.id), label: a.name + ' · ' + a.platform +
        (accounts.some(b => b.id !== a.id && b.name === a.name && b.platform === a.platform) ? ' #' + a.id : '') }))]} />
}
const commonPlatforms = ['长桥证券', 'IBKR', '支付宝', '广发基金', '富途证券', '招商银行']
const usMarkets = ['NASDAQ', 'NYSE', 'ARCA', 'AMEX']
export function Maintenance({ client, path, mode, accounts, products, ledgers, onRegistered, onBusy, onDirty, onDone }: {
  client: Client; path: string; mode: 'account' | 'product' | 'ledger'; accounts: Account[]
  products: Product[]; ledgers: Ledger[]; onRegistered: (id: number) => void
  onBusy?: (busy: boolean) => void; onDirty?: (dirty: boolean) => void; onDone: (ledgerId?: number) => void
}) {
  const [kind, setKind] = useState('us_stock')
  const [platform, setPlatform] = useState('')
  const [market, setMarket] = useState('NASDAQ')
  const choosePlatform = (name: string) => { setPlatform(name); onDirty?.(true) }
  const platforms = accounts.map(a => a.platform)
  const currency = kind === 'hk_stock' ? 'HKD' : kind === 'us_stock' ? 'USD' : 'CNY'
  const actions = {
    ledger: ['创建账本', '创建后将自动切换至新账本'],
    product: ['登记标的', '核算币种 ' + currency],
    account: ['创建账户', '投资账户仅属于当前账本'],
  }
  const platformChoices = [...new Set([...platforms, ...commonPlatforms])]
  return <Form label={actions[mode][0]} footerHint={actions[mode][1]} onBusy={onBusy} onSave={async data => {
    const name = field(data, 'name')
    if (mode === 'ledger') {
      const ledger = await client.request<Ledger>('/ledgers', 'POST', { name })
      onDirty?.(false)
      onDone(ledger.id)
      return
    }
    if (mode === 'account') await client.request(path + '/accounts', 'POST', { name, platform: field(data, 'platform') })
    if (mode === 'product') {
      const code = field(data, 'code').replace(/\s+/g, '').toUpperCase()
      const product = await client.request<Product>(path + '/products', 'POST', {
        name, kind, code, currency,
        market: kind === 'hk_stock' ? 'HK' : kind === 'us_stock' ? field(data, 'market').replace(/\s+/g, '').toUpperCase() : 'FUND',
      })
      onRegistered(product.id)
    }
    onDirty?.(false)
    onDone()
  }}>
    <div className="form-row">
      <Input name="name" label={mode === 'ledger' ? '账本名称' : mode === 'account' ? '账户名称' : '标的名称'} required maxLength={120}
        autoFocus
        placeholder={mode === 'ledger' ? '例如 家庭长期投资' : mode === 'account' ? '例如 美股主账户' : kind === 'hk_stock' ? '例如 腾讯控股' : kind === 'us_stock' ? '例如 苹果' : '例如 余额宝 / 纳指联接'}
        onChange={() => onDirty?.(true)} />
      {mode === 'account' && <ComboboxInput name="platform" label="平台" required maxLength={120}
        options={platformChoices} value={platform} onChange={choosePlatform} placeholder="例如 长桥证券、支付宝" />}
      {mode === 'product' && <CustomSelect label="资产类别" value={kind} options={labelOptions(assetLabels)}
        onChange={value => { setKind(value); onDirty?.(true) }} />}
    </div>
    {mode === 'account' && <div className="platform-shortcuts">
      {commonPlatforms.map(p => <button key={p} type="button" aria-pressed={platform === p} onClick={() => choosePlatform(p)}>{p}</button>)}
    </div>}
    {mode === 'product' && <>
      <div className="form-row">
        {kind === 'us_stock' && <ComboboxInput name="market" label="证券市场" options={usMarkets}
          value={market} onChange={next => { setMarket(next); onDirty?.(true) }}
          required maxLength={24} placeholder="NASDAQ / NYSE" />}
        <Input key={kind} name="code" label={kind === 'hk_stock' ? '港股代码（00700 或 0700.HK）' : kind === 'us_stock' ? '证券代码' : '六位基金份额代码'} required
          placeholder={kind === 'hk_stock' ? '例如 00700 或 0700.HK' : kind === 'us_stock' ? '例如 AAPL' : '例如 040046'}
          maxLength={kind === 'us_stock' ? 40 : 12} onChange={() => onDirty?.(true)} />
      </div>
      <p className="muted">{kind === 'us_stock' ? '自动使用美元（USD）核算' : kind === 'hk_stock' ? '自动匹配 HK 市场与港元（HKD），代码自动补齐五位' : '自动匹配 FUND 市场与人民币（CNY）'}</p>
    </>}
    <section className="reference-list">
      {mode === 'product' && <>
        <h3>已登记标的</h3>
        <small>当前账本的持仓、已清仓标的和本页新登记的标的</small>
        {!products.length && <p>代码示例　美股 AAPL　港股 00700　基金 040046</p>}
        {products.map(p => <div key={p.id}><AssetTag kind={p.kind} /><strong>{p.code}</strong><span>{p.name}</span><small>{p.currency}</small></div>)}
      </>}
      {mode === 'account' && <>
        <h3>已有投资账户</h3>
        {!accounts.length && <p>还没有投资账户。可以按平台或投资用途分别建立账户。</p>}
        {accounts.map(a => <div key={a.id}><strong>{a.platform}</strong><span>{a.name}</span><small>{a.archived ? '已归档' : '使用中'}</small></div>)}
      </>}
      {mode === 'ledger' && <>
        <h3>已有账本</h3>
        {ledgers.map(l => <div key={l.id}><strong>{l.name}</strong><small>{l.role === 'owner' ? '本人账本' : '只读共享'}</small></div>)}
      </>}
    </section>
  </Form>
}

const labels: Record<DecimalField, string> = {
  quantity: '份额', price: '成交单价', amount: '金额', fee: '费用', ratio: '拆股倍数', balance: '平台余额', income: '收益',
}
const fields: Record<TradeKind, DecimalField[]> = {
  opening: ['quantity', 'amount', 'fee'], buy: ['quantity', 'price', 'fee'], sell: ['quantity', 'price', 'fee'],
  dividend: ['amount', 'fee'], reinvest: ['amount', 'quantity', 'fee'], split: ['ratio'], money_update: ['balance', 'income'],
}
const modes = { buy: '买入', sell: '卖出', dividend: '分红', opening: '期初', split: '拆股' }
const totalLabels: Record<TradeKind, string> = {
  opening: '期初总成本', buy: '预计支出', sell: '预计净收入', dividend: '预计到账', reinvest: '再投金额',
  split: '调整后份额', money_update: '校对后余额',
}
export interface TradeSeed { path?: string; productId?: number; accountId?: number; trade?: Trade; kind?: TradeKind }

export type PendingTrade = {
  path: string; requestId: string; payload: TradeInput
  product: string; account: string; error?: string
}

export function PendingTradeForm({ entry, hidden, busy, onBusy, retry, discard, check }: {
  entry: PendingTrade; hidden: boolean; busy: boolean; onBusy: (value: boolean) => void
  retry: () => Promise<void>; discard: () => void; check: () => void
}) {
  const { payload } = entry
  return <Form label="重试原请求" onBusy={onBusy} onSave={retry} footerHint="重试会使用相同的编号和内容。">
    <section className="subpanel pending-funds">
      <Banner tone="warn" role="alert">{entry.error}。交易结果未确认，可能已入账。请核对流水或重试原请求。关闭表单后本页仍会保留此请求，刷新网页或退出登录将清除。</Banner>
      <strong>{payload.date} · {tradeLabels[payload.kind]} · {entry.product}</strong>
      <span>{entry.account}</span>
      <small>{(Object.keys(labels) as DecimalField[]).filter(key => payload[key] != null)
        .map(key => labels[key] + ' ' + numberText(payload[key], hidden)).join(' · ')}</small>
      <div className="actions">
        <button type="button" disabled={busy} onClick={check}>先核对流水</button>
        <button type="button" disabled={busy} onClick={discard}>已核对流水，放弃原请求</button>
      </div>
    </section>
  </Form>
}
const validDecimal = new RegExp('^' + exactPattern + '$')
const previewHints: Record<TradeKind, string> = {
  opening: '期初份额和成本将记为后续交易的成本起点。',
  buy: '买入费用计入持仓成本。',
  sell: '卖出费用从收入扣除。',
  dividend: '税费从分红总额扣除。',
  reinvest: '净分红会同时计入分红收益和新增份额的成本。',
  split: '拆股调整份额和单位成本，持仓总成本保持不变。',
  money_update: '请填写平台实际余额。万份收益与七日年化供参考。',
}
export function TradeForm({ client, path, accounts, products, seed, report, hidden, onBusy, onDirty, onDone, onCancel, onCreate }: {
  client: Client; path: string; accounts: Account[]; products: Product[]; seed: TradeSeed;
  onCreate: (entry: PendingTrade) => Promise<void>
  onCancel?: () => void
  report: Portfolio; hidden: boolean; onBusy?: (busy: boolean) => void; onDirty?: (dirty: boolean) => void; onDone: () => void
}) {
  const { trade } = seed
  const preview = useRef<HTMLElement>(null)
  const fieldId = useId()
  const [checked, setChecked] = useState<Record<string, boolean>>({})
  const [requestId] = useState(() => newRequestId())
  const initialAccount = trade?.account_id ?? seed.accountId
  const unavailable = initialAccount != null && !accounts.some(a => a.id === initialAccount)
  const moneyOnly = !trade && (seed.kind === 'money_update' || products.some(p => p.id === seed.productId && p.kind === 'money'))
  const choices = useMemo(() => trade ? products : products.filter(p => (p.kind === 'money') === moneyOnly), [products, trade, moneyOnly])
  const initialProduct = trade?.product_id ?? seed.productId ?? (choices.length === 1 ? choices[0].id : undefined)
  const findOnlyHoldingAccount = (pid: string, search = '') => {
    const activeIds = new Set(accounts.map(a => a.id))
    const rows = report.positions.find(row => String(row.product_id) === pid)?.accounts.filter(a => activeIds.has(a.account_id)) ?? []
    if (rows.length === 1) return String(rows[0].account_id)
    const terms = search.trim().toLowerCase().split(/\s+/).filter(Boolean)
    const matching = rows.filter(row => terms.some(term =>
      (row.platform + ' ' + row.account_name).toLowerCase().includes(term)))
    return matching.length === 1 ? String(matching[0].account_id) : ''
  }
  const [productId, setProductId] = useState(initialProduct != null ? String(initialProduct) : '')
  const [searching, setSearching] = useState(false)
  const [accountId, setAccountId] = useState(() => {
    if (unavailable) return ''
    if (initialAccount != null) return String(initialAccount)
    if (initialProduct != null) {
      const matched = findOnlyHoldingAccount(String(initialProduct))
      if (matched) return matched
    }
    return accounts.length === 1 ? String(accounts[0].id) : ''
  })
  const [accountChosen, setAccountChosen] = useState(initialAccount != null)
  const account = accounts.find(a => String(a.id) === accountId)
  const product = choices.find(row => String(row.id) === productId)
  const canSplit = product?.kind === 'us_stock' || product?.kind === 'hk_stock'
  const isMoney = moneyOnly || product?.kind === 'money' || (!product && trade?.kind === 'money_update')
  const [selectedKind, setKind] = useState<TradeKind>(trade?.kind ?? seed.kind ?? 'buy')
  const kind = isMoney ? 'money_update' : selectedKind === 'money_update' || (selectedKind === 'split' && !canSplit) ? 'buy' : selectedKind
  const isDividend = kind === 'dividend' || kind === 'reinvest'
  const [incomeMode, setIncomeMode] = useState<string>(trade?.income_mode ?? 'cumulative')
  const [openingMode, setOpeningMode] = useState(trade?.price != null ? 'price' : 'amount')
  const decimalFields = fields[kind].map(name => kind === 'opening' && name === 'amount' && openingMode === 'price' ? 'price' : name)
  const [date, setDate] = useState(trade?.date ?? today())
  const [inputs, setInputs] = useState<Record<string, string>>({})
  const [note, setNote] = useState(trade?.note ?? '')
  const [replaceHiddenNote, setReplaceHiddenNote] = useState(false)
  const [historicFx, setHistoricFx] = useState<{ key: string; value: string | null }>()
  const historicKey = product && product.currency !== 'CNY' && date && date < today() ? product.currency + date : ''
  useEffect(() => {
    if (!historicKey) return
    const controller = new AbortController()
    client.request<{ value: string | null }>('/fx' + query({ currency: product?.currency, day: date }), 'GET', undefined, controller.signal).then(rate => {
      if (!controller.signal.aborted) setHistoricFx({ key: historicKey, value: rate.value })
    }).catch(() => {
      if (!controller.signal.aborted) setHistoricFx({ key: historicKey, value: null })
    })
    return () => controller.abort()
  }, [client, product?.currency, date, historicKey])
  const fieldKey = (name: DecimalField) => productId + ':' + kind + ':' + name
  const raw = (name: DecimalField) => inputs[fieldKey(name)] ?? (trade?.kind === kind && trade.product_id === product?.id ? trade[name] ?? '' : '')
  const parsed = (name: DecimalField) => {
    const clean = normalizeDecimal(raw(name))
    if (!clean && name === 'fee') return new Exact(0)
    if (!validDecimal.test(clean)) return null
    const value = new Exact(clean)
    if (name !== 'income' && value.lt(0)) return null
    return ['quantity', 'price', 'ratio'].includes(name) && value.isZero() ? null : value
  }
  const quantity = parsed('quantity')
  const price = parsed('price')
  const amount = parsed('amount')
  const fee = parsed('fee')
  const gross = isDividend || (kind === 'opening' && openingMode === 'amount') ? amount : quantity && price && quantity.times(price)
  const invalidTax = isDividend && amount && fee && fee.gt(amount)
  const cash = invalidTax || !gross || !fee ? null : kind === 'sell' || isDividend ? gross.minus(fee) : gross.plus(fee)
  const fx = product?.currency === 'CNY' ? '1' : date === today() ? (product?.currency === 'HKD' ? report.hkd_cny : report.usd_cny)?.value : historicFx?.key === historicKey ? historicFx?.value :
    date === trade?.date && trade.currency === product?.currency ? trade.fx_rate : null
  const position = report.positions.find(row => String(row.product_id) === productId)?.accounts.find(row => String(row.account_id) === accountId)
  const ratio = parsed('ratio')
  const current = !trade && date === today()
  const before = !product || !account || isMoney ? null : !position ? new Exact(0) : position.quantity == null ? null : new Exact(position.quantity)
  const oversold = current && kind === 'sell' && before && quantity && quantity.gt(before)
  const after = !current || !before || oversold ? null : kind === 'split' ? ratio && before.times(ratio)
    : quantity && (kind === 'sell' ? before.minus(quantity) : before.plus(quantity))
  const unitCost = kind === 'split' && current && ratio && position?.average_cost != null ? new Exact(position.average_cost).div(ratio) : null
  const shares = (value: typeof quantity) => value == null ? '—' : numberText(value.toFixed(), hidden) + ' ' + shareUnit(product)
  const currency = product?.currency
  const face = (value: typeof quantity, digits = 2) => currency ? money(value?.toFixed(), hidden, currency, false, digits) : '—'
  const warning = oversold ? '卖出份额超过当前账户的可用持仓。' : invalidTax ? '税费不能超过分红。' : ''
  const handleProductChange = (nextProductId: string, search?: string) => {
    setProductId(nextProductId)
    onDirty?.(true)
    if (!accountChosen && accounts.length !== 1) {
      setAccountId(findOnlyHoldingAccount(nextProductId, search))
    }
  }
  const setField = (name: DecimalField, value: string) => {
    setInputs(prev => ({ ...prev, [fieldKey(name)]: value }))
    onDirty?.(true)
  }
  const changeKind = (value: TradeKind) => {
    if (value === kind) return
    setKind(value)
    onDirty?.(true)
  }
  const fieldLabel = (name: DecimalField) => {
    if (kind === 'opening' && name === 'amount') return '总成本'
    if (kind === 'opening' && name === 'price') return '持仓均价'
    if (name === 'amount') return '分红总额'
    if (name === 'fee' && isDividend) return '税费'
    if (name === 'quantity') return kind === 'reinvest' ? '新增份额' : '份额'
    if (name === 'income') return incomeMode === 'incremental' ? '本次新增收益' : '累计收益'
    return labels[name]
  }
  const placeholderFor = (name: DecimalField) => {
    if (name === 'fee') return '0.00'
    if (name === 'ratio') return '1 拆 4 填 4'
    if (name === 'balance') return '请输入平台实际余额'
    if (name === 'income') return '可填正负收益'
    return '输入' + fieldLabel(name)
  }
  const previewHint = kind === 'sell' && product
    ? previewHints.sell + (canSplit ? '股票按 FIFO 消耗最早批次。' : '基金按加权平均成本核算。')
    : previewHints[kind]
  const total = isMoney ? face(parsed('balance')) : kind === 'split' ? shares(after) : invalidTax || oversold ? '—' : face(cash)
  const activeModes = (Object.keys(modes) as (keyof typeof modes)[]).filter(mode => mode !== 'split' || canSplit)
  return <Form onCancel={onCancel} submitDisabled={searching || !account || !product || !!invalidTax}
    footerHint={warning ? <span className="error" role="alert">{warning}</span> : <>
      <span>{trade ? '保存后将从受影响的业务日起重算成本、盈亏和每日快照。' : previewHint}</span>
      <button type="button" className="link preview-link" aria-label={'查看预览，' + totalLabels[kind] + total} onClick={() => {
        preview.current?.focus({ preventScroll: true })
        preview.current?.scrollIntoView({ block: 'start' })
      }}>{total === '—' ? '查看预览' : total + ' ›'}</button>
    </>}
    onBusy={onBusy} label={trade ? '保存更正' : '保存交易'} onSave={async data => {
    if (!account || !product || searching) throw new Error('请从列表中选择标的和投资账户')
    if ((seed.path && seed.path !== path) || path !== '/ledgers/' + account.ledger_id ||
        field(data, 'product_id') !== productId || field(data, 'account_id') !== accountId) {
      throw new Error('账本、标的或投资账户已变化，请重新核对。')
    }
    const payload: TradeInput = { account_id: account.id, product_id: product.id, kind,
      date: field(data, 'date'), note: note.trim() }
    for (const name of decimalFields) {
      const value = normalizeDecimal(field(data, name))
      if (!value && name === 'fee') continue
      if (!validDecimal.test(value)) throw new Error(labels[name] + '须为十进制数字，最多 30 位整数及 24 位小数')
      const decimal = new Exact(value)
      if (['quantity', 'ratio', 'price'].includes(name) && !decimal.gt(0)) throw new Error(labels[name] + '须大于零')
      if (name !== 'income' && decimal.lt(0)) throw new Error(labels[name] + '须大于等于零')
      payload[name] = value
    }
    if (kind === 'money_update') payload.income_mode = field(data, 'income_mode') === 'incremental' ? 'incremental' : 'cumulative'
    if (['dividend', 'reinvest'].includes(kind) && new Exact(payload.fee ?? '0').gt(payload.amount!)) throw new Error('税费不能超过分红')
    if (!trade) return onCreate({ path, requestId, payload, product: product.name + ' · ' + product.code + ' · ' + product.currency,
      account: account.platform + ' · ' + account.name + ' #' + account.id })
    await client.request(path + '/trades/' + trade.id + query({ revision: trade.recorded_at }), 'PUT', payload)
    onDirty?.(false)
    onDone()
  }}>
    <div className="trade-entry">
      <div className="trade-fields">
        {!isMoney && <div className="trade-modes" role="group" aria-label="交易类型">
          {activeModes.map((mode, index) =>
            <button type="button" key={mode} aria-pressed={mode === kind || (mode === 'dividend' && isDividend)}
              onKeyDown={e => {
                if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(e.key)) return
                e.preventDefault()
                const next = index + (e.key === 'ArrowRight' ? 1 : -1)
                const target = e.key === 'Home' ? 0 : e.key === 'End' ? -1 : next % activeModes.length
                Array.from(e.currentTarget.parentElement!.querySelectorAll('button')).at(target)?.focus()
              }} onClick={() => changeKind(mode)}>{modes[mode]}</button>)}
        </div>}
        {unavailable && !accountId ? <Banner tone="warn">原账户已归档或不可用。请恢复原账户或明确选择其他账户。</Banner>
          : !accounts.length ? <Banner tone="info">请先创建或恢复投资账户。</Banner>
          : !choices.length && <Banner tone="info">{moneyOnly ? '请先登记货币基金标的。' : '请先登记股票或基金。更新货币基金请切换至「货基余额」。'}</Banner>}
        <TradeSearch products={choices} report={report} product={product} hidden={hidden} moneyOnly={moneyOnly}
          onChange={handleProductChange} open={searching} setOpen={setSearching} />
        <div className="trade-account">
          <div className="trade-available">
            <span>{isMoney && position ? <>当前余额 {money(position.market_value, hidden, currency)}</> : before && <>当前持有 {shares(before)}</>}</span>
            {kind === 'sell' && !trade && position?.quantity != null && <button className="link" type="button"
              onClick={() => setField('quantity', position.quantity!)}>全部卖出</button>}
          </div>
          <AccountSelect accounts={accounts} value={accountId} onChange={v => { setAccountId(v); setAccountChosen(!!v); onDirty?.(true) }} />
        </div>
        {kind === 'opening' && <CustomSelect label="期初成本口径" value={openingMode}
          onChange={next => { setOpeningMode(next); onDirty?.(true) }}
          options={labelOptions({ amount: '总成本', price: '持仓均价' })} />}
        {isDividend && <CustomSelect label="分红方式" value={kind} onChange={v => changeKind(v === 'reinvest' ? 'reinvest' : 'dividend')}
          options={labelOptions({ dividend: tradeLabels.dividend, reinvest: tradeLabels.reinvest })} />}
        {isMoney && <CustomSelect label="收益录入口径" name="income_mode" value={incomeMode}
          options={labelOptions({ cumulative: '累计收益', incremental: '本次新增收益' })}
          onChange={v => { setIncomeMode(v); onDirty?.(true) }} />}
        <motion.div key={kind + ':' + openingMode} className="trade-numbers"
          initial={{ opacity: 0.45 }} animate={{ opacity: 1 }} transition={TRANSITION_SWITCH}>
          {decimalFields.map(name => {
            const invalid = checked[fieldKey(name)] && raw(name).trim() && !parsed(name)
            const unit = name === 'quantity' ? product && shareUnit(product) : name === 'ratio' ? '倍' : currency
            return <label key={name} className={decimalFields.length === 2 && name === decimalFields[0] ? 'trade-wide' : ''}>
              <span className="trade-caption">{fieldLabel(name)}{name === 'fee' && <small>选填</small>}</span>
              <span className="trade-value">
                <input name={name} required={name !== 'fee'} inputMode="decimal" type={hidden ? 'password' : 'text'}
                  placeholder={placeholderFor(name)} title="最多 30 位整数和 24 位小数" autoComplete="off"
                  aria-invalid={!!invalid} aria-describedby={invalid ? fieldId + name : undefined}
                  onBlur={() => setChecked(prev => ({ ...prev, [fieldKey(name)]: true }))}
                  value={raw(name)} onChange={e => setField(name, e.target.value)} />
                {unit && <small>{unit}</small>}
              </span>
              {invalid && <small id={fieldId + name} className="error" role="alert">{
                !validDecimal.test(normalizeDecimal(raw(name))) ? '最多 30 位整数和 24 位小数' :
                  ['quantity', 'price', 'ratio'].includes(name) ? '请输入大于零的数值' : '数值不能为负'
              }</small>}
            </label>
          })}
          <Input name="date" label="业务日期" type="date" required value={date} min="1900-01-01" max={today()}
            onChange={e => { setDate(e.target.value); onDirty?.(true) }} />
        </motion.div>
        {hidden ? (
          trade?.note && !replaceHiddenNote ? (
            <div className="subpanel masked-note-box">
              <div className="split">
                <span>备注（选填） · 隐私模式下已隐藏（****），保存将保留原值</span>
                <button type="button" onClick={() => { setReplaceHiddenNote(true); setNote(''); onDirty?.(true) }}>替换备注</button>
              </div>
            </div>
          ) : (
            <div style={{ display: 'grid', gap: 6 }}>
              <Input name="note" label="备注（选填）" type="password" maxLength={500} value={note}
                placeholder="可选备注说明（隐私模式隐藏输入）"
                onChange={e => { setNote(e.target.value); onDirty?.(true) }} />
              {replaceHiddenNote && trade?.note && (
                <button type="button" className="link" style={{ justifySelf: 'start' }}
                  onClick={() => { setNote(trade.note ?? ''); setReplaceHiddenNote(false) }}>恢复原备注</button>
              )}
            </div>
          )
        ) : (
          <label>备注（选填）<textarea name="note" maxLength={500} value={note} placeholder="可记录交易原因、券商流水号等"
            onChange={e => { setNote(e.target.value); setReplaceHiddenNote(true); onDirty?.(true) }} /></label>
        )}
      </div>
      <aside ref={preview} tabIndex={-1} className="trade-preview" aria-label="录入预览" aria-live="polite">
        <div className="trade-preview-title">
          <TradeSymbol product={product} />
          <div className="trade-identity">
            <strong>{product?.name ?? (moneyOnly ? '请选择货币基金' : '请选择标的')}</strong>
            <small>{tradeLabels[kind]}{product && <> · {product.code} · {assetLabels[product.kind]}</>}</small>
          </div>
        </div>
        <div className="trade-total">
          <small>{totalLabels[kind]}{currency && kind !== 'split' && ' · ' + currency}</small>
          <strong>{total}</strong>
          {currency && currency !== 'CNY' && kind !== 'split' && <small>
            {fx == null ? '暂无业务日汇率' : <>
              {cash && !oversold && <>约合 {money(cash.times(fx).toFixed(), hidden)} · </>}
              业务日参考汇率 {numberText(fx, hidden, 4)}
            </>}
          </small>}
        </div>
        <dl>
          <div><dt>账户</dt><dd>{account ? account.platform + ' · ' + account.name : '—'}</dd></div>
          <div><dt>业务日期</dt><dd>{date || '—'}</dd></div>
          {decimalFields.includes('quantity') && <div><dt>{fieldLabel('quantity')}</dt><dd>{shares(quantity)}</dd></div>}
          {decimalFields.includes('price') && <div><dt>{fieldLabel('price')}</dt><dd>{face(price, Math.max(2, price?.decimalPlaces() ?? 0))}</dd></div>}
          {isMoney ? <>
            <div><dt>当前账面余额</dt><dd>{money(position?.market_value, hidden, currency)}</dd></div>
            <div><dt>已记累计收益</dt><dd>{money(position?.money_income, hidden, currency)}</dd></div>
            <div><dt>{fieldLabel('income')}</dt><dd>{face(parsed('income'))}</dd></div>
          </> : kind === 'split' ? <>
            <div><dt>拆股倍数</dt><dd>{numberText(ratio?.toFixed(), hidden)}</dd></div>
            <div><dt>调整后单位成本</dt><dd>{face(unitCost, 4)}</dd></div>
          </> : <>
            <div><dt>{isDividend ? '分红总额' : kind === 'opening' ? '期初成本' : '成交金额'}</dt><dd>{face(gross)}</dd></div>
            <div><dt>{fieldLabel('fee')}</dt><dd>{face(fee)}</dd></div>
          </>}
        </dl>
        <div className="trade-change">
          <span>{isMoney ? '余额变化' : kind === 'dividend' ? '当前持仓' : '持仓变化'}</span>
          {!current ? <small>保存后按业务日重算</small> : <strong>
            {isMoney ? money(position?.market_value, hidden, currency) : shares(before)}
            {kind !== 'dividend' && <><ArrowRight size={15} aria-hidden />{isMoney ? face(parsed('balance')) : shares(after)}</>}
          </strong>}
        </div>
      </aside>
    </div>
  </Form>
}
