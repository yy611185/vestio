import { ChevronsUpDown, Search } from 'lucide-react'
import { useEffect, useId, useMemo, useState } from 'react'
import type { Portfolio, Product } from './api'
import { assetLabels, money, numberText } from './format'
import { AppIcon } from './icons'

export const shareUnit = (product?: Product) => product?.kind.endsWith('_stock') ? '股' : '份'

export function TradeSymbol({ product }: { product?: Product }) {
  const icon = !product ? 'penLine' : product.kind === 'money' ? 'landmark' : shareUnit(product) === '股' ? 'candlestick' : 'layers'
  return <span className="trade-symbol"><AppIcon name={icon} /></span>
}

function highlight(text: string, query: string) {
  const match = query.trim().toLowerCase()
  const index = text.toLowerCase().indexOf(match)
  if (!match || index < 0) return text
  return <>{text.slice(0, index)}<mark>{text.slice(index, index + match.length)}</mark>{text.slice(index + match.length)}</>
}

export function TradeSearch({ products, report, product, hidden, moneyOnly, onChange, open, setOpen }: {
  products: Product[]; report: Portfolio; product?: Product; hidden: boolean; moneyOnly: boolean
  open: boolean; setOpen: (open: boolean) => void
  onChange: (id: string, query?: string) => void
}) {
  const id = useId()
  const [query, setQuery] = useState('')
  const [cursor, setCursor] = useState(0)
  const rows = useMemo(() => {
    const active = new Map(report.positions.map(p => [p.product_id, p]))
    const closed = new Map(report.closed_positions?.map(p => [p.product_id, p]))
    return products.map(item => {
      const held = active.get(item.id)
      const accounts = [...(held?.accounts ?? []), ...(closed.get(item.id)?.accounts ?? [])]
      const platforms = [...new Set(accounts.map(a => a.platform))]
      const match = [item.name, item.code, item.market, item.currency, assetLabels[item.kind], ...platforms,
        ...accounts.map(a => a.account_name)].join(' ').toLowerCase()
      return { item, held, platforms, match }
    }).sort((a, b) => Number(!!b.held) - Number(!!a.held))
  }, [products, report])
  const terms = query.trim().toLowerCase().split(/\s+/)
  const matches = rows.filter(row => terms.every(term => row.match.includes(term)))
  const current = matches[cursor] ? cursor : 0
  const activeId = open && matches.length ? id + '-' + current : undefined
  useEffect(() => {
    if (activeId) document.getElementById(activeId)?.scrollIntoView({ block: 'nearest' })
  }, [activeId, query])
  function show() {
    if (open) return
    setCursor(Math.max(0, matches.findIndex(row => row.item.id === product?.id)))
    setOpen(true)
  }
  function close() {
    setQuery('')
    setOpen(false)
  }
  function choose(next: number) {
    if (next !== product?.id || query.trim()) onChange(String(next), query)
    close()
  }
  return <div className="trade-search">
    <div className="trade-caption"><label htmlFor={id + '-input'}>{moneyOnly ? '货币基金' : '标的'}</label><small>按名称、代码或平台搜索</small></div>
    <div className="trade-lookup">
      <Search size={17} aria-hidden />
      <input id={id + '-input'} role="combobox" aria-label="标的" aria-autocomplete="list" aria-expanded={open}
        aria-controls={open ? id : undefined} aria-activedescendant={activeId} autoComplete="off" spellCheck={false}
        placeholder={moneyOnly ? '搜索货币基金，如余额宝、000198' : '搜索标的，如 AAPL、腾讯、长桥'}
        required value={!open && product ? product.name + ' · ' + product.code : query}
        onFocus={show} onClick={show} onBlur={close}
        onChange={e => {
          if (!open) show()
          setQuery(e.target.value)
          setCursor(0)
        }}
        onKeyDown={e => {
          if (e.nativeEvent.isComposing) return
          if (e.key === 'Escape' && open) {
            e.preventDefault()
            e.stopPropagation()
            close()
          } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
            e.preventDefault()
            if (!open) show()
            else if (matches.length) setCursor((current + (e.key === 'ArrowDown' ? 1 : -1) + matches.length) % matches.length)
          } else if (e.key === 'Enter') {
            e.preventDefault()
            if (!open) show()
            else if (matches[current]) choose(matches[current].item.id)
          }
        }} />
      <ChevronsUpDown size={14} aria-hidden />
    </div>
    <input type="hidden" name="product_id" value={product?.id ?? ''} />
    {open && <div className="select-panel trade-results" onMouseDown={event => event.preventDefault()}>
      <div role="listbox" id={id} aria-label="标的搜索结果">
        {!matches.length && <p className="muted">{moneyOnly ? '未找到匹配的货币基金' : '无匹配标的，货币基金请在「货基余额」中搜索'}</p>}
        {matches.map(({ item, held, platforms }, index) =>
          <div key={item.id} role="option" id={id + '-' + index} data-value={item.id}
            aria-selected={item.id === product?.id} className={index === current ? 'highlight' : ''}
            onMouseMove={() => setCursor(index)} onClick={() => choose(item.id)}>
            <TradeSymbol product={item} />
            <div className="trade-identity">
              <strong>{highlight(item.name, query)}</strong>
              <small>{highlight([item.code, assetLabels[item.kind], ...platforms].join(' · '), query)}</small>
            </div>
            <span>{!held ? '未持有' : item.kind === 'money' ? money(held.market_value, hidden, item.currency)
              : held.quantity == null ? '—' : numberText(held.quantity, hidden) + ' ' + shareUnit(item)}</span>
            {item.id === product?.id && <AppIcon name="check" tier="xs" />}
          </div>)}
      </div>
      <div className="trade-caption"><small>共 {matches.length} 个标的</small><small>↑ ↓ 选择　Enter 确认　Esc 收起</small></div>
    </div>}
  </div>
}
