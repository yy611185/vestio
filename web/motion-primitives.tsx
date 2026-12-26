import { AnimatePresence, LayoutGroup, animate, motion, useIsPresent, useMotionValue, useReducedMotion } from 'motion/react'
import { useLayoutEffect, useEffect, useId, useRef, useState, type PointerEvent as ReactPointerEvent, type ReactNode } from 'react'
import { AppIcon, type IconName, type IconTier } from './icons'

// Unified Apple-grade critically damped motion tokens (aligned with Android MotionTokens.kt)
export const EASE_ENTER = [0.22, 1, 0.36, 1] as const
export const EASE_QUINT = EASE_ENTER
export const EASE_EXIT = [0.4, 0, 1, 1] as const

export const SPRING_MICRO = { type: 'spring', stiffness: 680, damping: 44, mass: 0.7 } as const
export const SPRING_SWITCH = { type: 'spring', stiffness: 520, damping: 40, mass: 0.8 } as const
export const SPRING_REVEAL = { type: 'spring', stiffness: 400, damping: 38, mass: 0.9 } as const
export const SPRING_SHEET = { type: 'spring', stiffness: 420, damping: 40, mass: 0.95 } as const

// Backward-compatible aliases
export const SPRING_PILL = SPRING_SWITCH
export const SPRING_LAYOUT = SPRING_REVEAL
export const SPRING_DRAWER = SPRING_SHEET

export const TRANSITION_MICRO = { duration: 0.11, ease: EASE_ENTER } as const
export const TRANSITION_SWITCH = { duration: 0.16, ease: EASE_ENTER } as const
export const TRANSITION_ENTER = { duration: 0.2, ease: EASE_ENTER } as const
export const TRANSITION_EXIT = { duration: 0.14, ease: EASE_EXIT } as const
export const TRANSITION_DATA = { duration: 0.36, ease: EASE_ENTER } as const

export function useMediaQuery(query: string, enabled = true) {
  const [matches, setMatches] = useState(() =>
    typeof window !== 'undefined' && typeof window.matchMedia === 'function'
      ? window.matchMedia(query).matches
      : false
  )
  useEffect(() => {
    if (!enabled || typeof window === 'undefined' || typeof window.matchMedia !== 'function') return
    const mq = window.matchMedia(query)
    const update = () => setMatches(mq.matches)
    update()
    mq.addEventListener('change', update)
    return () => mq.removeEventListener('change', update)
  }, [query, enabled])
  return matches
}

export interface SegmentOption<T extends string | boolean> {
  value: T
  label: ReactNode
  icon?: IconName
  disabled?: boolean
}

export function Segmented<T extends string | boolean>({
  options,
  value,
  onChange,
  ariaLabel,
  className,
  tabs,
}: {
  tabs?: boolean
  options: SegmentOption<T>[]
  value: T
  onChange: (next: T) => void
  ariaLabel?: string
  className?: string
}) {
  const pillId = useId()
  return (
    <LayoutGroup id={pillId}>
      <motion.div layoutScroll role={tabs ? 'tablist' : undefined} className={'segments' + (className ? ' ' + className : '')} aria-label={ariaLabel}>
        {options.map(option => {
          const active = option.value === value
          return (
            <button
              type="button"
              key={String(option.value)}
              disabled={option.disabled}
              role={tabs ? 'tab' : undefined}
              aria-selected={tabs ? active : undefined}
              aria-pressed={tabs ? undefined : active}
              onKeyDown={tabs ? e => {
                if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(e.key)) return
                e.preventDefault()
                const buttons = Array.from(e.currentTarget.parentElement!.querySelectorAll<HTMLButtonElement>('button:enabled'))
                const next = buttons.indexOf(e.currentTarget) + (e.key === 'ArrowRight' ? 1 : -1)
                buttons.at(e.key === 'Home' ? 0 : e.key === 'End' ? -1 : next % buttons.length)?.focus()
              } : undefined}
              onClick={() => onChange(option.value)}
            >
              {active && (
                <motion.span
                  layoutId="selection"
                  className="segment-pill"
                  transition={SPRING_SWITCH}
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
      </motion.div>
    </LayoutGroup>
  )
}

export function PillStrip<T extends string>({
  options,
  value,
  onChange,
  ariaLabel,
  role,
  className,
}: {
  options: { value: T; label: ReactNode }[]
  value: T
  onChange: (next: T) => void
  ariaLabel?: string
  role?: 'group'
  className?: string
}) {
  const pillId = useId()
  return (
    <LayoutGroup id={pillId}>
      <motion.div layoutScroll
        className={'pill-strip' + (className ? ' ' + className : '')}
        role={role}
        aria-label={ariaLabel}
      >
        {options.map(option => {
          const active = option.value === value
          return (
            <button
              type="button"
              key={option.value || '__all__'}
              aria-pressed={active}
              onClick={() => onChange(option.value)}
            >
              {active && (
                <motion.span
                  layoutId="selection"
                  className="pill-strip-bg"
                  transition={SPRING_SWITCH}
                  aria-hidden="true"
                />
              )}
              <span className="pill-strip-label">{option.label}</span>
            </button>
          )
        })}
      </motion.div>
    </LayoutGroup>
  )
}

export function ExpandSection({
  open,
  className,
  children,
}: {
  open: boolean
  className?: string
  children: ReactNode
}) {
  const reduced = useReducedMotion()
  return (
    <AnimatePresence initial={false}>
      {open && (
        <motion.div
          key="expand"
          className={className}
          initial={reduced ? { opacity: 0 } : { height: 0, opacity: 0 }}
          animate={reduced ? { opacity: 1, transition: TRANSITION_MICRO } : { height: 'auto', opacity: 1, transition: TRANSITION_ENTER }}
          exit={reduced ? { opacity: 0, transition: { duration: 0.08 } } : { height: 0, opacity: 0, transition: TRANSITION_EXIT }}
          style={{ overflow: 'hidden', minWidth: 0 }}
        >
          {children}
        </motion.div>
      )}
    </AnimatePresence>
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
  const reduced = useReducedMotion()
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
            initial={reduced ? { opacity: 0 } : { height: 0, opacity: 0 }}
            animate={reduced ? { opacity: 1, transition: TRANSITION_MICRO } : { height: 'auto', opacity: 1, transition: TRANSITION_ENTER }}
            exit={reduced ? { opacity: 0, transition: { duration: 0.08 } } : { height: 0, opacity: 0, transition: TRANSITION_EXIT }}
            style={{ overflow: 'hidden' }}
          >
            <div className="collapsible-body">{children}</div>
          </motion.div>
        )}
      </AnimatePresence>
    </div>
  )
}

// Replace the label immediately so assistive technology only sees the new action.
export function ActionLabel({ children }: { children: string }) {
  const reduced = useMediaQuery('(prefers-reduced-motion: reduce)')
  if (reduced) return <span>{children}</span>
  return (
    <AnimatePresence initial={false}>
      <motion.span key={children} initial={{ opacity: 0.4, y: 3 }} animate={{ opacity: 1, y: 0 }}
        transition={TRANSITION_SWITCH}>
        {children}
      </motion.span>
    </AnimatePresence>
  )
}

function ModalDialogSurface({
  title,
  locked,
  hubTabs,
  variant,
  headerTabs,
  panelIndex,
  close,
  children,
}: {
  title: string
  locked?: boolean
  hubTabs?: ReactNode
  variant?: 'trade' | 'alerts'
  headerTabs?: ReactNode
  panelIndex?: number
  close: () => void | false
  children: ReactNode
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const closing = !useIsPresent()
  // Switching the y motion value mid-exit can leave an invisible native modal open.
  const isMobile = useMediaQuery('(max-width: 767px)', !closing)
  const reduced = useMediaQuery('(prefers-reduced-motion: reduce)', !closing)
  const dragY = useMotionValue(0)
  const gesture = useRef<{
    id: number
    startY: number
    startX: number
    lastY: number
    lastTime: number
    velocityY: number
    active: boolean
    decided: boolean
  } | null>(null)

  const shade = variant === 'trade' ? 0.31 : 0.45
  const setBackdropAlpha = (alpha: number) => {
    ref.current?.style.setProperty('--backdrop-alpha', alpha.toFixed(3))
  }

  useLayoutEffect(() => {
    const el = ref.current
    if (el && !el.open) el.showModal()
    return () => {
      gesture.current = null
      // Let the native dialog restore the opener's focus after the exit animation.
      el?.close()
    }
  }, [])

  useLayoutEffect(() => { setBackdropAlpha(shade) }, [shade])

  // Only animate the newly selected panel. An outgoing form must never
  // linger in the DOM with stale inputs, focus targets or submit handlers.
  const lastPanel = useRef(panelIndex)
  useLayoutEffect(() => {
    const previous = lastPanel.current
    lastPanel.current = panelIndex
    if (closing || reduced || previous == null || panelIndex == null || panelIndex === previous) return
    const body = ref.current?.querySelector('.dialog-body')
    if (!body) return
    const shift = panelIndex > previous ? 12 : -12
    const entrance = body.animate([
      { opacity: .55, translate: `${shift}px 0` },
      { opacity: 1, translate: '0 0' },
    ], { duration: 180, easing: 'cubic-bezier(.22, 1, .36, 1)' })
    return () => entrance.cancel()
  }, [panelIndex, reduced, closing])

  const requestClose = () => {
    if (locked || closing) return
    // A dirty form stays open for confirmation. Otherwise exit from the drag
    // position instead of springing back before sliding off the screen.
    if (close() === false) {
      setBackdropAlpha(shade)
      if (dragY.get()) animate(dragY, 0, SPRING_SHEET)
    }
  }

  const atTop = (el: HTMLDialogElement) =>
    el.scrollTop <= 1 && (el.querySelector('.dialog-body')?.scrollTop ?? 0) <= 1

  const onPointerDown = (e: ReactPointerEvent<HTMLDialogElement>) => {
    if (!isMobile || reduced || closing || locked || !e.isPrimary || e.button !== 0) return
    const target = e.target as HTMLElement | null
    if (!target?.closest('.sheet-grabber, #drawer-title')) return
    const el = ref.current
    if (!el || !atTop(el)) return
    gesture.current = {
      id: e.pointerId,
      startY: e.clientY,
      startX: e.clientX,
      lastY: e.clientY,
      lastTime: performance.now(),
      velocityY: 0,
      active: false,
      decided: false,
    }
  }

  const onPointerMove = (e: ReactPointerEvent<HTMLDialogElement>) => {
    const g = gesture.current
    const el = ref.current
    if (!g || g.id !== e.pointerId || !el) return
    const dy = e.clientY - g.startY
    const dx = e.clientX - g.startX
    if (!g.decided) {
      if (Math.abs(dy) < 7 && Math.abs(dx) < 7) return
      g.decided = true
      if (dy > 0 && Math.abs(dy) > Math.abs(dx) * 1.15 && atTop(el)) {
        dragY.stop()
        el.classList.add('dragging')
        g.active = true
        try { el.setPointerCapture(e.pointerId) } catch {}
      } else {
        gesture.current = null
        return
      }
    }
    if (!g.active) return
    const now = performance.now()
    const dt = Math.max(1, now - g.lastTime)
    g.velocityY = ((e.clientY - g.lastY) / dt) * 1000
    g.lastY = e.clientY
    g.lastTime = now

    const offset = locked
      ? Math.max(0, dy) * 0.12
      : dy >= 0
        ? dy
        : dy * 0.14
    dragY.set(offset)
    if (!locked) {
      const progress = Math.min(1, Math.max(0, offset / 320))
      setBackdropAlpha(shade * (1 - progress))
    }
  }

  const finishGesture = (e: ReactPointerEvent<HTMLDialogElement>, cancelled = false) => {
    const g = gesture.current
    const el = ref.current
    if (!g || g.id !== e.pointerId) return
    gesture.current = null
    if (el && el.hasPointerCapture?.(e.pointerId)) {
      try { el.releasePointerCapture(e.pointerId) } catch {}
    }
    if (!g.active) return
    el?.classList.remove('dragging')
    const currentY = dragY.get()
    if (!cancelled && !locked && (currentY > 92 || (performance.now() - g.lastTime < 80 && g.velocityY > 520))) {
      requestClose()
    } else {
      animate(dragY, 0, SPRING_SHEET)
      setBackdropAlpha(shade)
    }
  }

  const animation = reduced ? {
    initial: { opacity: 0 },
    animate: { opacity: 1, transition: TRANSITION_MICRO },
    exit: { opacity: 0, transition: { duration: 0.08 } },
  } : isMobile ? {
    initial: { opacity: .94, y: '100%', scale: .96 },
    animate: { opacity: 1, y: 0, scale: 1, transition: SPRING_SHEET },
    exit: { opacity: .7, y: '100%', scale: .96, transition: { duration: .18, ease: EASE_EXIT } },
  } : variant === 'alerts' ? {
    initial: { opacity: 0, x: '100%' },
    animate: { opacity: 1, x: 0, transition: TRANSITION_ENTER },
    exit: { opacity: 0, x: '100%', transition: TRANSITION_EXIT },
  } : {
    initial: { opacity: 0, scale: 0.96, y: 8 },
    animate: { opacity: 1, scale: 1, y: 0, transition: TRANSITION_ENTER },
    exit: { opacity: 0, scale: 0.97, y: 6, transition: TRANSITION_EXIT },
  }

  return (
    <motion.dialog
      ref={ref}
      inert={closing}
      className={'modal-dialog' + (variant ? ' ' + variant + '-dialog' : '') + (hubTabs ? ' create-hub' : '') + (closing ? ' is-closing' : '')}
      aria-labelledby="drawer-title"
      style={isMobile ? { y: dragY } : undefined}
      {...animation}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={e => finishGesture(e, false)}
      onPointerCancel={e => finishGesture(e, true)}
      onClick={e => {
        if (e.target !== ref.current || locked) return
        const rect = e.currentTarget.getBoundingClientRect()
        if (e.clientX < rect.left || e.clientX > rect.right || e.clientY < rect.top || e.clientY > rect.bottom) requestClose()
      }}
      onCancel={e => {
        e.preventDefault()
        if (!locked) requestClose()
      }}
    >
      {isMobile && <div className="sheet-grabber" aria-hidden="true" />}
      <div className="split dialog-header">
        <h2 id="drawer-title">{variant && <AppIcon name={variant === 'alerts' ? 'bell' : 'penLine'} tier="lg" />}{title}</h2>
        {headerTabs}
        <button type="button" className="icon-btn" disabled={locked} onClick={requestClose}>
          <AppIcon name="close" tier="sm" size={15} />
          <span className="sr-only">关闭</span>
        </button>
      </div>
      {hubTabs}
      {hubTabs || variant === 'trade' ? children : <div className="dialog-body">{children}</div>}
    </motion.dialog>
  )
}

export function AnimatedDialog({
  open,
  title,
  locked,
  hubTabs,
  variant,
  headerTabs,
  panelIndex,
  close,
  children,
}: {
  open: boolean
  title: string
  locked?: boolean
  hubTabs?: ReactNode
  variant?: 'trade' | 'alerts'
  headerTabs?: ReactNode
  panelIndex?: number
  close: () => void | false
  children: ReactNode
}) {
  return (
    <AnimatePresence>
      {open && (
        <ModalDialogSurface key="modal-drawer" title={title} locked={locked} hubTabs={hubTabs} variant={variant} headerTabs={headerTabs} panelIndex={panelIndex} close={close}>
          {children}
        </ModalDialogSurface>
      )}
    </AnimatePresence>
  )
}

function ConfirmDialogSurface({
  title,
  message,
  confirmLabel,
  danger,
  busy,
  onConfirm,
  onCancel,
}: {
  title: string
  message: ReactNode
  confirmLabel: string
  danger?: boolean
  busy?: boolean
  onConfirm: () => void
  onCancel: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const reduced = useMediaQuery('(prefers-reduced-motion: reduce)')
  const closing = !useIsPresent()

  useLayoutEffect(() => {
    const el = ref.current
    if (el && !el.open) el.showModal()
    return () => el?.close()
  }, [])

  const requestCancel = () => {
    if (busy || closing) return
    onCancel()
  }

  return (
    <motion.dialog
      ref={ref}
      inert={closing}
      className={'confirm-dialog' + (closing ? ' is-closing' : '')}
      aria-labelledby="confirm-dialog-title"
      initial={reduced ? { opacity: 0 } : { opacity: 0, scale: 0.96, y: 6 }}
      animate={{ opacity: 1, scale: 1, y: 0, transition: TRANSITION_SWITCH }}
      exit={reduced ? { opacity: 0, transition: { duration: 0.08 } } : { opacity: 0, scale: 0.96, y: 4, transition: { duration: 0.12, ease: EASE_EXIT } }}
      onClick={e => {
        if (busy || e.target !== ref.current) return
        const rect = ref.current?.getBoundingClientRect()
        if (!rect) return
        const outside = e.clientX < rect.left || e.clientX > rect.right || e.clientY < rect.top || e.clientY > rect.bottom
        if (outside) requestCancel()
      }}
      onCancel={e => {
        e.preventDefault()
        if (!busy) requestCancel()
      }}
    >
      <h2 id="confirm-dialog-title">{title}</h2>
      <div className="confirm-body">{message}</div>
      <div className="actions confirm-actions">
        <button type="button" disabled={busy} onClick={requestCancel}>取消</button>
        <button type="button" className={danger ? 'danger-primary' : 'primary'} disabled={busy || closing} onClick={onConfirm}>
          {busy && <AppIcon name="refresh" tier="xs" className="spin" />}
          <ActionLabel>{busy ? '处理中…' : confirmLabel}</ActionLabel>
        </button>
      </div>
    </motion.dialog>
  )
}

export function ConfirmDialog({
  open,
  title,
  message,
  confirmLabel = '确认',
  danger = true,
  busy = false,
  onConfirm,
  onCancel,
}: {
  open: boolean
  title: string
  message: ReactNode
  confirmLabel?: string
  danger?: boolean
  busy?: boolean
  onConfirm: () => void
  onCancel: () => void
}) {
  return (
    <AnimatePresence>
      {open && (
        <ConfirmDialogSurface
          key="confirm-dialog"
          title={title}
          message={message}
          confirmLabel={confirmLabel}
          danger={danger}
          busy={busy}
          onConfirm={onConfirm}
          onCancel={onCancel}
        />
      )}
    </AnimatePresence>
  )
}

export function Banner({
  tone = 'info',
  role,
  onDismiss,
  children,
}: {
  tone?: 'info' | 'warn' | 'error'
  role?: 'status' | 'alert'
  onDismiss?: () => void
  children: ReactNode
}) {
  const icon: IconName = tone === 'error' ? 'error' : tone === 'warn' ? 'warn' : 'info'
  const reduced = useReducedMotion()
  return (
    <motion.div
      className="banner-shell"
      initial={reduced ? { opacity: 0 } : { opacity: 0, height: 0, y: -3 }}
      animate={reduced ? { opacity: 1, transition: TRANSITION_MICRO } : { opacity: 1, height: 'auto', y: 0, transition: TRANSITION_ENTER }}
      exit={reduced ? { opacity: 0, transition: { duration: 0.08 } } : { opacity: 0, height: 0, y: -3, transition: TRANSITION_EXIT }}
      style={{ overflow: 'hidden' }}
    >
      <div className={'banner ' + tone} role={role}>
        <AppIcon name={icon} tier="sm" className="banner-icon" />
        <div className="banner-body">{children}</div>
        {onDismiss && (
          <button type="button" className="banner-close" aria-label="关闭提示" onClick={onDismiss}>
            <AppIcon name="close" tier="xs" size={14} />
          </button>
        )}
      </div>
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
  const reduced = useReducedMotion()
  // Drop the previous amount at 0ms when hiding; gently reveal when showing.
  return (
    <motion.span
      key={hidden ? 'masked' : 'visible'}
      className={className}
      initial={hidden ? false : reduced ? { opacity: 0 } : { opacity: 0, y: 2 }}
      animate={{ opacity: 1, y: 0 }}
      transition={TRANSITION_MICRO}
      style={{ display: 'inline-block' }}
    >
      {children}
    </motion.span>
  )
}

export function IconSwap({
  name,
  tier = 'sm',
  size,
  strokeWidth,
  className,
}: {
  name: IconName
  tier?: IconTier
  size?: number
  strokeWidth?: number
  className?: string
}) {
  const reduced = useReducedMotion()
  return (
    <span className="icon-swap" aria-hidden="true">
      <AnimatePresence mode="wait" initial={false}>
        <motion.span
          key={name}
          className="icon-swap-item"
          initial={reduced ? { opacity: 0 } : { opacity: 0, scale: 0.86 }}
          animate={{ opacity: 1, scale: 1 }}
          exit={reduced ? { opacity: 0 } : { opacity: 0, scale: 0.86 }}
          transition={TRANSITION_MICRO}
        >
          <AppIcon name={name} tier={tier} size={size} strokeWidth={strokeWidth} className={className} />
        </motion.span>
      </AnimatePresence>
    </span>
  )
}

export function SpinIcon({
  spinning,
  trigger = 0,
  tier = 'sm',
  className,
}: {
  spinning?: boolean
  trigger?: number
  tier?: IconTier
  className?: string
}) {
  const reduced = useReducedMotion()
  const rotate = useMotionValue(0)
  const animRef = useRef<ReturnType<typeof animate> | null>(null)
  const prevTrigger = useRef(trigger)

  useEffect(() => {
    animRef.current?.stop()
    if (spinning) {
      if (reduced) return
      const start = rotate.get()
      animRef.current = animate(rotate, start + 360, {
        duration: 0.76,
        ease: 'linear',
        repeat: Infinity,
        repeatType: 'loop',
      })
    } else {
      const current = rotate.get()
      const rem = ((current % 360) + 360) % 360
      if (rem > 1 && rem < 359) {
        const target = current + (360 - rem)
        animRef.current = animate(rotate, target, {
          duration: 0.24,
          ease: EASE_ENTER,
          onComplete: () => rotate.set(0),
        })
      } else {
        rotate.set(0)
      }
    }
    return () => {
      animRef.current?.stop()
    }
  }, [spinning, reduced, rotate])

  useEffect(() => {
    if (trigger === prevTrigger.current) return
    prevTrigger.current = trigger
    if (spinning || reduced) return
    animRef.current?.stop()
    const start = rotate.get()
    animRef.current = animate(rotate, start + 360, {
      duration: 0.42,
      ease: EASE_ENTER,
      onComplete: () => rotate.set(0),
    })
  }, [trigger, spinning, reduced, rotate])

  return (
    <motion.span
      className={'spin-icon' + (spinning && reduced ? ' pulse-subtle' : '')}
      style={{ rotate: reduced ? 0 : rotate, display: 'inline-flex', alignItems: 'center', justifyContent: 'center' }}
      aria-hidden="true"
    >
      <AppIcon name="refresh" tier={tier} className={className} />
    </motion.span>
  )
}

export function QuietSkeleton({ label, lines = 2 }: { label: string; lines?: number }) {
  return (
    <div className="skeleton-stack" role="status" aria-live="polite">
      <span className="sr-only">{label}</span>
      <div className="panel skeleton-hero" aria-hidden="true">
        <div className="skeleton-bar short" />
        <div className="skeleton-bar hero" />
        <div className="skeleton-grid">
          <div className="skeleton-bar" />
          <div className="skeleton-bar" />
          <div className="skeleton-bar" />
          <div className="skeleton-bar" />
        </div>
      </div>
      {lines > 0 && (
        <div className="bento" aria-hidden="true">
          {Array.from({ length: lines }, (_, i) => (
            <div className="panel skeleton-card" key={i}>
              <div className="skeleton-bar mid" />
              <div className="skeleton-bar" />
              <div className="skeleton-bar short" />
            </div>
          ))}
        </div>
      )}
    </div>
  )
}
