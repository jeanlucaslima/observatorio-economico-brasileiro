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

/** The workspace in a link, null if the link is damaged, undefined if the address holds none. */
function linked(): Workspace | null | undefined {
  return location.hash.startsWith(HASH) ? decode(location.hash.slice(HASH.length)) : undefined
}

/** Later edits would contradict the link, so it does not stay in the address. */
function removeLink(): void {
  if (location.hash.startsWith(HASH)) history.replaceState(null, '', location.pathname)
}

/** A link wins over the saved workspace. */
function initial(): { workspace: Workspace; replaced: Workspace | null; badLink: boolean } {
  const saved = stored()
  const link = linked()
  return { workspace: link ?? saved ?? EMPTY, replaced: link && saved?.series.length ? saved : null, badLink: link === null }
}

export function linkTo(workspace: Workspace): string {
  return `${location.origin}/${HASH}${encode(workspace)}`
}

export function useWorkspace() {
  const [start] = useState(initial)
  const [workspace, setWorkspace] = useState(start.workspace)
  /** What the last wholesale replacement removed, for undo. */
  const [replaced, setReplaced] = useState<Workspace | null>(start.replaced)
  const [badLink, setBadLink] = useState(start.badLink)
  /** Counts the times another workspace was opened, as opposed to edits of this one. */
  const [opened, setOpened] = useState(0)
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
    setOpened((n) => n + 1)
  }, [])
  const undo = useCallback(() => {
    if (replaced) setWorkspace(replaced)
    setReplaced(null)
    setOpened((n) => n + 1)
  }, [replaced])
  // A link pasted into the address bar of an open workspace changes only the hash and loads nothing.
  useEffect(() => {
    const open = () => {
      const link = linked()
      if (link === undefined) return
      removeLink()
      setBadLink(link === null)
      if (link) replace(link)
    }
    removeLink()
    window.addEventListener('hashchange', open)
    return () => window.removeEventListener('hashchange', open)
  }, [replace])
  const dismissLink = useCallback(() => setBadLink(false), [])
  return { workspace, setWorkspace, replace, replaced, undo, opened, badLink, dismissLink }
}
