import { useEffect, useMemo, useRef, useState } from 'react'
import { ApiError, type Client, type Trade } from './api'
import { errorText } from './format'

interface TradePage {
  items: Trade[]
  next_cursor: string | null
  total?: number
}

interface HistoryState {
  scope: object
  rows?: Trade[]
  cursor?: string | null
  total?: number
  error?: string
  loading?: boolean
}

// One cursor belongs to a single access scope, filter and ledger revision.
// Replacing any of them also invalidates an outstanding "load more" request.
export function useTrades(client: Client, path: string | null, version: number, limit = 16) {
  const scope = useMemo(() => ({ client, path, version, limit }), [client, path, version, limit])
  const [result, setResult] = useState<HistoryState>()
  const pending = useRef<AbortController | null>(null)
  const current = result?.scope === scope ? result : undefined

  async function load(previous?: HistoryState) {
    if (!path || pending.current) return
    const controller = new AbortController()
    pending.current = controller
    const params = new URLSearchParams({ limit: String(limit) })
    if (previous?.cursor) params.set('cursor', previous.cursor)
    setResult({ ...previous, scope, loading: true, error: undefined })
    try {
      const url = path + (path.includes('?') ? '&' : '?') + params
      const data = await client.request<TradePage | Trade[]>(url, 'GET', undefined, controller.signal)
      if (controller.signal.aborted) return
      // Earlier servers ignore limit and return a complete array.
      const page = Array.isArray(data) ? { items: data, next_cursor: null, total: data.length } : data
      const rows = [...previous?.rows ?? [], ...page.items]
      setResult({ scope, rows, cursor: page.next_cursor, total: page.total ?? previous?.total })
    } catch (error) {
      if (controller.signal.aborted) return
      const invalid = error instanceof ApiError && [403, 404, 409, 422].includes(error.status)
      setResult({ ...(invalid ? undefined : previous), scope, error: errorText(error), loading: false })
    } finally {
      if (pending.current === controller) pending.current = null
    }
  }
  useEffect(() => {
    void load()
    return () => {
      pending.current?.abort()
      pending.current = null
    }
  }, [scope])
  return {
    ...current,
    loadMore: () => load(current?.cursor ? current : undefined),
    count: current?.total ?? (!current?.cursor ? current?.rows?.length : undefined),
  }
}
