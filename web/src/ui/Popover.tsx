import { useEffect, useRef, useState, type ReactNode } from 'react'

/** A button that opens a panel. Escape and clicks elsewhere close it. */
export function Popover({ label, className, children }: { label: ReactNode; className?: string; children(close: () => void): ReactNode }) {
  const [open, setOpen] = useState(false)
  const root = useRef<HTMLDivElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    if (!open) return
    const outside = (e: PointerEvent) => { if (!root.current?.contains(e.target as Node)) setOpen(false) }
    document.addEventListener('pointerdown', outside)
    return () => document.removeEventListener('pointerdown', outside)
  }, [open])
  const close = () => {
    setOpen(false)
    button.current?.focus()
  }
  return (
    <div ref={root} className={`popover ${className ?? ''}`} onKeyDown={(e) => { if (e.key === 'Escape' && open) close() }}>
      <button ref={button} type="button" aria-expanded={open} onClick={() => setOpen(!open)}>{label}</button>
      {open && <div className="popover-panel">{children(close)}</div>}
    </div>
  )
}
