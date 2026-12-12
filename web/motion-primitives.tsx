import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { AppIcon, type IconName } from './icons'

export const SPRING_PILL = { type: 'spring', stiffness: 520, damping: 38, mass: 0.8 } as const
export const SPRING_LAYOUT = { type: 'spring', stiffness: 420, damping: 36, mass: 0.85 } as const
export const SPRING_DRAWER = { type: 'spring', stiffness: 440, damping: 38, mass: 0.9 } as const
export const EASE_QUINT = [0.22, 1, 0.36, 1] as const
export const EASE_EXIT = [0.4, 0, 1, 1] as const

export interface SegmentOption<T extends string | boolean> {
  value: T
  label: ReactNode
  icon?: IconName
}

export function Segmented<T extends string | boolean>({
  options,
  value,
  onChange,
  ariaLabel,
  className,
}: {
  options: SegmentOption<T>[]
  value: T
  onChange: (next: T) => void
  ariaLabel?: string
  className?: string
}) {
  const pillId = useId()
  return (
    <div className={'segments' + (className ? ' ' + className : '')} aria-label={ariaLabel}>
      {options.map(option => {
        const active = option.value === value
        return (
          <button
            type="button"
            key={String(option.value)}
            aria-pressed={active}
            onClick={() => onChange(option.value)}
          >
            {active && (
              <motion.span
                layoutId={pillId}
                className="segment-pill"
                transition={SPRING_PILL}
                aria-hidden="true"
              />
            )}
            <span className="segment-label">
              {option.icon && <AppIcon name={option.icon} tier="xs" size={15} />}
              {option.label}
            </span>
          </button>
        )
      })}
    </div>
  )
}

export function Collapsible({
  title,
  defaultOpen = false,
  open: controlledOpen,
  onToggle,
  className,
  buttonTrigger = false,
  children,
}: {
  title: ReactNode
  defaultOpen?: boolean
  open?: boolean
  onToggle?: (next: boolean) => void
  className?: string
  buttonTrigger?: boolean
  children: ReactNode
}) {
  const [internalOpen, setInternalOpen] = useState(defaultOpen)
  const isOpen = controlledOpen ?? internalOpen
  const toggle = () => {
    const next = !isOpen
    if (controlledOpen === undefined) setInternalOpen(next)
    onToggle?.(next)
  }
  return (
    <div className={'collapsible' + (isOpen ? ' is-open' : '') + (className ? ' ' + className : '')}>
      <button
        type="button"
        className={buttonTrigger ? 'collapsible-btn' : 'collapsible-summary'}
        aria-expanded={isOpen}
        onClick={toggle}
      >
        <AppIcon name="chevronDown" tier="xs" size={15} className={'chevron' + (isOpen ? ' open' : '')} />
        <span>{title}</span>
      </button>
      <AnimatePresence initial={false}>
        {isOpen && (
          <motion.div
            key="content"
            initial={{ height: 0, opacity: 0 }}
            animate={{ height: 'auto', opacity: 1, transition: { duration: 0.22, ease: EASE_QUINT } }}
            exit={{ height: 0, opacity: 0, transition: { duration: 0.16, ease: EASE_EXIT } }}
            style={{ overflow: 'hidden' }}
          >
            <div className="collapsible-body">{children}</div>
          </motion.div>
        )}
      </AnimatePresence>
    </div>
  )
}

function ModalDialogSurface({
  title,
  locked,
  wide,
  close,
  children,
}: {
  title: string
  locked?: boolean
  wide?: boolean
  close: () => void
  children: ReactNode
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const isMobile = typeof window !== 'undefined' && window.matchMedia('(max-width: 767px)').matches
  const enterOffset = isMobile ? { y: '100%', x: 0 } : { x: '100%', y: 0 }

  useEffect(() => {
    const el = ref.current
    if (el && !el.open) el.showModal()
  }, [])

  return (
    <motion.dialog
      ref={ref}
      className={wide ? 'wide-dialog' : undefined}
      aria-labelledby="drawer-title"
      initial={{ ...enterOffset, opacity: 0.88 }}
      animate={{ x: 0, y: 0, opacity: 1, transition: SPRING_DRAWER }}
      exit={{ ...enterOffset, opacity: 0, transition: { duration: 0.15, ease: EASE_EXIT } }}
      onClick={e => {
        if (e.target === ref.current && !locked) close()
      }}
      onCancel={e => {
        e.preventDefault()
        if (!locked) close()
      }}
    >
      <div className="split">
        <h2 id="drawer-title">{title}</h2>
        <button type="button" className="icon-btn" disabled={locked} onClick={close}>
          <AppIcon name="close" tier="sm" size={15} />
          <span>关闭</span>
        </button>
      </div>
      {children}
    </motion.dialog>
  )
}

export function AnimatedDialog({
  open,
  title,
  locked,
  wide,
  close,
  children,
}: {
  open: boolean
  title: string
  locked?: boolean
  wide?: boolean
  close: () => void
  children: ReactNode
}) {
  return (
    <AnimatePresence>
      {open && (
        <ModalDialogSurface key="modal-drawer" title={title} locked={locked} wide={wide} close={close}>
          {children}
        </ModalDialogSurface>
      )}
    </AnimatePresence>
  )
}

export function Banner({
  tone = 'info',
  role,
  children,
}: {
  tone?: 'info' | 'warn' | 'error'
  role?: 'status' | 'alert'
  children: ReactNode
}) {
  const icon: IconName = tone === 'error' ? 'error' : tone === 'warn' ? 'warn' : 'info'
  return (
    <motion.div
      className={'banner ' + tone}
      role={role}
      initial={{ opacity: 0, y: -4 }}
      animate={{ opacity: 1, y: 0 }}
      exit={{ opacity: 0, y: -4 }}
      transition={{ duration: 0.16, ease: EASE_QUINT }}
    >
      <AppIcon name={icon} tier="sm" className="banner-icon" />
      <div className="banner-body">{children}</div>
    </motion.div>
  )
}

export function MaskedValue({
  hidden,
  className,
  children,
}: {
  hidden: boolean
  className?: string
  children: ReactNode
}) {
  return (
    <AnimatePresence mode="wait" initial={false}>
      <motion.span
        key={hidden ? 'masked' : 'visible'}
        className={className}
        initial={{ opacity: 0, y: 3, filter: 'blur(2px)' }}
        animate={{ opacity: 1, y: 0, filter: 'blur(0px)' }}
        exit={{ opacity: 0, y: -3, filter: 'blur(2px)' }}
        transition={{ duration: 0.13, ease: EASE_QUINT }}
        style={{ display: 'inline-block' }}
      >
        {children}
      </motion.span>
    </AnimatePresence>
  )
}
