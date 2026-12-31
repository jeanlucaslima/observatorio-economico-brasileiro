import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { loadHistory, type Evidence, type History } from '../api/series'

export type HistoryState =
  | { status: 'loading' }
  | { status: 'error'; message: string }
  | { status: 'ready'; history: History }

interface Slot {
  state: HistoryState
  abort: AbortController
}

/**
 * Loads the histories of `ids` as known under `evidence`. Every answer is stored under the question it
 * belongs to, so a slow answer to an old question can never replace a newer one.
 */
export function useHistories(ids: readonly string[], evidence: Evidence) {
  const slots = useRef(new Map<string, Slot>())
  const [version, setVersion] = useState(0)
  const [attempt, setAttempt] = useState(0)
  const { asOf, recordedBy } = evidence
  const keyOf = useCallback((id: string) => JSON.stringify([id, asOf, recordedBy]), [asOf, recordedBy])
  const list = ids.join(' ')

  useEffect(() => {
    const changed = () => setVersion((v) => v + 1)
    const wanted = new Map(list.split(' ').filter(Boolean).map((id) => [keyOf(id), id]))
    for (const [key, slot] of slots.current) {
      if (wanted.has(key)) continue
      slot.abort.abort()
      slots.current.delete(key)
    }
    for (const [key, id] of wanted) {
      if (slots.current.has(key)) continue
      const slot: Slot = { state: { status: 'loading' }, abort: new AbortController() }
      slots.current.set(key, slot)
      loadHistory(id, { asOf, recordedBy }, slot.abort.signal).then(
        (history) => { slot.state = { status: 'ready', history } },
        (error: unknown) => { slot.state = { status: 'error', message: error instanceof Error ? error.message : String(error) } },
      ).then(() => { if (slots.current.get(key) === slot) changed() })
    }
    changed()
  }, [list, keyOf, asOf, recordedBy, attempt])

  const histories = useMemo(
    () => new Map(list.split(' ').filter(Boolean).map((id): [string, HistoryState] =>
      [id, slots.current.get(keyOf(id))?.state ?? { status: 'loading' }])),
    // `version` stands for the contents of the ref.
    [list, keyOf, version],
  )
  const retry = useCallback((id: string) => {
    slots.current.delete(keyOf(id))
    setAttempt((a) => a + 1)
  }, [keyOf])
  return { histories, retry }
}
