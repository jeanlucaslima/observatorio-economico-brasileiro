import { UNADJUSTED, type Adjust } from './adjust'
import { parseDay, toIso, type Day } from './calendar'
import type { Basis, Transform } from './transform'

/** Slots 0 to 7 are the validated categorical hues, slot 8 is a neutral ink. */
export const COLOR_COUNT = 9
export const MAX_SERIES = 12

export interface WorkspaceSeries {
  id: string
  color: number
  visible: boolean
  pane: number
  ownScale: boolean
  /** `steps` draws each value across its whole period. */
  style: 'line' | 'steps'
  /** Done before `transform`. */
  adjust: Adjust
  transform: Transform
}

export interface Workspace {
  version: 1
  name: string
  series: WorkspaceSeries[]
  /** Null shows everything. */
  range: { from: Day; to: Day } | null
  asOf: string | null
  recordedBy: string | null
  bridgeGaps: boolean
  /** Relative pane heights, top to bottom. Empty means equal. */
  paneHeights: number[]
}

export const EMPTY: Workspace = {
  version: 1, name: 'Untitled workspace', series: [], range: null, asOf: null, recordedBy: null,
  bridgeGaps: false, paneHeights: [],
}

export function newSeries(workspace: Workspace, id: string, pane: number): WorkspaceSeries {
  const used = new Set(workspace.series.map((s) => s.color))
  const free = Array.from({ length: COLOR_COUNT }, (_, i) => i).find((i) => !used.has(i))
  return { id, color: free ?? COLOR_COUNT - 1, visible: true, pane, ownScale: false, style: 'line', adjust: UNADJUSTED, transform: { kind: 'original' } }
}

export function updateSeries(workspace: Workspace, id: string, change: Partial<WorkspaceSeries>): Workspace {
  return { ...workspace, series: workspace.series.map((s) => (s.id === id ? { ...s, ...change } : s)) }
}

export function moveSeries(workspace: Workspace, id: string, by: -1 | 1): Workspace {
  const from = workspace.series.findIndex((s) => s.id === id)
  const to = from + by
  if (from < 0 || to < 0 || to >= workspace.series.length) return workspace
  const series = [...workspace.series]
  series.splice(to, 0, ...series.splice(from, 1))
  return { ...workspace, series }
}

// Saved state may come from an older version, a pasted link or a person editing it, so nothing in it is trusted.

export function serialize(workspace: Workspace): string {
  return JSON.stringify(workspace, (key, value: unknown) =>
    ['from', 'to', 'reference'].includes(key) && typeof value === 'number' ? toIso(value) : value)
}

/**
 * Null if `text` is not a workspace or none of its series can be read. Otherwise invalid parts fall back to
 * their defaults and invalid series are left out.
 */
export function deserialize(text: string): Workspace | null {
  let raw: unknown
  try {
    raw = JSON.parse(text)
  } catch {
    return null
  }
  if (!isRecord(raw) || raw.version !== 1 || !Array.isArray(raw.series)) return null
  const seen = new Set<string>()
  const series: WorkspaceSeries[] = []
  for (const item of raw.series) {
    const parsed = readSeries(item)
    if (!parsed || seen.has(parsed.id) || series.length === MAX_SERIES) continue
    seen.add(parsed.id)
    series.push(parsed)
  }
  if (raw.series.length && !series.length) return null
  return {
    version: 1,
    name: typeof raw.name === 'string' ? raw.name.slice(0, 120) : EMPTY.name,
    series,
    range: readRange(raw.range),
    asOf: typeof raw.asOf === 'string' && parseDay(raw.asOf) !== null ? raw.asOf : null,
    recordedBy: typeof raw.recordedBy === 'string' && isInstant(raw.recordedBy) ? raw.recordedBy : null,
    bridgeGaps: raw.bridgeGaps === true,
    paneHeights: Array.isArray(raw.paneHeights) && raw.paneHeights.every((h) => typeof h === 'number' && h > 0 && h < 1e5)
      ? raw.paneHeights as number[] : [],
  }
}

export function isInstant(text: string): boolean {
  return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})$/.test(text) && !Number.isNaN(Date.parse(text))
}

/** A series' global ID is base64 of `Series:internal-id`. */
export function seriesId(internal: string): string {
  return btoa(`Series:${internal}`)
}

export function internalId(id: string): string {
  try {
    return atob(id).replace(/^Series:/, '')
  } catch {
    return id
  }
}

function readSeries(raw: unknown): WorkspaceSeries | null {
  if (!isRecord(raw) || typeof raw.id !== 'string') return null
  if (!isSeriesId(raw.id)) return null
  return {
    id: raw.id,
    color: isIndex(raw.color, COLOR_COUNT) ? raw.color : 0,
    visible: raw.visible !== false,
    pane: isIndex(raw.pane, 100) ? raw.pane : 0,
    ownScale: raw.ownScale === true,
    style: raw.style === 'steps' ? 'steps' : 'line',
    adjust: readAdjust(raw.adjust),
    transform: readTransform(raw.transform) ?? { kind: 'original' },
  }
}

function isSeriesId(id: string): boolean {
  try {
    const text = atob(id)
    // The server knows one spelling only: other ones, such as without padding, would never load.
    return /^Series:\S+$/.test(text) && btoa(text) === id
  } catch {
    return false
  }
}

/** Workspaces saved before adjustments existed have none. */
function readAdjust(raw: unknown): Adjust {
  return isRecord(raw) ? { sum: raw.sum === true, real: raw.real === true } : UNADJUSTED
}

function readTransform(raw: unknown): Transform | null {
  if (!isRecord(raw)) return null
  if (raw.kind === 'rebase') {
    const reference = readDay(raw.reference)
    return reference === null ? null : { kind: 'rebase', reference }
  }
  if (raw.kind !== 'percent' && raw.kind !== 'difference') return null
  const basis = readBasis(raw.basis)
  return basis && { kind: raw.kind, basis }
}

function readBasis(raw: unknown): Basis | null {
  if (!isRecord(raw)) return null
  if (raw.type === 'previous' || raw.type === 'year') return { type: raw.type }
  const range = raw.type === 'interval' ? readRange(raw) : null
  return range && { type: 'interval', ...range }
}

function readRange(raw: unknown): { from: Day; to: Day } | null {
  if (!isRecord(raw)) return null
  const from = readDay(raw.from)
  const to = readDay(raw.to)
  return from !== null && to !== null && from < to ? { from, to } : null
}

function readDay(raw: unknown): Day | null {
  return typeof raw === 'string' ? parseDay(raw) : null
}

function isIndex(value: unknown, limit: number): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value < limit
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null
}
