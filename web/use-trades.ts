import { useEffect, useState } from 'react'
import type { Client, Trade } from './api'
import { errorText } from './format'

export function useTrades(client: Client, paths: string[], version: number) {
  const key = paths.join('|')
  const [result, setResult] = useState<{ key: string; version: number; rows?: Trade[]; error?: string }>()
  const current = result?.key === key && result.version === version ? result : undefined
  useEffect(() => {
    const controller = new AbortController()
    Promise.all(key.split('|').filter(Boolean).map(path => client.request<Trade[]>(path, 'GET', undefined, controller.signal))).then(groups => {
      if (!controller.signal.aborted) setResult({ key, version, rows: groups.flat().sort((a,b) => b.date.localeCompare(a.date) || b.id - a.id) })
    }).catch(error => { if (!controller.signal.aborted) setResult({ key, version, error: errorText(error) }) })
    return () => controller.abort()
  }, [client, key, version])
  return current
}
