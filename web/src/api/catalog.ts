import type { Frequency, ReleaseStage, SeriesInfo, ValueKind } from '../domain/types'
import { request } from './client'
import { readSeries, SERIES_FIELDS, type Evidence, type RawSeries } from './series'

export interface DimensionChoice {
  dimension: string
  scheme: string
  code: string
}

export interface SeriesFilter {
  frequency?: Frequency
  datasetId?: string
  dimensions?: DimensionChoice[]
}

export interface Latest {
  period: { start: string; end: string }
  value: string | null
  kind: ValueKind
  stage: ReleaseStage
  /** The values that may be current, if the kind is AMBIGUOUS. */
  candidates: { value: string | null }[] | null
}

export interface SearchResult {
  info: SeriesInfo
  latest: Latest | null
}

export interface SearchPage {
  total: number
  results: SearchResult[]
}

export const PAGE_SIZE = 25

const SEARCH = `query SearchSeries($text: String!, $filter: SeriesFilter, $limit: Int!, $offset: Int!, $asOf: Date, $recordedBy: DateTime) {
  catalog { search(text: $text, filter: $filter, limit: $limit, offset: $offset) {
    total
    series { ${SERIES_FIELDS} latest(asOf: $asOf, recordedBy: $recordedBy) { period { start end } value kind stage candidates { value } } }
  } }
}`

export async function searchSeries(
  text: string, filter: SeriesFilter, offset: number, evidence: Evidence, signal: AbortSignal,
): Promise<SearchPage> {
  const data = await request<{ catalog: { search: { total: number; series: (RawSeries & { latest: Latest | null })[] } } }>(
    SEARCH, { text, filter, limit: PAGE_SIZE, offset, ...evidence }, signal,
  )
  const { total, series } = data.catalog.search
  return { total, results: series.map((s) => ({ info: readSeries(s), latest: s.latest })) }
}

export interface Dataset {
  id: string
  code: string
  title: string
  publisher: string
}

export async function loadDatasets(signal: AbortSignal): Promise<Dataset[]> {
  const data = await request<{ catalog: { datasets: { id: string; code: string; title: string; publisher: { name: string } | null }[] } }>(
    'query Datasets { catalog { datasets { id code title publisher { name } } } }', {}, signal,
  )
  return data.catalog.datasets.map((d) => ({ ...d, publisher: d.publisher?.name ?? 'Unknown publisher' }))
}

export interface DimensionFacet {
  dimension: string
  scheme: string
  valueCount: number
  seriesCount: number
}

export async function loadDimensions(filter: SeriesFilter, signal: AbortSignal): Promise<DimensionFacet[]> {
  const data = await request<{ catalog: { dimensions: DimensionFacet[] } }>(
    'query Dimensions($filter: SeriesFilter) { catalog { dimensions(filter: $filter) { dimension scheme valueCount seriesCount } } }',
    { filter }, signal,
  )
  return data.catalog.dimensions
}

export interface DimensionValue extends DimensionChoice {
  label: string
  seriesCount: number
}

export async function loadDimensionValues(
  dimension: string, scheme: string | null, filter: SeriesFilter, search: string, signal: AbortSignal,
): Promise<{ total: number; values: DimensionValue[] }> {
  const data = await request<{ catalog: { dimensionValues: { total: number; values: DimensionValue[] } } }>(
    `query DimensionValues($dimension: String!, $scheme: String, $filter: SeriesFilter, $search: String) {
      catalog { dimensionValues(dimension: $dimension, scheme: $scheme, filter: $filter, search: $search, limit: 100) {
        total values { dimension scheme code label seriesCount }
      } }
    }`, { dimension, scheme, filter, search: search || null }, signal,
  )
  return data.catalog.dimensionValues
}

export interface RecordingSpan {
  first: string | null
  last: string | null
}

export async function loadRecordingSpan(signal: AbortSignal): Promise<RecordingSpan> {
  const data = await request<{ catalog: { recordingSpan: RecordingSpan } }>(
    'query RecordingSpan { catalog { recordingSpan { first last } } }', {}, signal,
  )
  return data.catalog.recordingSpan
}
