import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { ApiError, ledgerPath, watchLedgerAccess, type Account, type Client, type Ledger, type Portfolio, type Product } from './api'
import { errorText } from './format'

function fetchResource<T>(client: Client, path: string, signal: AbortSignal) {
  return client.request<T>(path, 'GET', undefined, signal)
}

export function useResource<T>(client: Client, path: string | null, version = 0, fetcher = fetchResource<T>) {
  const [state, setState] = useState<{ client: Client; path: string; version: number; data?: T; error?: string; status?: number; fetchedAt?: string }>()
  const current = state?.client === client && state.path === path ? state : undefined
  const loading = path !== null && (!current || current.version !== version)
  useEffect(() => {
    if (path === null) { setState(undefined); return }
    const controller = new AbortController()
    fetcher(client, path, controller.signal).then(data => {
      if (!controller.signal.aborted) setState({ client, path, version, data, fetchedAt: new Date().toLocaleString('zh-CN') })
    }).catch(error => {
      if (!controller.signal.aborted) {
        const status = error instanceof ApiError ? error.status : undefined
        setState(prev => {
          const cached = (status == null || status >= 500 || status === 408 || status === 429) && prev?.client === client && prev.path === path ? prev : undefined
          return { client, path, version, status, data: cached?.data, fetchedAt: cached?.fetchedAt,
            error: errorText(error) + (cached?.data ? '（上次更新 ' + cached.fetchedAt + '）' : '') }
        })
      }
    })
    return () => controller.abort()
  }, [client, path, version, fetcher])
  return { data: current?.data, error: current?.error, status: current?.status, loading }
}

async function fetchAccounts(client: Client, ids: string, signal: AbortSignal) {
  const groups = await Promise.all(ids.split(',').map(id =>
    client.request<Account[]>(ledgerPath(Number(id)) + '/accounts', 'GET', undefined, signal)))
  return groups.flat()
}

export function useLedgerResources(baseClient: Client, onLoss: (familyChanged: boolean) => void) {
  const [ledgerId, setLedgerId] = useState<number | 'family' | null>(null)
  const [version, setVersion] = useState(0)
  const [detailVersion, setDetailVersion] = useState(0)
  const [accessEpoch, setAccessEpoch] = useState(0)
  const currentPath = useRef('')
  const refresh = useCallback(() => setVersion(v => v + 1), [])
  // Opening a detail checks the latest holdings but preserves the paged list and scroll position.
  const refreshDetail = () => setDetailVersion(v => v + 1)
  const resourceVersion = version + detailVersion
  const client = useMemo(() => watchLedgerAccess(baseClient, id => {
    const familyChanged = currentPath.current === '/family'
    if (!familyChanged && (id === 'family' || currentPath.current !== ledgerPath(id))) return
    currentPath.current = ''
    // A new client invalidates every cached read, including family reports.
    setAccessEpoch(v => v + 1)
    setLedgerId(familyChanged ? 'family' : null)
    onLoss(familyChanged)
  }), [baseClient, accessEpoch, onLoss])
  const ledgers = useResource<Ledger[]>(client, '/ledgers', resourceVersion)
  const products = useResource<Product[]>(client, '/products', resourceVersion)
  const ledger = ledgers.data?.find(l => l.id === ledgerId) ?? ledgers.data?.find(l => l.role === 'owner') ?? ledgers.data?.[0]
  const family = ledgerId === 'family'
  const path = family ? '/family' : ledger ? ledgerPath(ledger.id) : ''
  currentPath.current = path
  const report = useResource<Portfolio>(client, path ? path + '/portfolio' : null, resourceVersion)
  const accountKey = family ? ledgers.data?.map(l => l.id).join(',') : ledger?.id.toString()
  const accountData = useResource<Account[]>(client, accountKey || null, resourceVersion, fetchAccounts)
  const owner = !family && ledger?.role === 'owner' && report.data?.role === 'owner'
  const readonly = family || ledger?.role === 'viewer' || report.data?.role === 'viewer'
  const accountReady = !!accountData.data
  const canRecord = owner && accountReady && !!products.data
  const error = ledgers.error || products.error || accountData.error || report.error
  const ledgerNames = useMemo(() => {
    const rows = ledgers.data ?? []
    const counts = new Map<string, number>()
    for (const l of rows) counts.set(l.name, (counts.get(l.name) ?? 0) + 1)
    return Object.fromEntries(rows.map(l => [l.id, counts.get(l.name)! > 1 ? l.name + ' #' + l.id : l.name]))
  }, [ledgers.data])
  return {
    client, ledgers, ledger, ledgerNames, family, path, report, products, error, owner, readonly, canRecord,
    context: family ? 'family' : ledger?.id, accounts: accountData.data ?? [], accountReady,
    detailReady: canRecord && !error && !accountData.loading && !products.loading && !report.loading,
    setLedgerId, version: resourceVersion, historyVersion: version, refresh, refreshDetail,
  }
}
