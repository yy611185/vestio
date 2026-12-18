import { AnimatePresence, motion } from 'motion/react'
import { useState } from 'react'
import { ApiError, type Client, type Product, type TradeKind } from './api'
import { assetLabels, errorText, tradeLabels } from './format'
import { AppIcon } from './icons'
import { Banner, Collapsible, TRANSITION_ENTER, TRANSITION_SWITCH } from './motion-primitives'

type Preview = {
  preview_id?: string
  can_commit: boolean
  skip_duplicates: boolean
  summary: {
    total_rows: number; valid_rows: number; importable_rows: number; error_rows: number
    duplicate_rows: number; warning_rows: number; new_account_count: number; new_product_count: number
  }
  new_accounts: { platform: string; name: string }[]
  new_products: Omit<Product, 'id'>[]
  rows: {
    row_number: number; platform: string; account_name: string; product_name: string; product_code: string
    date: string; trade_kind: string; summary: string; status: 'ok' | 'error' | 'warning'
    will_skip: boolean; warnings: string[]; errors: string[]
  }[]
}
type Result = { created_accounts: number; created_products: number; imported_trades: number; skipped_duplicates: number }

export type UncertainImport = { file: File; skip: boolean; preview: Preview; error: string }

export function ImportTrades({ client, path, ledgerName, hidden, done, onDirty, setCommitting, uncertainBatch, onUncertainChange }: {
  ledgerName?: string; onDirty: (dirty: boolean) => void; client: Client; path: string; hidden: boolean
  done: (s: string) => void; setCommitting: (v: boolean) => void
  uncertainBatch?: UncertainImport; onUncertainChange?: (batch: UncertainImport | null) => void
}) {
  const [file, setFile] = useState<File | undefined>(() => uncertainBatch?.file)
  const [preview, setPreview] = useState<Preview | undefined>(() => uncertainBatch?.preview)
  const [skip, setSkip] = useState(() => uncertainBatch?.skip ?? false)
  const [issues, setIssues] = useState(false)
  const [dragging, setDragging] = useState(false)
  const [busy, setBusy] = useState('')
  const [error, setError] = useState(() => uncertainBatch?.error ?? '')
  const [commitUncertain, setCommitUncertain] = useState(() => Boolean(uncertainBatch))
  const base = path + '/import/'
  const locked = !!busy || commitUncertain

  async function download() {
    setError('')
    setBusy('正在生成模板…')
    try {
      const { blob, filename } = await client.download(base + 'template')
      const link = document.createElement('a')
      link.href = URL.createObjectURL(blob)
      link.download = filename ?? '维序Vestio_批量导入模板.xlsx'
      document.body.append(link)
      link.click()
      link.remove()
      window.setTimeout(() => URL.revokeObjectURL(link.href), 1000)
    } catch (e) { setError(errorText(e)) }
    finally { setBusy('') }
  }

  async function upload(source: File, skipRows: boolean, commit = false) {
    if (!commit && commitUncertain) return
    setError('')
    if (!source.name.toLowerCase().endsWith('.xlsx')) {
      if (!commit) { setFile(undefined); setPreview(undefined); onDirty(false) }
      return setError('请选择 .xlsx 文件')
    }
    if (source.size > 5 * 1024 ** 2) {
      if (!commit) { setFile(undefined); setPreview(undefined); onDirty(false) }
      return setError('文件不能超过 5 MB')
    }
    setFile(source)
    onDirty(true)
    setSkip(skipRows)
    if (!commit) {
      setPreview(undefined)
      setCommitUncertain(false)
      onUncertainChange?.(null)
    }
    const body = new FormData()
    body.set('file', source)
    if (commit && preview?.preview_id) body.set('preview_id', preview.preview_id)
    body.set('skip_duplicates', String(skipRows))
    setBusy(commit ? '正在导入并重算持仓…' : '正在校验交易和持仓…')
    if (commit) setCommitting(true)
    try {
      if (commit) {
        const result = await client.request<Result>(base + 'commit', 'POST', body)
        setCommitUncertain(false)
        onUncertainChange?.(null)
        done('已导入 ' + result.imported_trades + ' 笔交易，跳过 ' + result.skipped_duplicates +
          ' 行重复记录，新建 ' + result.created_accounts + ' 个账户、' + result.created_products + ' 个标的。')
      } else {
        setPreview(await client.request<Preview>(base + 'preview', 'POST', body))
      }
    } catch (e) {
      if (e instanceof ApiError && e.detail && typeof e.detail === 'object' && 'rows' in e.detail) {
        setPreview(e.detail as Preview)
        setCommitUncertain(false)
        onUncertainChange?.(null)
        setError('校验结果已变化，整批未写入。请核对下方明细。')
      } else if (commit) {
        const definitiveReject = e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 408 && e.status !== 429
        if (definitiveReject) {
          setPreview(undefined)
          setCommitUncertain(false)
          onUncertainChange?.(null)
          setError(errorText(e))
        } else {
          const msg = errorText(e) + '。结果未确认，已锁定原批次与选项，可在此重试同一批次；若放弃，请先核对交易流水避免重复入账。'
          setCommitUncertain(true)
          setError(msg)
          if (preview) onUncertainChange?.({ file: source, skip: skipRows, preview, error: msg })
        }
      } else {
        setPreview(undefined)
        setCommitUncertain(false)
        onUncertainChange?.(null)
        setError(errorText(e))
      }
    } finally {
      setBusy('')
      if (commit) setCommitting(false)
    }
  }

  const s = preview?.summary
  const rows = preview?.rows.filter(r => !issues || r.status !== 'ok')
  const content = <div className="dialog-body import-trades">
    <div className="split"><h3>1　填写交易</h3><button disabled={!!busy} onClick={download}>下载专属 Excel 模板</button></div>
    <small>将导入「{ledgerName}」。从「交易导入」第 2 行开始填写，同日交易按实际顺序排列。示例和账本字典见模板。</small>
    <div
      className={'split dropzone' + (dragging ? ' dragging' : '')}
      onDragOver={e => { e.preventDefault(); if (!locked) setDragging(true) }}
      onDragLeave={e => { if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDragging(false) }}
      onDrop={e => {
        e.preventDefault()
        setDragging(false)
        if (locked) return
        const source = e.dataTransfer.files?.[0]
        if (source) { setIssues(false); void upload(source, skip) }
      }}
    >
      <div><h3>2　选择或拖入文件</h3><small>{file?.name ?? '支持拖拽 .xlsx 至此处，最多 5 MB、2,000 行'}</small></div>
      <label className="import-file">
        {file ? '重新选择文件' : '选择 Excel 文件'}
        <input type="file" accept=".xlsx" disabled={locked} onChange={e => {
          const source = e.target.files?.[0]
          e.target.value = ''
          if (source) { setIssues(false); void upload(source, skip) }
        }} />
      </label>
    </div>
    <AnimatePresence initial={false}>
      {busy && (
        <motion.p
          key="import-busy"
          className="status-inline"
          role="status"
          initial={{ opacity: 0, y: -3 }}
          animate={{ opacity: 1, y: 0, transition: TRANSITION_SWITCH }}
          exit={{ opacity: 0, transition: { duration: 0.1 } }}
        >
          <AppIcon name="refresh" tier="xs" className="spin" />
          <span>{busy}</span>
        </motion.p>
      )}
      {error && <Banner key="import-error" tone="error" role="alert">{error}</Banner>}
    </AnimatePresence>
    {file && <div className="split"><h3>3　核对交易</h3>
      <div className="actions">
        {!preview && !busy && !commitUncertain && <button type="button" onClick={() => void upload(file, skip)}>重新预览当前文件</button>}
        <label><input type="checkbox" role="switch" checked={skip} disabled={locked} onChange={e => upload(file, e.target.checked)} />跳过疑似重复行</label>
      </div>
    </div>}
    {preview && s && rows && <motion.div
      key={preview.preview_id ?? 'preview'}
      initial={{ opacity: 0, y: 6 }}
      animate={{ opacity: 1, y: 0 }}
      transition={TRANSITION_ENTER}
      style={{ display: 'grid', gap: 10, minWidth: 0 }}
    >
      <dl className="metrics subpanel">
        {Object.entries({ 总行数: s.total_rows, 有效: s.valid_rows, 提醒: s.warning_rows, 疑似重复: s.duplicate_rows, 错误: s.error_rows, 待导入: s.importable_rows })
          .map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}
      </dl>
      {!!(s.new_account_count + s.new_product_count) && (
        <Collapsible defaultOpen className="subpanel" title={`将自动新建 ${s.new_account_count} 个账户、${s.new_product_count} 个标的`}>
          <div className="import-new">
            {preview.new_accounts.map((a, i) => <p key={i}>账户　{a.platform} · {a.name}</p>)}
            {preview.new_products.map(p => <p key={p.market + ':' + p.code}>{assetLabels[p.kind]}　{p.name} · {p.market} / {p.code} · {p.currency}</p>)}
          </div>
        </Collapsible>
      )}
      <div className="split"><h3>逐行校验</h3><label><input type="checkbox" checked={issues} onChange={e => setIssues(e.target.checked)} />仅看异常行</label></div>
      {!rows.length ? <p className="muted">{s.total_rows ? '没有异常行' : '未找到交易，请在模板第 2 行起填写。'}</p> :
        <div className="import-table"><table><thead><tr><th>行号</th><th>日期 / 账户</th><th>标的 / 交易</th><th>校验结果</th></tr></thead>
          <tbody>{rows.map(r => <tr key={r.row_number}>
            <td><strong>{r.row_number}</strong></td>
            <td>{r.date}<small>{r.platform} · {r.account_name}</small></td>
            <td>{r.product_name} {r.product_code}<small>{Object.hasOwn(tradeLabels, r.trade_kind) ? tradeLabels[r.trade_kind as TradeKind] : r.trade_kind}　{hidden ? '****' : r.summary}</small></td>
            <td>{r.status === 'ok' && '通过'}{r.will_skip && <strong>将跳过</strong>}
              {r.errors.map((msg, i) => <p key={i} className="error">{hidden ? '存在校验错误（关闭隐私模式查看明细）' : msg}</p>)}
              {r.warnings.map((msg, i) => <p key={i} className="warn">{hidden ? '存在提醒项（关闭隐私模式查看明细）' : msg}</p>)}</td>
          </tr>)}</tbody></table></div>}
    </motion.div>}
  </div>
  return <>
    {content}
    <footer className="dialog-footer">
      <strong>{commitUncertain ? '已锁定原批次，可安全重试同一编号' : s?.error_rows ? '请修正错误后重新上传' : '待导入 ' + (s?.importable_rows ?? 0) + ' 笔'}</strong>
      <div className="actions">
        {commitUncertain && <button type="button" disabled={!!busy} onClick={() => { setCommitUncertain(false); setPreview(undefined); onUncertainChange?.(null); onDirty(false); setError('已放弃原批次，请先核对交易历史后再决定是否重新导入。') }}>已核对，放弃原批次</button>}
        <button className="primary" disabled={!!busy || !preview?.can_commit} onClick={() => file && upload(file, skip, true)}>{commitUncertain ? '确认导入（重试原批次）' : '确认导入'}</button>
      </div>
    </footer>
  </>
}
