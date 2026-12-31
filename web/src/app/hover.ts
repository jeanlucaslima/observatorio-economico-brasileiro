import { useSyncExternalStore } from 'react'
import type { Hover } from '../chart/HistoryChart'

/** The crosshair position. Kept outside React state so that moving it re-renders only what shows it. */
let current: Hover | null = null
const listeners = new Set<() => void>()

export function setHover(hover: Hover | null): void {
  current = hover
  for (const listener of listeners) listener()
}

export function useHover(): Hover | null {
  return useSyncExternalStore((listener) => {
    listeners.add(listener)
    return () => listeners.delete(listener)
  }, () => current)
}
