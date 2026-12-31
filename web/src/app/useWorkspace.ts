import { useCallback, useEffect, useState } from 'react'
import { deserialize, EMPTY, serialize, type Workspace } from '../domain/workspace'

const KEY = 'observatorio.workspace'
const HASH = '#w='

function encode(workspace: Workspace): string {
  const bytes = new TextEncoder().encode(serialize(workspace))
  return btoa(Array.from(bytes, (b) => String.fromCharCode(b)).join('')).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '')
}

function decode(text: string): Workspace | null {
  try {
    const binary = atob(text.replaceAll('-', '+').replaceAll('_', '/'))
    return deserialize(new TextDecoder().decode(Uint8Array.from(binary, (c) => c.charCodeAt(0))))
  } catch {
    return null
  }
}

function stored(): Workspace | null {
  try {
    return deserialize(localStorage.getItem(KEY) ?? '')
  } catch {
    return null
  }
}

/** A link wins over the saved workspace. The hash is then removed, because later edits would contradict it. */
function initial(): { workspace: Workspace; badLink: boolean; replaced: Workspace | null } {
  const saved = stored()
  if (!location.hash.startsWith(HASH)) return { workspace: saved ?? EMPTY, badLink: false, replaced: null }
  const linked = decode(location.hash.slice(HASH.length))
  if (linked) return { workspace: linked, badLink: false, replaced: saved?.series.length ? saved : null }
  return { workspace: saved ?? EMPTY, badLink: true, replaced: null }
}

export function linkTo(workspace: Workspace): string {
  return `${location.origin}/${HASH}${encode(workspace)}`
}

export function useWorkspace() {
  const [start] = useState(initial)
  const [workspace, setWorkspace] = useState(start.workspace)
  /** What the last wholesale replacement removed, for undo. */
  const [replaced, setReplaced] = useState<Workspace | null>(start.replaced)
  useEffect(() => {
    if (location.hash.startsWith(HASH)) history.replaceState(null, '', location.pathname)
  }, [])
  useEffect(() => {
    try {
      localStorage.setItem(KEY, serialize(workspace))
    } catch {
      // Without storage the workspace simply does not survive a reload.
    }
  }, [workspace])
  const replace = useCallback((next: Workspace) => {
    setWorkspace((current) => {
      setReplaced(current.series.length ? current : null)
      return next
    })
  }, [])
  const undo = useCallback(() => {
    if (replaced) setWorkspace(replaced)
    setReplaced(null)
  }, [replaced])
  return { workspace, setWorkspace, replace, replaced, undo, badLink: start.badLink }
}
