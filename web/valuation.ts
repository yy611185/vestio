import type { Client, Position, Quote } from './api'

interface Job {
  id: number
  status: 'queued' | 'running' | 'completed' | 'failed'
  message: string
}

export async function runValuation(client: Client, path: string, signal: AbortSignal) {
  const url = path + '/valuations'
  let job = await client.request<Job>(url, 'POST', undefined, signal)
  while (job.status === 'queued' || job.status === 'running') {
    await new Promise(resolve => setTimeout(resolve, 1200))
    signal.throwIfAborted()
    job = await client.request<Job>(url + '/' + job.id, 'GET', undefined, signal)
  }
  return job
}

interface ValuationAlert {
  key: string
  position?: Position
  reasons: Map<string, { label: string; quote: Quote }>
  pending: boolean
  held: boolean
}

export function valuationAlerts(positions: Position[], scope: string, dismissed: Set<string>, closed: Position[] = []) {
  const visible: ValuationAlert[] = []
  const ignored: ValuationAlert[] = []
  const remaining = new Set([...dismissed].filter(key => key.startsWith(scope + '|')))
  for (const position of positions) {
    const reasons: ValuationAlert['reasons'] = new Map()
    function add(label: string, quote: Quote) {
      if (quote.status !== 'stale_fallback' && quote.status !== 'pending_valuation') return
      const key = [label, quote.status, quote.business_date ?? quote.as_of].join(':')
      reasons.set(key, { label, quote })
    }
    for (const account of position.accounts) {
      add('估值', account.valuation)
      add(position.currency + '/CNY 汇率', account.fx)
    }
    // A dismissal follows the product, even when the quote day or reasons change.
    const key = scope + '|' + position.product_id
    const pending = Array.from(reasons.values()).some(r => r.quote.status === 'pending_valuation')
    const item = { position, reasons, key, pending, held: true }
    if (remaining.delete(key)) ignored.push(item)
    else if (reasons.size) visible.push(item)
  }
  if (remaining.size) {
    const byKey = new Map(closed.map(p => [scope + '|' + p.product_id, p]))
    for (const key of remaining) {
      ignored.push({ key, position: byKey.get(key), reasons: new Map(), pending: false, held: false })
    }
  }
  visible.sort((a, b) => Number(b.pending) - Number(a.pending))
  return { visible, ignored }
}
