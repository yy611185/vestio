import { AnimatePresence, motion } from 'motion/react'
import { useState } from 'react'
import { type Account, type Client, type Ledger, type Product, type Quote, ledgerPath, query } from './api'
import { money, numberText, today, errorText, exactPattern } from './format'
import { Input, Form, field } from './forms'
import { useResource } from './pages'
import { Status } from './portfolio'
import { Banner, Collapsible, EASE_EXIT, EASE_QUINT } from './motion-primitives'

type Props = { client: Client; accounts: Account[]; done: (s: string) => void; owner: boolean; version: number }
type Entry = { id: number; account_id: number; target_id?: number; product_id?: number; kind: string; currency: string;
  amount: string; received?: string; target_currency?: string; rate?: string; quantity?: string; date: string;
  recorded_at: string; origin: string; note: string }
type Check = Entry & { metric: string; actual: string; expected: string; difference: string; sources: (Quote & { label: string })[] }
type Pocket = { account_id: number; currency: string; amount: string; amount_cny: string | null; start: string; fx: Quote }
type Report = { balances: Pocket[]; entries: Entry[]; checks: Check[]; totals: { cash_cny: string | null; cash_income_cny: string | null } }
const kinds: Record<string, string> = { opening:'期初现金', deposit:'入金', withdrawal:'出金', transfer:'账户转账', exchange:'换汇',
  stock_transfer:'股票转仓', interest:'现金利息', fee:'独立费用', tax:'独立税费' }
const auto: Record<string, string> = { buy:'买入扣款', sell:'卖出到账', dividend:'净分红' }
const metrics: Record<string, string> = { cash:'现金余额', quantity:'持仓份额', cost:'剩余成本', market_value:'持仓市值', dividends:'累计净分红', net_assets_cny:'账户总资产（人民币）' }
const currencies = ['CNY','USD','HKD']
const options = (labels: Record<string, string>) => Object.entries(labels).map(([k, v]) => <option key={k} value={k}>{v}</option>)
const accountLabel = (a: Account) => a.platform + ' · ' + a.name + (a.archived ? '（已归档）' : '')
const accountOptions = (rows: Account[]) => rows.map(a => <option key={a.id} value={a.id}>{accountLabel(a)}</option>)

function EntryForm({ client, path, accounts, products, hidden, done, check }: Props & {
  path: string; products: Product[]; hidden: boolean; check: boolean
}) {
  const [id] = useState(() => crypto.randomUUID())
  const [kind, setKind] = useState(check ? 'cash' : 'opening')
  const [account, choose] = useState(String(accounts[0]?.id ?? ''))
  const [currency, setCurrency] = useState('CNY')
  const [instrument, pick] = useState('')
  const custody = kind === 'stock_transfer'
  const needsProduct = custody || (check && !['cash', 'net_assets_cny'].includes(kind))
  const paired = custody || kind === 'transfer'
  const product = products.find(p => String(p.id) === instrument)
  const ccy = needsProduct ? product?.currency : kind === 'net_assets_cny' ? 'CNY' : currency
  const amountField = (name: string, label: string) => <Input key={kind + name} name={name} label={label}
    type={hidden ? 'password' : 'text'} required inputMode="decimal" pattern={exactPattern} maxLength={56} />
  if (!accounts.length) return <p>请在设置中添加或恢复投资账户。</p>
  return <Form label={check ? '计算差额并保存' : '保存流水'} onSave={async data => {
    const body: Record<string, unknown> = { date: field(data,'date'), account_id: Number(account), currency: ccy, note: field(data,'note') }
    body[check ? 'metric' : 'kind'] = kind
    if (needsProduct) body.product_id = Number(instrument)
    if (paired) body.target_id = Number(field(data,'target'))
    for (const k of ['actual','quantity','amount','received','target_currency']) if (data.has(k)) body[k] = field(data,k)
    await client.request(path + (check ? '/checks' : '/funds') + '?request_id=' + id, 'POST', body)
    done(check ? '对账结果已保存' : '资金流水已保存')
  }}>
    <div className="entry-grid">
      <label>{check ? '核对项目' : '变动类型'}<select value={kind} onChange={e => { setKind(e.target.value); pick('') }}>{options(check ? metrics : kinds)}</select></label>
      <Input label="业务日期" name="date" required type="date" defaultValue={today()} max={today()} min="1900-01-01" />
      <label>{paired ? '转出账户' : '投资账户'}<select value={account} required onChange={e => choose(e.target.value)}>{accountOptions(accounts)}</select></label>
      {paired && <label>转入账户<select name="target" required><option value="">请选择账户</option>{accountOptions(accounts.filter(a => String(a.id) !== account))}</select></label>}
      {needsProduct ? <label>标的<select value={instrument} onChange={e => pick(e.target.value)} required><option value="">请选择标的</option>
        {products.filter(p => !custody || p.kind.endsWith('_stock')).map(p => <option key={p.id} value={p.id}>{p.code} · {p.name}</option>)}</select></label> :
        kind !== 'net_assets_cny' && <label>{kind === 'exchange' ? '付出币种' : '币种'}<select value={currency} onChange={e => setCurrency(e.target.value)}>{currencies.map(c => <option key={c}>{c}</option>)}</select></label>}
      {amountField(check ? 'actual' : custody ? 'quantity' : 'amount', (check ? '对账单数值' : custody ? '转仓股数' : kind === 'exchange' ? '实际付出' : '金额') +
        (custody || kind === 'quantity' ? '' : ' ' + (ccy ?? '')))}
      {kind === 'exchange' && <><label>到账币种<select name="target_currency">{currencies.filter(c => c !== currency).map(c => <option key={c}>{c}</option>)}</select></label>
        {amountField('received','实际到账')}</>}
      <Input label="备注（选填）" name="note" maxLength={500} type={hidden ? 'password' : 'text'} />
    </div>
    <small>{check ? '差额为对账单数值减去系统日末数值。保存结果不会调整持仓。' : custody ? '转仓保留原批次和成本，不产生卖出收益。' : '现金从期初或第一笔资金流水当日开始统计，自动计入买卖净额和现金分红。费用和税费只记未计入交易的部分。'}</small>
  </Form>
}

export function MoneyDesk(props: Props & { path: string; products: Product[]; hidden: boolean }) {
  const { client, path, accounts, owner, version, hidden, products, done } = props
  const { data, error } = useResource<Report>(client, path ? path + '/funds' : null, version)
  const [mode, setMode] = useState<'none'|'funds'|'checks'>('none')
  const [notice, notify] = useState('')
  const account = (id: number) => { const a = accounts.find(a => a.id === id); return a ? accountLabel(a) : '#' + id }
  const product = (id?: number) => products.find(p => p.id === id)?.code
  const finish = (s: string) => { setMode('none'); notify(''); done(s) }
  if (!data) return <p role="status">{error || '正在读取资金记录…'}</p>
  return <>
    <section className="panel">
      <div className="split"><div><small>现金合计 · 人民币</small><h2>{money(data.totals.cash_cny, hidden)}</h2></div>
        <div><small>利息减独立费用及税费</small><h2>{money(data.totals.cash_income_cny, hidden)}</h2></div></div>
      {data.balances.map(b => <div className="fund-line" key={b.account_id+b.currency}>
        <div>{account(b.account_id)}<small>自 {b.start} 起 · {b.currency} <Status quote={b.fx} /></small></div>
        <div>{money(b.amount,hidden,b.currency)}<small>折合 {money(b.amount_cny,hidden)}</small></div>
      </div>)}
      <small>总盈亏包含利息并扣除独立费用和税费，未计入现金汇兑损益。</small>
      {!data.balances.length && <p>尚未启用现金统计。按账户和币种录入日初余额后，系统会自动结算当日及之后的交易。</p>}
      {owner && <div className="actions">
        <button className="primary" onClick={() => setMode('funds')}>记录资金或转仓</button>
        <button onClick={() => setMode('checks')}>新建对账</button>
        {mode !== 'none' && <button onClick={() => setMode('none')}>取消</button>}
      </div>}
      <AnimatePresence initial={false}>
        {owner && mode !== 'none' && (
          <motion.div
            key={mode}
            initial={{ height: 0, opacity: 0 }}
            animate={{ height: 'auto', opacity: 1, transition: { duration: 0.22, ease: EASE_QUINT } }}
            exit={{ height: 0, opacity: 0, transition: { duration: 0.15, ease: EASE_EXIT } }}
            style={{ overflow: 'hidden' }}
          >
            <EntryForm {...props} accounts={accounts.filter(a => !a.archived)} check={mode === 'checks'} done={finish} />
          </motion.div>
        )}
      </AnimatePresence>
    </section>
    {notice && <Banner tone="error" role="alert">{notice}</Banner>}
    <section className="panel"><h2>对账中心</h2>
      <small>对账结果保留核对当时的日末数值。补录或更正流水后，请重新对账。</small>
      {data.checks.length === 0 && <small>暂无对账记录</small>}
      {data.checks.map(r => {
        const fmt = (v: string) => r.metric === 'quantity' ? numberText(v, hidden) : money(v,hidden,r.currency)
        return <div className="fund-line" key={r.id}><div>{account(r.account_id)} · {product(r.product_id)} {metrics[r.metric]}
          <small>{r.date} · 系统 {fmt(r.expected)} · 对账单 {fmt(r.actual)} {!hidden && r.note}</small>
          {!!r.sources?.length && (
            <Collapsible title={`估值依据 · ${r.sources.some(q => q.status === 'stale_fallback') ? '含沿用数据' : '当日数据'}`}>
              {r.sources.map(q => <small key={q.label}>{q.label} · {q.source} · {numberText(q.value,hidden,6)} <Status quote={q} />
                <br/>所属 {q.as_of ?? q.business_date} · 获取 {q.fetched_at}</small>)}
            </Collapsible>
          )}</div>
          <strong>{!hidden && /^-?0(\.0+)?$/.test(r.difference) ? '一致' : '差额 ' + (hidden ? '****' : r.difference + (r.metric === 'quantity' ? ' 份' : ' '+r.currency))}</strong></div>
      })}
    </section>
    <section className="panel"><h2>资金与转仓记录</h2>
      {!data.entries.length && <small>暂无流水</small>}
      {data.entries.map(r => <div className="fund-line" key={r.origin+r.id}>
        <div>{kinds[r.kind] ?? auto[r.kind]} · {account(r.account_id)}{r.target_id && ' → ' + account(r.target_id)}
          <small>{r.date} · {product(r.product_id)} {r.origin === 'trade' ? '交易联动' : '手工记录'} {!hidden && r.note}</small></div>
        <div>{r.kind === 'stock_transfer' ? numberText(r.quantity,hidden)+' 股' : money(r.amount,hidden,r.currency)}
          {r.received && <small>到账 {money(r.received,hidden,r.target_currency)} · 汇率 {numberText(r.rate,hidden,6)}</small>}
          {owner && r.origin === 'manual' && <button className="link danger" onClick={async () => {
            if (!confirm('撤销这笔记录并重新计算余额和持仓？')) return
            try { await client.request(path+'/funds/'+r.id+query({ revision:r.recorded_at }), 'DELETE'); finish('已撤销流水') }
            catch (e) { notify(errorText(e)) }
          }}>撤销</button>}
        </div>
      </div>)}
    </section>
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
  const account = accounts.find(a => String(a.id) === source)
  const book = !source
  const others = ledgers.filter(l => l.id !== ledger?.id && l.role === 'owner')
  const entity = book ? '账本' : '账户'
  async function act(id: number, action: string, name?: string) {
    if (busy) return
    const label = book ? ledger?.name : account?.name
    const choice = book ? others.find(l => l.id === Number(target))?.name : accounts.find(a => a.id === Number(target))?.name
    const prompts: Record<string,string> = {
      archive: '归档“'+label+'”？' + (book ? '将撤销此账本全部共享和邀请，并移出家庭汇总。' : '历史资产仍计入总览，暂停新增流水。'),
      merge: '将“'+label+'”合并至“'+choice+'”？原'+entity+'将移除，按历史顺序重算持仓。这项操作无法撤销。',
      delete: '永久移除空'+entity+'“'+label+'”？',
    }
    if (prompts[action] && !confirm(prompts[action])) return
    lock(true)
    try {
      await client.request(ledgerPath(id)+(book || id !== ledger?.id ? '' : '/accounts/'+source)+'/manage','POST',
        { action, name, target_id: action === 'merge' ? Number(target) : undefined })
      if (book && ['archive','delete','merge'].includes(action)) selectLedger(action === 'merge' ? Number(target) : others[0].id)
      setSource(''); setTarget(''); notify(''); done('账本与账户已更新')
    } catch(e) { notify(errorText(e)) } finally { lock(false) }
  }
  return <>
    {owner && ledger && <div className="settings">
      <label>管理对象<select value={source} onChange={e => {setSource(e.target.value); setTarget(''); notify('')}}>
        <option value="">当前账本 · {ledger.name}</option>
        {accounts.map(a => <option key={a.id} value={a.id}>{accountLabel(a)} #{a.id}</option>)}
      </select></label>
      {account && <Form key={account.id} label="保存账户" onSave={async data => {
          await client.request(ledgerPath(ledger.id) + '/accounts/' + account.id, 'PUT', { platform: field(data, 'platform'), name: field(data, 'name') })
          done('账户资料已更新')
        }}>
          <Input label="平台" name="platform" defaultValue={account.platform} required maxLength={120} />
          <Input label="账户名称" name="name" defaultValue={account.name} required maxLength={120} />
        </Form>}
      {book && <Form key={ledger.id} label="保存账本名称" onSave={async form => act(ledger.id, 'rename',field(form,'name'))}>
        <Input name="name" label="账本名称" required defaultValue={ledger.name} maxLength={120}/>
      </Form>}
      <div className="actions">
        <button disabled={busy} onClick={() => act(ledger.id,account?.archived?'restore':'archive')}>{account?.archived?'恢复':'归档'}{entity}</button>
        <button className="danger" disabled={busy} onClick={() => act(ledger.id,'delete')}>删除空{entity}</button>
      </div>
      <Collapsible title={`合并${entity}`}>
        <label>合并至<select value={target} onChange={e=>setTarget(e.target.value)}>
          <option value="">请选择目标{entity}</option>
          {book ? others.map(l=><option key={l.id} value={l.id}>{l.name}</option>) : accountOptions(accounts.filter(a=>!a.archived && a.id!==account?.id))}
        </select></label>
        <button className="danger" disabled={busy || !target} onClick={() => act(ledger.id,'merge')}>确认合并</button>
      </Collapsible>
    </div>}
    {archived.error && <Banner tone="error" role="alert">{archived.error}</Banner>}
    {archived.data?.map(l=><div key={l.id} className="split"><span>{l.name} · 已归档</span><button disabled={busy} onClick={()=>act(l.id,'restore')}>恢复账本</button></div>)}
    {message && <Banner tone="error" role="alert">{message}</Banner>}
  </>
}
