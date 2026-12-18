import { AnimatePresence, motion, useReducedMotion } from 'motion/react'
import { forwardRef, useId, useImperativeHandle, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react'
import { createPortal } from 'react-dom'
import { Search } from 'lucide-react'
import { AppIcon } from './icons'

type Option = { value: string; label: string; disabled?: boolean; badge?: string; keywords?: string }
type Placement = 'auto' | 'top' | 'bottom'

export const labelOptions = (labels: Record<string, string>) =>
  Object.entries(labels).map(([value, label]) => ({ value, label }))

function useOptions<T extends HTMLButtonElement | HTMLInputElement>(
  options: Option[], value: string, pick: (value: string) => void,
  placement: Placement, searchable: boolean, editable = false,
) {
  const id = useId()
  const trigger = useRef<T>(null)
  const panel = useRef<HTMLDivElement>(null)
  const search = useRef<HTMLInputElement>(null)
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState('')
  const [cursor, setCursor] = useState<string>()
  const [style, setStyle] = useState<React.CSSProperties>({})
  const reduced = useReducedMotion()
  const filter = query.trim().toLowerCase()
  const rows = filter ? options.filter(o => [o.label, o.keywords, o.badge].some(s => s?.toLowerCase().includes(filter))) : options
  const enabled = rows.filter(o => !o.disabled)
  const active = enabled.find(o => o.value === cursor) ?? enabled[0]
  const activeId = active && open ? id + '-' + rows.indexOf(active) : undefined

  function show(text = '') {
    setQuery(text)
    setCursor(text || editable ? undefined : value)
    setOpen(true)
  }
  function close() { setOpen(false) }
  function choose(option: Option) {
    if (option.disabled) return
    trigger.current?.focus({ preventScroll: true })
    close()
    if (value !== option.value) pick(option.value)
  }

  useLayoutEffect(() => {
    const anchor = trigger.current
    if (!open || !anchor) return
    const position = () => {
      const rect = anchor.getBoundingClientRect()
      const viewport = window.visualViewport
      const bottom = (viewport?.height ?? innerHeight) + (viewport?.offsetTop ?? 0)
      const above = rect.top - (viewport?.offsetTop ?? 0) - 14
      const below = bottom - rect.bottom - 14
      const preferred = Math.min(320, panel.current?.scrollHeight ?? 320)
      const up = placement === 'top' || (placement === 'auto' && below < preferred && above > below)
      const width = Math.min(document.documentElement.clientWidth - 16, placement === 'top' ? rect.width : Math.max(rect.width, 180))
      setStyle({
        left: Math.max(8, Math.min(rect.left, document.documentElement.clientWidth - width - 8)), width,
        maxHeight: Math.max(0, Math.min(320, up ? above : below)),
        ...(up ? { bottom: innerHeight - rect.top + 6 } : { top: rect.bottom + 6 }),
        transformOrigin: up ? 'bottom' : 'top',
      })
    }
    function outside(e: Event) {
      const el = e.target as Node
      if (!panel.current?.contains(el) && !anchor?.contains(el)) close()
    }
    position()
    search.current?.focus({ preventScroll: true })
    document.addEventListener('pointerdown', outside, true)
    document.addEventListener('focusin', outside)
    window.addEventListener('scroll', outside, true)
    window.addEventListener('resize', position)
    window.visualViewport?.addEventListener('resize', position)
    return () => {
      document.removeEventListener('pointerdown', outside, true)
      document.removeEventListener('focusin', outside)
      window.removeEventListener('scroll', outside, true)
      window.removeEventListener('resize', position)
      window.visualViewport?.removeEventListener('resize', position)
    }
  }, [open, placement])

  useLayoutEffect(() => {
    if (activeId) document.getElementById(activeId)?.scrollIntoView({ block: 'nearest' })
  }, [activeId, query])

  function keyDown(event: KeyboardEvent) {
    if (event.nativeEvent.isComposing) return
    const key = event.key
    if (open && (key === 'Escape' || key === 'Tab')) {
      if (key === 'Escape') { event.preventDefault(); event.stopPropagation() }
      if (event.target === search.current) trigger.current?.focus({ preventScroll: true })
      close()
      return
    }
    if (key === 'Enter' || (key === ' ' && !editable && event.target !== search.current)) {
      if (editable && (!open || !active)) return
      event.preventDefault()
      if (!open) show()
      else if (active) choose(active)
      return
    }
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(key)) return
    if (editable && (key === 'Home' || key === 'End')) return
    event.preventDefault()
    if (!open) {
      show()
      if (key === 'Home' || key === 'End') setCursor(options.filter(o => !o.disabled).at(key === 'Home' ? 0 : -1)?.value)
      return
    }
    if (!enabled.length) return
    const next = key === 'Home' ? 0 : key === 'End' ? -1 : enabled.indexOf(active) + (key === 'ArrowUp' ? -1 : 1)
    setCursor(enabled.at(next % enabled.length)?.value)
  }

  // The native modal is in the top layer. Keep its popup outside the scrolling form.
  const host = trigger.current?.closest('dialog') ?? document.body
  const popup = createPortal(<AnimatePresence>
    {open && <motion.div ref={panel} className="select-panel" style={style}
      initial={{ opacity: 0, scale: reduced ? 1 : .96 }}
      animate={{ opacity: 1, scale: 1, transition: { duration: reduced ? 0 : .16 } }}
      exit={{ opacity: 0, scale: reduced ? 1 : .97, pointerEvents: 'none', transition: { duration: reduced ? 0 : .11 } }}>
      {searchable && <div className="select-search">
        <Search size={16} aria-hidden />
        <input ref={search} aria-label="搜索选项" placeholder="搜索" value={query} autoComplete="off"
          role="combobox" aria-expanded aria-controls={id} aria-activedescendant={activeId}
          onKeyDown={keyDown} onChange={e => { setQuery(e.target.value); setCursor(undefined) }} />
      </div>}
      <div id={id} role="listbox">
        {!rows.length && <p className="muted">未找到匹配项</p>}
        {rows.map((o, index) => <div key={o.value} role="option" id={id + '-' + index}
          data-value={o.value} aria-selected={o.value === value} aria-disabled={o.disabled}
          className={active === o ? 'highlight' : undefined}
          onMouseDown={e => e.preventDefault()} onClick={() => choose(o)}>
          <span>{o.label}</span>
          {o.badge && <span className="badge info">{o.badge}</span>}
          {o.value === value && <AppIcon name="check" />}
        </div>)}
      </div>
    </motion.div>}
  </AnimatePresence>, host)
  return { trigger, popup, open, show, close, bindings: {
    role: 'combobox', 'aria-expanded': open, 'aria-controls': open ? id : undefined,
    'aria-activedescendant': activeId, onKeyDown: keyDown,
  } }
}

type SelectProps = {
  id?: string; label?: string; 'aria-label'?: string; className?: string
  name?: string; required?: boolean; disabled?: boolean; options: Option[]
  value?: string; defaultValue?: string; onChange?: (value: string) => void
  placement?: Placement; searchable?: boolean
}

export const CustomSelect = forwardRef<HTMLButtonElement, SelectProps>(function CustomSelect({
  options, label, name, required, disabled, value, defaultValue, onChange,
  placement = 'auto', searchable = options.length >= 8, className = '', ...props
}, ref) {
  const [local, setLocal] = useState(defaultValue ?? options[0]?.value)
  const selected = options.find(o => o.value === (value ?? local)) ?? (value === undefined ? options[0] : undefined)
  const current = selected?.value ?? ''
  const [invalid, setInvalid] = useState(false)
  const list = useOptions<HTMLButtonElement>(options, current, next => {
    setInvalid(false)
    setLocal(next)
    onChange?.(next)
  }, placement, searchable)
  useImperativeHandle(ref, () => list.trigger.current!)
  const control = <button aria-label={label} {...props} {...list.bindings} type="button" ref={list.trigger}
    className={'select-trigger ' + className} title={selected?.label} data-value={current}
    disabled={disabled} aria-required={required} aria-invalid={invalid && !current}
    onClick={() => list.open ? list.close() : list.show()}>
    <span>{selected?.label}</span>
    {selected?.badge && <span className="badge info">{selected.badge}</span>}
    <AppIcon name="chevronDown" className={'chevron' + (list.open ? ' open' : '')} />
  </button>
  return <>
    {label ? <label>{label}{control}</label> : control}
    {invalid && <small className="error" role="alert">请先选择{label ? `「${label}」` : '此项'}</small>}
    {/* Hidden inputs do not participate in constraint validation. */}
    {(name || required) && <input type={required ? 'text' : 'hidden'} tabIndex={-1} aria-hidden className="sr-only" autoComplete="off"
      name={name} disabled={disabled} required={required} value={current} onChange={() => {}}
      onInvalid={e => {
        e.preventDefault()
        setInvalid(true)
        // The browser otherwise moves focus to the next invalid native input.
        if (e.currentTarget.form?.querySelector('input:invalid,textarea:invalid') === e.currentTarget) {
          requestAnimationFrame(() => list.trigger.current?.focus())
        }
      }} />}
    {list.popup}
  </>
})

export function ComboboxInput({ options, label, value, onChange, ...props }: {
  options: string[]; label: string; value: string; onChange: (value: string) => void
  name: string; required?: boolean; maxLength?: number; placeholder?: string
}) {
  const list = useOptions<HTMLInputElement>(options.map(s => ({ value: s, label: s })), value, onChange, 'auto', false, true)
  return <label>{label}
    <input aria-label={label} {...props} {...list.bindings} ref={list.trigger} value={value} autoComplete="off" aria-autocomplete="list"
      onFocus={() => list.show()} onClick={() => { if (!list.open) list.show() }}
      onChange={e => { onChange(e.target.value); list.show(e.target.value) }} />
    {list.popup}
  </label>
}
