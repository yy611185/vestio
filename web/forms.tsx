import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { query, type Account, type Client, type DecimalField, type Ledger, type Portfolio, type Product, type Trade, type TradeInput, type TradeKind } from './api'
import { assetLabels, errorText, Exact, exactPattern, money, numberText, today, tradeLabels } from './format'
import { Banner } from './motion-primitives'

export function Form({ onSave, children, label = '保存' }: {
  onSave: (data: FormData) => Promise<void>; children: ReactNode; label?: string
}) {
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const data = new FormData(event.currentTarget)
    setBusy(true)
    setError('')
    try { await onSave(data) } catch (failure) { setError(errorText(failure)) }
    finally { setBusy(false) }
  }
  return <form onSubmit={submit}><fieldset disabled={busy}>
    {children}
    {error && <Banner tone="error" role="alert">{error}</Banner>}
    <button className="primary" type="submit">{busy ? '处理中…' : label}</button>
  </fieldset></form>
}
export const field = (data: FormData, name: string) => String(data.get(name) ?? '').trim()
export function Input({ name, label, ...props }: React.ComponentProps<'input'> & { name: string; label: string }) {
  return <label>{label}<input name={name} {...props} /></label>
}
export function AccountSelect({ accounts, all, value, onChange }: {
  accounts: Account[]; all?: boolean; value: string; onChange: (value: string) => void
}) {
  return <label>投资账户<select required={!all} name="account_id" value={value} onChange={e => onChange(e.target.value)}>
    <option value="">{all ? '全部账户' : '请选择账户'}</option>
    {accounts.map(a => <option key={a.id} value={a.id}>{a.name} · {a.platform}</option>)}
  </select></label>
}
export function Maintenance({ client, path, mode, onDone }: {
  client: Client; path: string; mode: 'account' | 'product' | 'ledger'; onDone: (ledgerId?: number) => void
}) {
  const [kind, setKind] = useState('us_stock')
  return <Form onSave={async data => {
    const name = field(data, 'name')
    if (mode === 'ledger') {
      const ledger = await client.request<Ledger>('/ledgers', 'POST', { name })
      onDone(ledger.id)
      return
    }
    if (mode === 'account') await client.request(path + '/accounts', 'POST', { name, platform: field(data, 'platform') })
    if (mode === 'product') await client.request(path + '/products', 'POST', {
      name, kind, code: field(data, 'code').toUpperCase(), market: kind === 'hk_stock' ? 'HK' : kind === 'us_stock' ? field(data, 'market').toUpperCase() : 'FUND',
      currency: kind === 'hk_stock' ? 'HKD' : kind === 'us_stock' ? 'USD' : 'CNY',
    })
    onDone()
  }}>
    <Input name="name" label={mode === 'ledger' ? '账本名称' : mode === 'account' ? '账户名称' : '标的名称'} required maxLength={120} />
    {mode === 'account' && <Input name="platform" label="平台" required maxLength={120} placeholder="例如 长桥证券" />}
    {mode === 'product' && <>
      <label>资产类别<select value={kind} onChange={e => setKind(e.target.value)}>
        {Object.entries(assetLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
      </select></label>
      {kind === 'us_stock' && <Input name="market" label="证券市场" defaultValue="NASDAQ" required pattern={'[A-Za-z0-9._\\-]+'} maxLength={24} />}
      <Input key={kind} name="code" label={kind === 'hk_stock' ? '港股代码（00700 或 0700.HK）' : kind === 'us_stock' ? '证券代码' : '六位基金份额代码'} required
        pattern={kind === 'hk_stock' ? '[0-9]{1,5}([.][Hh][Kk])?' : kind === 'us_stock' ? '[A-Za-z0-9._\\-]+' : '[0-9]{6}'} maxLength={kind === 'us_stock' ? 40 : kind === 'hk_stock' ? 8 : 6} />
      <p className="muted">{kind === 'us_stock' ? '原币 USD' : kind === 'hk_stock' ? 'HK 市场 · 原币 HKD' : 'FUND 市场 · 原币 CNY'}</p>
    </>}
  </Form>
}

const labels: Record<DecimalField, string> = {
  quantity: '份额', price: '成交单价', amount: '金额', fee: '费用', ratio: '拆股倍数', balance: '平台余额', income: '收益',
}
const fields: Record<TradeKind, DecimalField[]> = {
  opening: ['quantity', 'amount', 'fee'], buy: ['quantity', 'price', 'fee'], sell: ['quantity', 'price', 'fee'],
  dividend: ['amount', 'fee'], reinvest: ['amount', 'quantity', 'fee'], split: ['ratio'], money_update: ['balance', 'income'],
}
const allowed = (product?: Product) => (Object.keys(fields) as TradeKind[]).filter(kind =>
  product?.kind === 'money' ? kind === 'money_update' : kind !== 'money_update' && (kind !== 'split' || product?.kind === 'us_stock' || product?.kind === 'hk_stock'))
export interface TradeSeed { productId?: number; accountId?: number; trade?: Trade; kind?: TradeKind }
const validDecimal = new RegExp('^' + exactPattern + '$')
const previewHints: Record<TradeKind, string> = {
  opening: '期初份额和成本将记为后续交易的成本起点。',
  buy: '买入费用计入成本。',
  sell: '卖出费用从收入扣除。股票按 FIFO 消耗最早批次。',
  dividend: '税费从分红总额扣除。',
  reinvest: '净分红会同时计入分红收益和新增份额的成本。',
  split: '拆股调整份额和单位成本，持仓总成本保持不变。',
  money_update: '请填写平台实际余额。万份收益与七日年化供参考。',
}
export function TradeForm({ client, path, accounts, products, seed, report, hidden, onDone }: {
  client: Client; path: string; accounts: Account[]; products: Product[]; seed: TradeSeed;
  report: Portfolio; hidden: boolean; onDone: () => void
}) {
  const { trade } = seed
  const [requestId] = useState(() => crypto.randomUUID())
  const [accountId, setAccountId] = useState(String(trade?.account_id ?? seed.accountId ?? (accounts.length === 1 ? accounts[0].id : '')))
  const [productId, setProductId] = useState(String(trade?.product_id ?? seed.productId ?? ''))
  const product = products.find(row => String(row.id) === productId)
  const types = allowed(product)
  const [selectedKind, setKind] = useState<TradeKind>(trade?.kind ?? seed.kind ?? 'buy')
  const kind = types.includes(selectedKind) ? selectedKind : types[0]
  const [openingMode, setOpeningMode] = useState(trade?.price != null ? 'price' : 'amount')
  const decimalFields = fields[kind].map(name => kind === 'opening' && name === 'amount' && openingMode === 'price' ? 'price' : name)
  const [date, setDate] = useState(trade?.date ?? today())
  const [inputs, setInputs] = useState<Record<string, string>>({})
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
  const raw = (name: DecimalField) => inputs[kind + name] ?? (trade?.kind === kind ? trade[name] ?? '' : '')
  const parsed = (name: DecimalField) => validDecimal.test(raw(name)) ? new Exact(raw(name)) : null
  const quantity = parsed('quantity')
  const price = parsed('price')
  const amount = parsed('amount')
  const fee = parsed('fee') ?? new Exact(0)
  const cash = kind === 'buy' ? quantity && price && quantity.times(price).plus(fee) :
    kind === 'sell' ? quantity && price && quantity.times(price).minus(fee) :
    kind === 'dividend' || kind === 'reinvest' ? amount?.minus(fee) ?? null :
    kind === 'opening' ? (openingMode === 'amount' ? amount : quantity && price && quantity.times(price))?.plus(fee) ?? null : null
  const fx = product?.currency === 'CNY' ? '1' : date === today() ? (product?.currency === 'HKD' ? report.hkd_cny : report.usd_cny)?.value : historicFx?.key === historicKey ? historicFx?.value :
    date === trade?.date && trade.currency === product?.currency ? trade.fx_rate : null
  const position = report.positions.find(row => String(row.product_id) === productId)?.accounts.find(row => String(row.account_id) === accountId)
  const ratio = parsed('ratio')
  const splitPreview = kind === 'split' && !trade && date === today() && ratio?.gt(0) && position?.quantity != null
    ? { shares: new Exact(position.quantity).times(ratio), unit: position.average_cost == null ? null : new Exact(position.average_cost).div(ratio) } : null
  return <Form label={trade ? '保存更正' : '保存交易'} onSave={async data => {
    const payload: TradeInput = { account_id: Number(accountId), product_id: Number(productId), kind,
      date: field(data, 'date'), note: field(data, 'note') }
    for (const name of decimalFields) {
      const value = field(data, name)
      if (!value && name === 'fee') continue
      if (!validDecimal.test(value)) throw new Error(labels[name] + '须为十进制数字，最多 30 位整数及 24 位小数')
      const decimal = new Exact(value)
      if (['quantity', 'ratio', 'price'].includes(name) && !decimal.gt(0)) throw new Error(labels[name] + '须大于零')
      if (name !== 'income' && decimal.lt(0)) throw new Error(labels[name] + '须大于等于零')
      payload[name] = value
    }
    if (kind === 'money_update') payload.income_mode = field(data, 'income_mode') === 'incremental' ? 'incremental' : 'cumulative'
    if (['dividend', 'reinvest'].includes(kind) && new Exact(payload.fee ?? '0').gt(payload.amount!)) throw new Error('税费不能超过分红')
    await client.request(path + '/trades' + (trade ? '/' + trade.id + query({ revision: trade.recorded_at }) : '?request_id=' + requestId), trade ? 'PUT' : 'POST', payload)
    onDone()
  }}>
    {(!accounts.length || !products.length) && <Banner tone="info">请先创建投资账户并登记标的。</Banner>}
    <AccountSelect accounts={accounts} value={accountId} onChange={setAccountId} />
    <label>标的<select name="product_id" required value={productId} onChange={e => setProductId(e.target.value)}>
      <option value="">请选择标的</option>
      {products.map(row => <option key={row.id} value={row.id}>{row.name} · {row.code}</option>)}
    </select></label>
    <div className="actions" role="group" aria-label="交易类型">
      {types.map(type => <button type="button" key={type} aria-pressed={type === kind} onClick={() => setKind(type)}>{tradeLabels[type]}</button>)}
    </div>
    <Input name="date" label="业务日期" type="date" required value={date} onChange={e => setDate(e.target.value)} max={today()} />
    {product && <p className="muted">交易原币 {product.currency}</p>}
    {kind === 'opening' && <label>期初成本口径<select value={openingMode} onChange={e => setOpeningMode(e.target.value)}>
      <option value="amount">总成本</option><option value="price">持仓均价</option>
    </select></label>}
    <div className="form-row">
      {decimalFields.map(name => <Input key={kind + name} name={name}
        label={kind === 'opening' && name === 'amount' ? '总成本' : kind === 'opening' && name === 'price' ? '持仓均价' :
          name === 'amount' ? '分红总额' : name === 'fee' && ['dividend', 'reinvest'].includes(kind) ? '税费（选填）' : labels[name] + (name === 'fee' ? '（选填）' : '')}
        required={name !== 'fee'} inputMode="decimal" type={hidden ? 'password' : 'text'} pattern={exactPattern} maxLength={56}
        title="最多 30 位整数和 24 位小数" value={raw(name)} onChange={e => setInputs({ ...inputs, [kind + name]: e.target.value })} />)}
    </div>
    {kind === 'money_update' && <label>收益录入口径<select name="income_mode" defaultValue={trade?.income_mode ?? 'cumulative'}>
      <option value="cumulative">累计收益</option><option value="incremental">本次新增收益</option>
    </select></label>}
    <section className="subpanel" aria-label="录入预览">
      <p>{previewHints[kind]}</p>
      {product && cash != null && <>
        <p>{kind === 'sell' ? '原币净收入' : kind === 'dividend' || kind === 'reinvest' ? '原币净分红' : '原币总成本'} {money(cash.toFixed(), hidden, product.currency)}</p>
        {product.currency !== 'CNY' && <p>{fx != null ? <>人民币折算 {money(cash.times(fx).toFixed(), hidden)}（业务日参考汇率 {numberText(fx, hidden, 4)}）</> : '暂无可用于预览的业务日汇率，保存后查看服务端折算结果。'}</p>}
      </>}
      {splitPreview && <p>调整后份额 {numberText(splitPreview.shares.toFixed(), hidden)}，原币单位成本 {money(splitPreview.unit?.toFixed(), hidden, product?.currency, false, 4)}</p>}
    </section>
    {trade && <Banner tone="info">保存后，服务端会从受影响的业务日起重算成本批次、盈亏和每日快照。</Banner>}
    <label>备注（选填）<textarea name="note" maxLength={500} defaultValue={trade?.note} /></label>
  </Form>
}
