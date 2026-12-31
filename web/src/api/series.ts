import { toDay } from '../domain/calendar'
import { toNumber } from '../domain/decimal'
import type {
  Dimension, Frequency, MissingReason, Point, ReleaseStage, SeriesInfo, SeriesOrigin, Transformation, Unit, ValueKind,
} from '../domain/types'
import { ApiError, request } from './client'

export interface Evidence {
  asOf: string | null
  recordedBy: string | null
}

const PAGE = 10_000

export const SERIES_FIELDS = `
  id externalCode title origin frequency transformation
  unit { code name symbol }
  dimensions { dimension scheme code label }
  indicator { id code name producer { name } }
  dataset { id code title publisher { name } }`

export interface RawSeries {
  id: string
  externalCode: string | null
  title: string | null
  origin: SeriesOrigin | null
  frequency: Frequency
  transformation: Transformation
  unit: Unit
  dimensions: Dimension[] | null
  indicator: { id: string; code: string; name: string; producer: { name: string } | null }
  dataset: { id: string; code: string; title: string; publisher: { name: string } | null }
}

export function readSeries(raw: RawSeries): SeriesInfo {
  return {
    id: raw.id,
    externalCode: raw.externalCode ?? '',
    title: raw.title ?? raw.externalCode ?? raw.id,
    origin: raw.origin ?? 'STATED',
    frequency: raw.frequency,
    transformation: raw.transformation,
    unit: raw.unit,
    dimensions: raw.dimensions ?? [],
    indicator: { ...raw.indicator, producer: raw.indicator.producer?.name ?? null },
    dataset: { ...raw.dataset, publisher: raw.dataset.publisher?.name ?? null },
  }
}

export interface RawTable {
  count: number
  truncated: boolean
  recordedBy: string | null
  periodStarts: string[]
  periodEnds: string[]
  startTimes: (string | null)[]
  values: (string | null)[]
  kinds: ValueKind[]
  missingReasons: (MissingReason | null)[]
  stages: ReleaseStage[]
  knownFrom: string[]
  revisionCounts: string[]
}

export function readPoints(table: RawTable): Point[] {
  return table.periodStarts.map((start, i) => ({
    start: toDay(start),
    end: toDay(table.periodEnds[i]!),
    text: table.values[i]!,
    value: toNumber(table.values[i]!),
    kind: table.kinds[i]!,
    stage: table.stages[i]!,
    missingReason: table.missingReasons[i]!,
    knownFrom: table.knownFrom[i]!,
    revisionCount: Number(table.revisionCounts[i]),
  }))
}

const HISTORY = `query SeriesHistory($id: ID!, $from: Date, $asOf: Date, $recordedBy: DateTime, $info: Boolean!) {
  node(id: $id) { ... on Series {
    ...Info @include(if: $info)
    observations(from: $from, asOf: $asOf, recordedBy: $recordedBy, limit: ${PAGE}) {
      count truncated recordedBy periodStarts periodEnds startTimes values kinds missingReasons stages knownFrom revisionCounts
    }
  } }
}
fragment Info on Series {${SERIES_FIELDS}}`

export interface History {
  info: SeriesInfo
  points: Point[]
  recordedBy: string | null
  pages: number
}

interface HistoryAnswer {
  node: (RawSeries & { observations: RawTable }) | null
}

/** The complete history. Asks for page after page until nothing is left out. */
export async function loadHistory(id: string, evidence: Evidence, signal: AbortSignal): Promise<History> {
  let info: SeriesInfo | null = null
  let recordedBy = evidence.recordedBy
  let from: string | null = null
  const points: Point[] = []
  for (let pages = 1; ; pages++) {
    const variables: object = { id, from, asOf: evidence.asOf, recordedBy, info: info === null }
    const { node } = await request<HistoryAnswer>(HISTORY, variables, signal)
    if (!node) throw new ApiError('This series does not exist here. It may have been removed or its link may be wrong.')
    info ??= readSeries(node)
    const table = node.observations
    if (table.startTimes.some((t) => t !== null)) {
      throw new ApiError('This series has periods shorter than a day, which this client cannot draw yet.')
    }
    for (const p of readPoints(table)) points.push(p)
    // Later pages must see the same state of the log as the first.
    recordedBy ??= table.recordedBy
    if (!table.truncated) return { info, points, recordedBy, pages }
    const last = table.periodStarts.at(-1)
    if (last === undefined) throw new ApiError('The server left out periods and gave none, so the history is incomplete.')
    from = new Date(Date.parse(`${last}T00:00:00Z`) + 86_400_000).toISOString().slice(0, 10)
  }
}
