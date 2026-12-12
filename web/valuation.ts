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

export function valuationAlerts(positions: Position[], scope: string) {
  return positions.flatMap(position => {
    const reasons = new Map<string, { label: string; quote: Quote }>()
    function add(label: string, quote: Quote) {
      if (quote.status !== 'stale_fallback' && quote.status !== 'pending_valuation') return
      const key = [label, quote.status, quote.business_date ?? quote.as_of].join(':')
      reasons.set(key, { label, quote })
    }
    for (const account of position.accounts) {
      add('估值', account.valuation)
      add(position.currency + '/CNY 汇率', account.fx)
    }
    if (!reasons.size) return []
    const key = [scope, position.product_id, ...Array.from(reasons.keys()).sort()].join('|')
    const pending = Array.from(reasons.values()).some(r => r.quote.status === 'pending_valuation')
    return [{ position, reasons, key, pending }]
  }).sort((a, b) => Number(b.pending) - Number(a.pending))
}
