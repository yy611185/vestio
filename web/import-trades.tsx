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

export function ImportTrades({ client, path, ledgerName, hidden, done, onDirty, setCommitting }: {
  ledgerName?: string; onDirty: (dirty: boolean) => void; client: Client; path: string; hidden: boolean; done: (s: string) => void; setCommitting: (v: boolean) => void
}) {
  const [file, setFile] = useState<File>()
  const [preview, setPreview] = useState<Preview>()
  const [skip, setSkip] = useState(false)
  const [issues, setIssues] = useState(false)
  const [dragging, setDragging] = useState(false)
  const [busy, setBusy] = useState('')
  const [error, setError] = useState('')
  const base = path + '/import/'

  async function download() {
    setError('')
    setBusy('正在生成模板…')
    try {
      const { blob, filename } = await client.download(base + 'template')
      const link = document.createElement('a')
      link.href = URL.createObjectURL(blob)
      link.download = filename ?? '维序Vestio_批量导入模板.xlsx'
      link.click()
      window.setTimeout(() => URL.revokeObjectURL(link.href), 1000)
    } catch (e) { setError(errorText(e)) }
    finally { setBusy('') }
  }

  async function upload(source: File, skipRows: boolean, commit = false) {
    setError('')
    setFile(source)
    onDirty(true)
    setSkip(skipRows)
    if (!commit) setPreview(undefined)
    if (!source.name.toLowerCase().endsWith('.xlsx')) return setError('请选择 .xlsx 文件')
    if (source.size > 5 * 1024 ** 2) return setError('文件不能超过 5 MB')
    const body = new FormData()
    body.set('file', source)
    if (commit && preview?.preview_id) body.set('preview_id', preview.preview_id)
    body.set('skip_duplicates', String(skipRows))
    setBusy(commit ? '正在导入并重算持仓…' : '正在校验交易和持仓…')
    if (commit) setCommitting(true)
    try {
      if (commit) {
        const result = await client.request<Result>(base + 'commit', 'POST', body)
        done('已导入 ' + result.imported_trades + ' 笔交易，跳过 ' + result.skipped_duplicates +
          ' 行重复记录，新建 ' + result.created_accounts + ' 个账户、' + result.created_products + ' 个标的。')
      } else {
        setPreview(await client.request<Preview>(base + 'preview', 'POST', body))
      }
    } catch (e) {
      if (e instanceof ApiError && e.detail && typeof e.detail === 'object' && 'rows' in e.detail) {
        setPreview(e.detail as Preview)
        setError('校验结果已变化，整批未写入。请核对下方明细。')
      } else {
        if (!commit || (e instanceof ApiError && e.status < 500)) setPreview(undefined)
        setError(errorText(e) + (commit ? '。网络中断可在此重试同一批次，若数据变化请重新预览。' : ''))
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
      onDragOver={e => { e.preventDefault(); if (!busy) setDragging(true) }}
      onDragLeave={() => setDragging(false)}
      onDrop={e => {
        e.preventDefault()
        setDragging(false)
        if (busy) return
        const source = e.dataTransfer.files?.[0]
        if (source) { setIssues(false); void upload(source, skip) }
      }}
    >
      <div><h3>2　选择或拖入文件</h3><small>{file?.name ?? '支持拖拽 .xlsx 至此处，最多 5 MB、2,000 行'}</small></div>
      <label className="import-file">
        {file ? '重新选择文件' : '选择 Excel 文件'}
        <input type="file" accept=".xlsx" disabled={!!busy} onChange={e => {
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
      <label><input type="checkbox" role="switch" checked={skip} disabled={!!busy} onChange={e => upload(file, e.target.checked)} />跳过疑似重复行</label>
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
              {r.errors.map((msg, i) => <p key={i} className="error">{msg}</p>)}
              {r.warnings.map((msg, i) => <p key={i} className="warn">{msg}</p>)}</td>
          </tr>)}</tbody></table></div>}
    </motion.div>}
  </div>
  return <>
    {content}
    <footer className="dialog-footer">
      <strong>{s?.error_rows ? '请修正错误后重新上传' : '待导入 ' + (s?.importable_rows ?? 0) + ' 笔'}</strong>
      <button className="primary" disabled={!!busy || !preview?.can_commit} onClick={() => file && upload(file, skip, true)}>确认导入</button>
    </footer>
  </>
}
