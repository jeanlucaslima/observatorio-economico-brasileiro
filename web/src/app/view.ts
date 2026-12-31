import type { History } from '../api/series'
import { buildPath, type Path } from '../domain/gaps'
import { arrangePanes, type PaneLayout, type PlacedSeries } from '../domain/layout'
import { applyTransform, type Transform, type Transformed } from '../domain/transform'
import type { Workspace, WorkspaceSeries } from '../domain/workspace'
import type { HistoryState } from './useHistories'

/** A loaded series with its transformation applied, ready to draw or tabulate. */
export interface SeriesView {
  entry: WorkspaceSeries
  /** Position in the series list from 1. Tells apart series that share a colour. */
  number: number
  history: History
  transformed: Transformed
  path: Path
}

const cache = new WeakMap<History, Map<string, { transformed: Transformed; path: Path }>>()

/** Remembers results, so changing one series does not calculate the others again. */
function calculate(history: History, transform: Transform) {
  const known = cache.get(history) ?? new Map<string, { transformed: Transformed; path: Path }>()
  cache.set(history, known)
  const key = JSON.stringify(transform)
  let result = known.get(key)
  if (!result) {
    const transformed = applyTransform(history.info, history.points, transform)
    result = { transformed, path: buildPath(transformed.points, history.info.frequency) }
    known.set(key, result)
  }
  return result
}

export function viewsOf(workspace: Workspace, histories: ReadonlyMap<string, HistoryState>): SeriesView[] {
  return workspace.series.flatMap((entry, i) => {
    const state = histories.get(entry.id)
    if (state?.status !== 'ready') return []
    return [{ entry, number: i + 1, history: state.history, ...calculate(state.history, entry.transform) }]
  })
}

export function place(view: SeriesView): PlacedSeries {
  return { id: view.entry.id, indicatorId: view.history.info.indicator.id, pane: view.entry.pane, unit: view.transformed.unit, ownScale: view.entry.ownScale }
}

export function layoutOf(views: readonly SeriesView[]): PaneLayout[] {
  return arrangePanes(views.filter((v) => v.entry.visible && v.path.drawn.length).map(place))
}
