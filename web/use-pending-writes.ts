import { useRef, useState } from 'react'
import { isDefinitiveRejection, type Client } from './api'
import { errorText } from './format'
import type { PendingTrade } from './forms'
import type { PendingFundsEntry } from './funds'
import type { UncertainImport } from './import-trades'

// Workspace is keyed by the signed-in user. Within it, retries belong to the original ledger.
function useLedgerEntry<T>(path: string) {
  const [entries, setEntries] = useState<Record<string, T>>({})
  function save(value: T | null) {
    if (!path) return
    setEntries(prev => {
      const next = { ...prev }
      if (value == null) delete next[path]
      else next[path] = value
      return next
    })
  }
  return [entries[path] as T | undefined, save] as const
}

export function usePendingWrites(client: Client, path: string, owner: boolean, callbacks: {
  tradeSaved: () => void
  tradeUncertain: () => void
  fundsSaved: () => void
}) {
  const [currentUncertainImport, setUncertainImport] = useLedgerEntry<UncertainImport>(path)
  const [pendingTrade, setTrade] = useLedgerEntry<PendingTrade>(path)
  const [pendingEntry, setFunds] = useLedgerEntry<PendingFundsEntry>(path)
  const active = useRef({ client, path })
  active.current = { client, path }
  const isCurrent = () => active.current.client === client && active.current.path === path
  function requireOwner() {
    if (!owner || !path || !isCurrent()) throw new Error('账本已切换，请核对原账本。')
  }

  async function submitTrade(entry: PendingTrade) {
    requireOwner()
    if (entry.path !== path) throw new Error('账本已切换，请核对原账本。')
    try {
      await client.request(path + '/trades?request_id=' + entry.requestId, 'POST', entry.payload)
    } catch (error) {
      if (isDefinitiveRejection(error)) throw error
      setTrade({ ...entry, error: errorText(error) })
      if (isCurrent()) callbacks.tradeUncertain()
      return
    }
    setTrade(null)
    if (isCurrent()) callbacks.tradeSaved()
  }

  async function submitFunds(entry: PendingFundsEntry) {
    requireOwner()
    setFunds({ ...entry, inFlight: true, error: '' })
    try {
      const resource = entry.mode === 'checks' ? '/checks' : '/funds'
      await client.request(path + resource + '?request_id=' + entry.requestId, 'POST', entry.body)
    } catch (error) {
      if (isDefinitiveRejection(error)) {
        setFunds(null)
        throw error
      }
      setFunds({
        ...entry, inFlight: false,
        error: errorText(error) + '。结果未确认，已锁定原请求编号与内容。请直接点击「重试原请求」；若放弃，请先前往财务核对流水避免重复入账。',
      })
      return
    }
    setFunds(null)
    if (isCurrent()) callbacks.fundsSaved()
  }

  return {
    currentUncertainImport, setUncertainImport, pendingTrade, submitTrade, forgetTrade: () => setTrade(null),
    fundsRequest: { pendingEntry, onSubmitPending: submitFunds, onDiscardPending: () => setFunds(null) },
  }
}
