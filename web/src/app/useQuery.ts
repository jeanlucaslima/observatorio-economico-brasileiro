import { useEffect, useState } from 'react'

export type QueryState<T> =
  | { status: 'loading'; data: null }
  | { status: 'error'; data: null; message: string }
  | { status: 'ready'; data: T }

/** Runs `load` whenever `key` changes and ignores answers to earlier keys. */
export function useQuery<T>(key: string, load: (signal: AbortSignal) => Promise<T>) {
  const [result, setResult] = useState<{ key: string; state: QueryState<T> }>({ key: '', state: { status: 'loading', data: null } })
  const [attempt, setAttempt] = useState(0)
  useEffect(() => {
    const abort = new AbortController()
    setResult({ key, state: { status: 'loading', data: null } })
    load(abort.signal).then(
      (data) => { if (!abort.signal.aborted) setResult({ key, state: { status: 'ready', data } }) },
      (error: unknown) => {
        if (!abort.signal.aborted) {
          setResult({ key, state: { status: 'error', data: null, message: error instanceof Error ? error.message : String(error) } })
        }
      },
    )
    return () => abort.abort()
    // `load` is a new function on every render; `key` says when its meaning changes.
  }, [key, attempt])
  const state: QueryState<T> = result.key === key ? result.state : { status: 'loading', data: null }
  return { ...state, retry: () => setAttempt((a) => a + 1) }
}
