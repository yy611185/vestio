import { useLayoutEffect, useRef, useState } from 'react'
import { ArrowDownWideNarrow, Banknote, CalendarDays, CaseSensitive, ChevronDown, Percent, TrendingUp } from 'lucide-react'
import { sortFields, type HoldingSort } from './holding-order'

const icons = { name: CaseSensitive, value: Banknote, rate: Percent, pnl: TrendingUp, date: CalendarDays }
const keys = Object.keys(sortFields) as HoldingSort['key'][]

function direction({ key, ascending }: HoldingSort, short = false) {
  if (key === 'name') return ascending ? 'A → Z' : 'Z → A'
  if (key === 'date') return ascending ? short ? '旧 → 新' : '从旧到新' : short ? '新 → 旧' : '从新到旧'
  return ascending ? short ? '低 → 高' : '从低到高' : short ? '高 → 低' : '从高到低'
}

export function HoldingSortPicker({ sort, onChange }: { sort: HoldingSort; onChange: (value: HoldingSort) => void }) {
  const [open, setOpen] = useState(false)
  const trigger = useRef<HTMLButtonElement>(null)
  const panel = useRef<HTMLDialogElement>(null)
  function dismiss() {
    panel.current?.close()
    trigger.current?.focus({ preventScroll: true })
    setOpen(false)
  }
  useLayoutEffect(() => {
    if (!open) return
    const dialog = panel.current!
    dialog.showModal()
    function position() {
      const anchor = trigger.current!.getBoundingClientRect()
      const { offsetHeight: height, offsetWidth: width } = dialog
      const top = anchor.bottom + 8 + height <= window.innerHeight ? anchor.bottom + 8 : anchor.top - height - 8
      dialog.style.setProperty('--picker-top', Math.max(8, top) + 'px')
      dialog.style.setProperty('--picker-left', Math.max(8, anchor.right - width) + 'px')
    }
    position()
    dialog.querySelector<HTMLButtonElement>('[aria-pressed="true"]')?.focus({ preventScroll: true })
    window.addEventListener('resize', position)
    return () => {
      window.removeEventListener('resize', position)
      dialog.close()
    }
  }, [open])
  return <>
    <button ref={trigger} type="button" className="holding-sort" aria-label="持仓排序" aria-haspopup="dialog"
      aria-expanded={open} aria-description={sortFields[sort.key] + ' ' + direction(sort)} onClick={() => setOpen(true)}>
      <ArrowDownWideNarrow size={16} />{sortFields[sort.key]}
      <span>· {direction(sort)}</span><span>{direction(sort, true)}</span><ChevronDown size={15} />
    </button>
    {open && <dialog className="holding-picker" ref={panel} aria-label="持仓排序"
      onCancel={dismiss} onClick={event => {
        if (event.target !== event.currentTarget) return
        const { left, right, top, bottom } = event.currentTarget.getBoundingClientRect()
        if (event.clientX < left || event.clientX > right || event.clientY < top || event.clientY > bottom) dismiss()
      }}>
      <div className="picker-title"><strong>持仓排序</strong><button type="button" className="link" onClick={dismiss}>取消</button></div>
      {keys.map(key => {
        const Icon = icons[key]
        return <div className="picker-row" key={key}>
          <span><Icon size={16} />{sortFields[key]}</span>
          {[key === 'name', key !== 'name'].map(ascending => {
            const option = { key, ascending }
            return <button key={String(ascending)} type="button" aria-label={sortFields[key] + ' ' + direction(option)}
              aria-pressed={sort.key === key && sort.ascending === ascending}
              onClick={() => { onChange(option); dismiss() }}>{direction(option, true)}</button>
          })}
        </div>
      })}
    </dialog>}
  </>
}
