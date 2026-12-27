import { useEffect, useRef, useState } from 'react'
import type { Client } from './api'
import { errorText } from './format'
import { runValuation } from './valuation'

export function useValuation(client: Client, path: string, owner: boolean, editing: boolean,
  refresh: () => void, notify: (text: string, failed?: boolean) => void) {
  const [completed, setCompleted] = useState<{client: Client; path: string}>()
  const activeJob = useRef<AbortController | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    setBusy(false)
    return () => {
      activeJob.current?.abort()
      activeJob.current = null
    }
  }, [client, path])
  async function startValuation() {
    if (!owner || activeJob.current) return
    const controller = new AbortController()
    activeJob.current = controller
    setBusy(true)
    notify('')
    const timer = setTimeout(() => controller.abort(), 90000)
    try {
      const job = await runValuation(client, path, controller.signal)
      controller.signal.throwIfAborted()
      notify(job.message, job.status === 'failed')
      if (job.status === 'completed') setCompleted({ client, path })
    } catch (error) {
      if (activeJob.current === controller) {
        notify(controller.signal.aborted ? '等待估值超时，可稍后再次点击查看进度' : errorText(error), true)
      }
    } finally {
      clearTimeout(timer)
      if (activeJob.current === controller) {
        activeJob.current = null
        setBusy(false)
      }
    }
  }
  // Never replace an editor (and its request ID) to display a newer valuation.
  useEffect(() => {
    if (!completed || editing) return
    setCompleted(undefined)
    if (completed.client === client && completed.path === path) refresh()
  }, [completed, editing, client, path, refresh])
  return { startValuation, busy, acknowledge: () => setCompleted(undefined) }
}
