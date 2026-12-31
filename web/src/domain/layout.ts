import type { DisplayUnit } from './units'

export interface PlacedSeries {
  id: string
  indicatorId: string
  pane: number
  unit: DisplayUnit
  /** Gives the series a scale of its own even if another one in the pane has the same unit. */
  ownScale: boolean
}

export interface Axis {
  side: 'left' | 'right'
  key: string
  label: string
  /** Set if different indicators share a unit that leaves open whether they are comparable. */
  caution: string | null
  seriesIds: string[]
}

export interface PaneLayout {
  /** The pane number the user chose. Overflow panes repeat the number they came from. */
  pane: number
  overflow: boolean
  axes: Axis[]
}

/**
 * Groups series into panes with at most two scales each: right first, then left. Series whose unit does not
 * fit go to an extra pane below, so different units never share a scale.
 */
export function arrangePanes(series: readonly PlacedSeries[]): PaneLayout[] {
  const result: PaneLayout[] = []
  for (const pane of [...new Set(series.map((s) => s.pane))].sort((a, b) => a - b)) {
    const groups = new Map<string, PlacedSeries[]>()
    for (const s of series.filter((s) => s.pane === pane)) {
      const key = scaleKey(s)
      groups.set(key, [...(groups.get(key) ?? []), s])
    }
    const axes = [...groups].map(([key, members], i): Axis => ({
      side: i % 2 === 0 ? 'right' : 'left',
      key,
      label: [...new Set(members.map((m) => m.unit.label))].join(' / '),
      caution: new Set(members.map((m) => m.indicatorId)).size > 1 ? members.find((m) => m.unit.caution)?.unit.caution ?? null : null,
      seriesIds: members.map((m) => m.id),
    }))
    for (let i = 0; i < axes.length; i += 2) {
      result.push({ pane, overflow: i > 0, axes: axes.slice(i, i + 2) })
    }
  }
  return result
}

function scaleKey(s: PlacedSeries): string {
  return s.ownScale ? `own:${s.id}` : s.unit.key
}

/**
 * Where a new series goes: with series of the same unit if there are any, otherwise in a pane of its own.
 * `taken` lists the panes of all series, since the unit of one still loading may not be known.
 */
export function paneForNew(existing: readonly PlacedSeries[], unit: DisplayUnit, taken: readonly number[]): number {
  const match = existing.find((s) => !s.ownScale && s.unit.key === unit.key)
  if (match) return match.pane
  return Math.max(-1, ...taken) + 1
}

/** One pane per unit, in order of first appearance. */
export function panesByUnit(series: readonly PlacedSeries[]): number[] {
  const keys = [...new Set(series.map(scaleKey))]
  return series.map((s) => keys.indexOf(scaleKey(s)))
}
