export type AppRelease = { version: string; released_at: string; notes: string }
export type AppReleases = { server_version: string; latest: AppRelease | null; history: AppRelease[] }

export type Role = 'owner' | 'viewer'
export interface Ledger { id: number; owner_id: number; name: string; role: Role }
export interface Account { archived?: number; id: number; ledger_id: number; name: string; platform: string }
export type AssetKind = 'us_stock' | 'hk_stock' | 'fund' | 'qdii' | 'money'
export interface Product { id: number; market: string; code: string; name: string; kind: AssetKind; currency: string }
export interface Auth { access_token: string; username: string; user_id: number }
export interface Grant { user_id: number; username: string; role: Role }
export interface Invite { invite: string; expires: string }
export type Amount = string | null
export interface ProductChartEvent {
  trade_id: number; kind: Exclude<TradeKind, 'money_update'> | 'transfer_in' | 'transfer_out'
  account_id: number; account_name: string
  quantity: Amount; price: Amount; amount: Amount; fee: Amount; ratio: Amount
}
export interface ProductChartPoint {
  date: string; price: Amount; avg_cost: Amount; pnl_cny: Amount; gain_cny: Amount
  pnl: Amount; quantity: string; stale: boolean; events: ProductChartEvent[]
}
export interface ProductChartAccount {
  account_id: number; ledger_id: number; account_name: string; platform: string; closed: boolean
}
export interface ProductChartResponse {
  product: Omit<Product, 'id'> & {
    product_id: number; closed: boolean; first_trade_date: string | null; closed_date: string | null
    last_quote_date: string | null; split_adjusted: boolean; post_close_tracking: boolean
  }
  accounts: ProductChartAccount[]
  points: ProductChartPoint[]
}
export interface Quote {
  value: Amount; currency: string | null; source: string | null; as_of?: string | null
  business_date?: string | null; session?: string | null; fetched_at?: string | null
  status: string; annualized?: Amount; split_factor?: string; raw_value?: string
}
export interface Balances {
  trade_count?: number; last_trade_date?: string | null
  transfer_count?: number; last_transfer_date?: string | null
  quantity: Amount; cost: Amount; market_value: Amount; realized: Amount; unrealized: Amount
  dividends: Amount; total_pnl: Amount; cost_cny: Amount; market_value_cny: Amount
  realized_cny: Amount; unrealized_cny: Amount; dividends_cny: Amount; total_pnl_cny: Amount
}
export type TradeKind = 'opening' | 'buy' | 'sell' | 'dividend' | 'reinvest' | 'split' | 'money_update'
export type DecimalField = 'quantity' | 'price' | 'amount' | 'fee' | 'ratio' | 'balance' | 'income'
export type TradeInput = Partial<Record<DecimalField, string>> & {
  account_id: number; product_id: number; date: string; kind: TradeKind
  income_mode?: 'cumulative' | 'incremental'; note: string
}
export type Trade = Omit<TradeInput, DecimalField> & Record<DecimalField, Amount> & {
  id: number; currency: string; recorded_at: string; fx_rate: Amount
  business_fx: Quote; cash: Amount; cash_cny: Amount; realized_cny: Amount
}
export interface Lot {
  trade_id: number; date: string; kind: TradeKind; quantity: string; cost: string
  unit_cost: string; cost_cny: Amount; fx_rate: Amount
}
export interface Reinvestment {
  trade_id: number; date: string; amount: string; quantity: string
}
export interface AccountPosition extends Balances {
  account_id: number; ledger_id: number; account_name: string; platform: string
  average_cost: Amount; cost_method: string; lots: Lot[]; reinvestments: Reinvestment[]
  valuation: Quote; fx: Quote; public_yield: Quote | null; snapshot_ready: boolean; money_income: Amount
}
export interface Position extends Balances, Omit<Product, 'id'> {
  product_id: number; accounts: AccountPosition[]
}
export interface Portfolio {
  role: Role; ledger_ids: number[]; positions: Position[]; closed_positions?: Position[]; usd_cny: Quote; hkd_cny: Quote
  totals: Pick<Balances, 'market_value_cny' | 'realized_cny' | 'unrealized_cny' | 'dividends_cny' | 'total_pnl_cny'> & { known_market_value_cny: string; net_assets_cny: Amount; net_pnl_cny: Amount; cash_cny: Amount; cash_income_cny: Amount }
}

export class ApiError extends Error {
  constructor(status: number, message: string, detail?: unknown) { super(message); this.status = status; this.detail = detail }
  readonly detail?: unknown
  readonly status: number
}
// A timeout or rate limit may arrive after the server committed the request.
export function isDefinitiveRejection(error: unknown) {
  return error instanceof ApiError && error.status >= 400 && error.status < 500 && ![408, 429].includes(error.status)
}

export function query(values: Record<string, string | number | undefined>) {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(values)) if (value != null && value !== '') params.set(key, String(value))
  return params.size ? '?' + params.toString() : ''
}
export const ledgerPath = (id: number) => '/ledgers/' + id
type ValidationIssue = { loc?: (string | number)[]; msg?: string }
const fieldLabels: Record<string, string> = {
  username: '用户名', password: '密码', current_password: '当前密码', new_password: '新密码',
  invite: '邀请码', name: '名称', platform: '平台', kind: '类型', market: '证券市场',
  code: '代码', currency: '币种', account_id: '投资账户', target_id: '转入账户', product_id: '标的',
  date: '业务日期', quantity: '份额', price: '成交单价', amount: '金额', fee: '费用',
  ratio: '拆股倍数', balance: '平台余额', income: '收益', actual: '对账单数值',
  received: '实际到账', target_currency: '到账币种', note: '备注',
}
const formatIssue = (issue: ValidationIssue) => {
  const path = (issue.loc ?? []).slice(1).map(part => fieldLabels[String(part)] ?? String(part)).join(' / ')
  const raw = issue.msg?.replace(/^Value error, /, '') ?? ''
  const msg = raw === 'Field required' ? '请填写此项' : raw
  return [path, msg].filter(Boolean).join('：')
}

export function makeClient(token?: string, onUnauthorized?: () => void, base = import.meta.env?.VITE_API_BASE || '/api/v1') {
  async function send(path: string, method = 'GET', body?: unknown, signal?: AbortSignal) {
    const headers = new Headers()
    if (token) headers.set('Authorization', 'Bearer ' + token)
    if (body !== undefined && !(body instanceof FormData)) headers.set('Content-Type', 'application/json')
    const response = await fetch(base.replace(/\/$/, '') + path, {
      method, headers, body: body instanceof FormData ? body : JSON.stringify(body), signal,
    })
    if (!response.ok) {
      if (response.status === 401 && token) onUnauthorized?.()
      const payload = await response.json().catch(() => null)
      const detail = payload?.detail
      const message = typeof detail === 'string' ? detail : Array.isArray(detail)
        ? detail.map(formatIssue).join('；')
        : ({ 401: '请重新登录', 403: '没有操作权限', 404: '找不到记录', 409: '记录冲突，请刷新', 422: '请检查输入', 429: '操作频繁，请稍后重试' } as Record<number, string>)[response.status] ?? '请求失败（' + response.status + '）'
      throw new ApiError(response.status, message, detail)
    }
    return response
  }
  return {
    async request<T>(path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
      const response = await send(path, method, body, signal)
      return response.status === 204 ? undefined as T : response.json()
    },
    async download(path: string) {
      const response = await send(path)
      const disposition = response.headers.get('Content-Disposition') || ''
      const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition)?.[1]
      const filename = encoded ? decodeURIComponent(encoded) : /filename="([^"]+)"/.exec(disposition)?.[1]
      return { blob: await response.blob(), filename }
    },
  }
}
export type Client = ReturnType<typeof makeClient>

// Only whole-ledger reads shared by owners and viewers establish loss of access.
// A missing chart, a failed export or a rejected write does not revoke read access.
export function watchLedgerAccess(client: Client, onLoss: (id: number | 'family') => void): Client {
  // A family read can succeed with fewer ledgers after a grant is revoked.
  // Keep the scope on this client only. Rotation drops every aggregate and in-flight read.
  let knownIds: number[] | undefined
  function observe(ids: number[]) {
    const next = [...ids].sort((a, b) => a - b)
    const changed = knownIds && knownIds.join(',') !== next.join(',')
    knownIds = next
    if (changed) onLoss('family')
  }
  async function recheck(signal?: AbortSignal) {
    const ledgers = await client.request<Ledger[]>('/ledgers', 'GET', undefined, signal)
    if (!signal?.aborted) observe(ledgers.map(l => l.id))
    return ledgers
  }
  return {
    ...client,
    async request<T>(path: string, method = 'GET', body?: unknown, signal?: AbortSignal) {
      const read = method === 'GET'
      const family = read && path.startsWith('/family/')
      try {
        const result = await client.request<T>(path, method, body, signal)
        if (!signal?.aborted) {
          if (read && path === '/ledgers') observe((result as Ledger[]).map(l => l.id))
          const ids = family && (result as { ledger_ids?: number[] })?.ledger_ids
          if (Array.isArray(ids)) observe(ids)
        }
        return result
      } catch (error) {
        if (!read || signal?.aborted || !(error instanceof ApiError)) throw error
        if (family && (error.status === 409 || error.status === 404)) {
          // A changed cursor may mean either a normal write or a different grant set.
          const ledgers = await recheck(signal).catch(() => {
            if (!signal?.aborted) onLoss('family')
            throw error
          })
          if (path.startsWith('/family/trades?') && error.status === 404 && error.detail === 'Not Found') {
            return await legacyFamilyTrades(this, ledgers, path, signal) as T
          }
        }
        const route = /^\/ledgers\/(\d+)\/(accounts|portfolio|analysis|funds|trades|products\/\d+\/chart)(?:\?|$)/.exec(path)
        if (route && (error.status === 403 || (error.status === 404 && error.detail === '账本不存在'))) {
          onLoss(Number(route[1]))
        }
        throw error
      }
    },
  }
}

// During a rolling deployment an older API has only the per-ledger array endpoint.
async function legacyFamilyTrades(client: Client, ledgers: Ledger[], path: string, signal?: AbortSignal) {
  const filters = new URLSearchParams(path.split('?')[1])
  const account = filters.get('account_id')
  if (filters.has('cursor')) throw new ApiError(409, '流水接口已变化，请从第一页重新读取')
  filters.delete('limit')
  filters.delete('account_id')
  const suffix = filters.size ? '?' + filters : ''
  const groups = await Promise.all(ledgers.map(l =>
    client.request<Trade[]>(ledgerPath(l.id) + '/trades' + suffix, 'GET', undefined, signal)))
  return groups.flat().filter(t => !account || String(t.account_id) === account)
    .sort((a, b) => b.date.localeCompare(a.date) || b.id - a.id)
}
