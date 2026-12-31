import type { History } from '../api/series'
import { applyAdjusted, DEFLATOR, type Adjusted, type Deflator } from '../domain/adjust'
import { buildPath, type Path } from '../domain/gaps'
import { arrangePanes, type PaneLayout, type PlacedSeries } from '../domain/layout'
import type { Point } from '../domain/types'
import { seriesId, type Workspace, type WorkspaceSeries } from '../domain/workspace'
import type { HistoryState } from './useHistories'

/** A loaded series with its adjustment and transformation applied, ready to draw or tabulate. */
export interface SeriesView extends Adjusted {
  entry: WorkspaceSeries
  /** Position in the series list from 1. Tells apart series that share a colour. */
  number: number
  history: History
  path: Path
}

export const DEFLATOR_ID = seriesId(DEFLATOR)

/** What to load for a workspace: its series, and the price index if one of them needs it. */
export function neededIds({ series }: Workspace): string[] {
  const ids = series.map((s) => s.id)
  return series.some((s) => s.adjust.real) && !ids.includes(DEFLATOR_ID) ? [...ids, DEFLATOR_ID] : ids
}

type Result = Adjusted & { path: Path; index: readonly Point[] | null }

const cache = new WeakMap<History, Map<string, Result>>()

/** Remembers results, so changing one series does not calculate the others again. */
function calculate(history: History, { adjust, transform }: WorkspaceSeries, deflator: Deflator): Result {
  const { info, points } = history
  const known = cache.get(history) ?? new Map<string, Result>()
  cache.set(history, known)
  const key = JSON.stringify([adjust.real, adjust.sum, transform, adjust.real ? deflator?.problem : null])
  const index = adjust.real ? deflator?.points ?? null : null
  let result = known.get(key)
  if (!result || result.index !== index) {
    const adjusted = applyAdjusted(info, points, adjust, deflator, transform)
    result = { ...adjusted, path: buildPath(adjusted.transformed.points, info.frequency), index }
    known.set(key, result)
  }
  return result
}

function deflatorOf(histories: ReadonlyMap<string, HistoryState>): Deflator {
  const state = histories.get(DEFLATOR_ID)
  if (state?.status === 'ready') return { points: state.history.points, problem: null }
  if (state?.status === 'error') return { points: null, problem: `The IPCA index could not be loaded: ${state.message}` }
  return { points: null, problem: 'Loading the IPCA index.' }
}

export function viewsOf(workspace: Workspace, histories: ReadonlyMap<string, HistoryState>): SeriesView[] {
  const deflator = deflatorOf(histories)
  return workspace.series.flatMap((entry, i) => {
    const state = histories.get(entry.id)
    if (state?.status !== 'ready') return []
    const { prepared, transformed, path } = calculate(state.history, entry, deflator)
    return [{ entry, number: i + 1, history: state.history, prepared, transformed, path }]
  })
}

export function place(view: SeriesView): PlacedSeries {
  return { id: view.entry.id, indicatorId: view.history.info.indicator.id, pane: view.entry.pane, unit: view.transformed.unit, ownScale: view.entry.ownScale }
}

export function layoutOf(views: readonly SeriesView[]): PaneLayout[] {
  return arrangePanes(views.filter((v) => v.entry.visible && v.path.drawn.length).map(place))
}
