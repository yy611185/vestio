import { AssetTag } from './portfolio'
import { ComboboxInput, CustomSelect, labelOptions } from './select'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useId, useState, type FormEvent, type ReactNode } from 'react'
import { query, type Account, type Client, type DecimalField, type Ledger, type Portfolio, type Product, type Trade, type TradeInput, type TradeKind } from './api'
import { assetLabels, errorText, Exact, exactPattern, money, normalizeDecimal, numberText, today, tradeLabels } from './format'
import { AppIcon } from './icons'
import { Banner, ExpandSection, PillStrip, TRANSITION_SWITCH } from './motion-primitives'

export function Form({ onSave, onBusy, children, footerHint, label = '保存', variant = 'primary' }: {
  onBusy?: (busy: boolean) => void
  footerHint?: string
  onSave: (data: FormData) => Promise<void>; children: ReactNode; label?: string; variant?: 'primary' | 'danger'
}) {
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const data = new FormData(event.currentTarget)
    setBusy(true)
    onBusy?.(true)
    setError('')
    try { await onSave(data) } catch (failure) { setError(errorText(failure)) }
    finally { setBusy(false); onBusy?.(false) }
  }
  const id = useId()
  const action = <button form={id} disabled={busy} className={(variant === 'danger' ? 'danger-primary' : 'primary') + ' icon-btn'} type="submit">
    {busy && <AppIcon name="refresh" tier="xs" className="spin" />}
    <span>{busy ? '处理中…' : label}</span>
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
      {error ? <span className="error" role="alert">{error}</span> : <span>{footerHint}</span>}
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
      ...accounts.map(a => ({ value: String(a.id), label: a.name + ' · ' + a.platform }))]} />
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
const allowed = (product?: Product) => (Object.keys(fields) as TradeKind[]).filter(kind =>
  product?.kind === 'money' ? kind === 'money_update' : kind !== 'money_update' && (kind !== 'split' || product?.kind === 'us_stock' || product?.kind === 'hk_stock'))
export interface TradeSeed { productId?: number; accountId?: number; trade?: Trade; kind?: TradeKind }
const validDecimal = new RegExp('^' + exactPattern + '$')
const previewHints: Record<TradeKind, string> = {
  opening: '期初份额和成本将记为后续交易的成本起点。',
  buy: '买入费用计入持仓成本。',
  sell: '卖出费用从收入扣除。股票按 FIFO 消耗最早批次。',
  dividend: '税费从分红总额扣除。',
  reinvest: '净分红会同时计入分红收益和新增份额的成本。',
  split: '拆股调整份额和单位成本，持仓总成本保持不变。',
  money_update: '请填写平台实际余额。万份收益与七日年化供参考。',
}
export function TradeForm({ client, path, accounts, products, seed, report, hidden, onBusy, onDirty, onDone }: {
  client: Client; path: string; accounts: Account[]; products: Product[]; seed: TradeSeed;
  report: Portfolio; hidden: boolean; onBusy?: (busy: boolean) => void; onDirty?: (dirty: boolean) => void; onDone: () => void
}) {
  const { trade } = seed
  const [requestId] = useState(() => crypto.randomUUID())
  const initialAccount = trade?.account_id ?? seed.accountId
  const unavailable = initialAccount != null && !accounts.some(a => a.id === initialAccount)
  const initialProduct = trade?.product_id ?? seed.productId ?? (products.length === 1 ? products[0].id : undefined)
  const findOnlyHoldingAccount = (pid: string) => {
    const activeIds = new Set(accounts.map(a => a.id))
    const rows = report.positions.find(row => String(row.product_id) === pid)?.accounts.filter(a => activeIds.has(a.account_id)) ?? []
    return rows.length === 1 ? String(rows[0].account_id) : ''
  }
  const [productId, setProductId] = useState(initialProduct != null ? String(initialProduct) : '')
  const [accountId, setAccountId] = useState(() => {
    if (unavailable) return ''
    if (initialAccount != null) return String(initialAccount)
    if (initialProduct != null) {
      const matched = findOnlyHoldingAccount(String(initialProduct))
      if (matched) return matched
    }
    return accounts.length === 1 ? String(accounts[0].id) : ''
  })
  const product = products.find(row => String(row.id) === productId)
  const types = allowed(product)
  const [selectedKind, setKind] = useState<TradeKind>(trade?.kind ?? seed.kind ?? 'buy')
  const kind = types.includes(selectedKind) ? selectedKind : types[0]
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
  const raw = (name: DecimalField) => inputs[kind + name] ?? (trade?.kind === kind ? trade[name] ?? '' : '')
  const parsed = (name: DecimalField) => {
    const clean = normalizeDecimal(raw(name))
    return validDecimal.test(clean) ? new Exact(clean) : null
  }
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
  const handleProductChange = (nextProductId: string) => {
    setProductId(nextProductId)
    onDirty?.(true)
    if (!unavailable && (!accountId || ['sell', 'dividend', 'reinvest', 'split', 'money_update'].includes(kind))) {
      const matched = findOnlyHoldingAccount(nextProductId)
      if (matched) setAccountId(matched)
    }
  }
  const placeholderFor = (name: DecimalField) => {
    if (name === 'fee') return '0，可留空'
    if (name === 'ratio') return '如 1 拆 4 填 4'
    if (name === 'balance') return '请输入平台实际余额'
    if (name === 'income') return '可填正负收益'
    return '支持粘贴含逗号数字'
  }
  return <Form footerHint={trade ? undefined : !accountId || !product ? '请选择投资账户和标的' : '以业务日为准核算收益'}
    onBusy={onBusy} label={trade ? '保存更正' : '保存交易'} onSave={async data => {
    const payload: TradeInput = { account_id: Number(accountId), product_id: Number(productId), kind,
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
    await client.request(path + '/trades' + (trade ? '/' + trade.id + query({ revision: trade.recorded_at }) : '?request_id=' + requestId), trade ? 'PUT' : 'POST', payload)
    onDirty?.(false)
    onDone()
  }}>
    {unavailable && !accountId ? <Banner tone="warn">原账户已归档或不可用。请恢复原账户或明确选择其他账户。</Banner>
      : (!accounts.length || !products.length) && <Banner tone="info">请先创建或恢复投资账户并登记标的。</Banner>}
    <div className="form-row">
      <AccountSelect accounts={accounts} value={accountId} onChange={v => { setAccountId(v); onDirty?.(true) }} />
      <CustomSelect label="标的" name="product_id" required value={productId} onChange={handleProductChange}
        options={[{ value: '', label: '请选择标的' }, ...products.map(row => ({ value: String(row.id), label: row.name + ' · ' + row.code }))]} />
    </div>
    <PillStrip
      role="group"
      ariaLabel="交易类型"
      value={kind}
      onChange={type => { setKind(type); onDirty?.(true) }}
      options={types.map(type => ({ value: type, label: tradeLabels[type] }))}
    />
    {product && <p className="muted">交易原币 {product.currency}{kind === 'sell' && position?.quantity != null && !trade && (
      <> · 当前可用 {numberText(position.quantity, hidden)} 份 <button type="button" className="quick-chip" onClick={() => {
        setInputs(prev => ({ ...prev, [kind + 'quantity']: position.quantity! }))
        onDirty?.(true)
      }}>全部卖出</button></>
    )}{kind === 'money_update' && position && !trade && (
      <> · 当前账面余额 {money(position.market_value, hidden, product.currency)} · 累计收益 {money(position.money_income, hidden, product.currency)}</>
    )}</p>}
    <ExpandSection open={kind === 'opening'}>
      <CustomSelect label="期初成本口径" value={openingMode} onChange={next => { setOpeningMode(next); onDirty?.(true) }}
        options={labelOptions({ amount: '总成本', price: '持仓均价' })} />
    </ExpandSection>
    <motion.div key={kind + ':' + openingMode} className="form-row" initial={{ opacity: 0.45 }} animate={{ opacity: 1 }} transition={TRANSITION_SWITCH}>
      <Input name="date" label="业务日期" type="date" required value={date} onChange={e => { setDate(e.target.value); onDirty?.(true) }} max={today()} />
      {decimalFields.map(name => <Input key={kind + name} name={name}
        label={kind === 'opening' && name === 'amount' ? '总成本' : kind === 'opening' && name === 'price' ? '持仓均价' :
          name === 'amount' ? '分红总额' : name === 'fee' && ['dividend', 'reinvest'].includes(kind) ? '税费（选填）' : labels[name] + (name === 'fee' ? '（选填）' : '')}
        required={name !== 'fee'} inputMode="decimal" type={hidden ? 'password' : 'text'}
        placeholder={placeholderFor(name)}
        title="最多 30 位整数和 24 位小数" value={raw(name)} onChange={e => { setInputs({ ...inputs, [kind + name]: e.target.value }); onDirty?.(true) }} />)}
    </motion.div>
    <ExpandSection open={kind === 'money_update'}>
      <CustomSelect label="收益录入口径" name="income_mode" defaultValue={trade?.income_mode ?? 'cumulative'}
        options={labelOptions({ cumulative: '累计收益', incremental: '本次新增收益' })} onChange={() => onDirty?.(true)} />
    </ExpandSection>
    <section className="subpanel" aria-label="录入预览">
      <p>{previewHints[kind]}</p>
      <ExpandSection open={Boolean(product && cash != null)}>
        {product && cash != null && <div style={{ display: 'grid', gap: 6 }}>
          <p>{kind === 'sell' ? '原币净收入' : kind === 'dividend' || kind === 'reinvest' ? '原币净分红' : '原币总成本'} {money(cash.toFixed(), hidden, product.currency)}</p>
          {product.currency !== 'CNY' && <p>{fx != null ? <>人民币折算 {money(cash.times(fx).toFixed(), hidden)}（业务日参考汇率 {numberText(fx, hidden, 4)}）</> : '暂无可用于预览的业务日汇率，保存后查看服务端折算结果。'}</p>}
        </div>}
      </ExpandSection>
      <ExpandSection open={Boolean(splitPreview)}>
        {splitPreview && <p>调整后份额 {numberText(splitPreview.shares.toFixed(), hidden)}，原币单位成本 {money(splitPreview.unit?.toFixed(), hidden, product?.currency, false, 4)}</p>}
      </ExpandSection>
    </section>
    {trade && <Banner tone="info">保存后，服务端会从受影响的业务日起重算成本批次、盈亏和每日快照。</Banner>}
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
  </Form>
}
