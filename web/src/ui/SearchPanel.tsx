import { useEffect, useRef, useState } from 'react'
import {
  loadDatasets, loadDimensions, loadDimensionValues, PAGE_SIZE, searchSeries,
  type DimensionValue, type SearchResult, type SeriesFilter,
} from '../api/catalog'
import type { Evidence } from '../api/series'
import { useQuery } from '../app/useQuery'
import { periodLabel, toDay } from '../domain/calendar'
import { groupDigits, shorten } from '../domain/decimal'
import type { Frequency, SeriesInfo } from '../domain/types'
import { DERIVED, FREQUENCY, markText, TRANSFORMATION } from '../domain/wording'

interface Props {
  added: ReadonlySet<string>
  full: boolean
  evidence: Evidence
  onAdd(info: SeriesInfo): void
  onRemove(id: string): void
}

export function SearchPanel({ added, full, evidence, onAdd, onRemove }: Props) {
  const [text, setText] = useState('')
  const [settled, setSettled] = useState('')
  const [frequency, setFrequency] = useState<Frequency | ''>('')
  const [datasetId, setDatasetId] = useState('')
  const [dimensions, setDimensions] = useState<DimensionValue[]>([])
  useEffect(() => {
    const timer = setTimeout(() => setSettled(text.trim()), 250)
    return () => clearTimeout(timer)
  }, [text])

  const filter: SeriesFilter = {
    ...(frequency && { frequency }),
    ...(datasetId && { datasetId }),
    ...(dimensions.length && { dimensions: dimensions.map(({ dimension, scheme, code }) => ({ dimension, scheme, code })) }),
  }
  const datasets = useQuery('datasets', loadDatasets)
  const publishers = Map.groupBy(datasets.data ?? [], (d) => d.publisher)

  return (
    <section className="search" aria-label="Find series">
      <label className="field">
        <span>Find series</span>
        <input
          type="search" maxLength={200} value={text} placeholder="unemployment São Paulo, IPCA, Selic" autoComplete="off" spellCheck={false}
          onChange={(e) => setText(e.target.value)}
        />
      </label>
      <div className="filters">
        <select aria-label="Frequency" value={frequency} onChange={(e) => setFrequency(e.target.value as Frequency | '')}>
          <option value="">Any frequency</option>
          {Object.entries(FREQUENCY).map(([code, name]) => <option key={code} value={code}>{name}</option>)}
        </select>
        <select aria-label="Dataset" value={datasetId} onChange={(e) => setDatasetId(e.target.value)}>
          <option value="">{datasets.status === 'error' ? 'Datasets unavailable' : 'Any dataset'}</option>
          {[...publishers].sort(([a], [b]) => a.localeCompare(b)).map(([publisher, list]) => (
            <optgroup key={publisher} label={publisher}>
              {list.map((d) => <option key={d.id} value={d.id}>{d.title}</option>)}
            </optgroup>
          ))}
        </select>
        <DimensionPicker filter={filter} onPick={(value) => setDimensions((list) => [...list.filter((d) => d.dimension !== value.dimension), value])} />
      </div>
      {dimensions.length > 0 && (
        <ul className="chips" aria-label="Active filters">
          {dimensions.map((d) => (
            <li key={d.dimension}>
              <button type="button" onClick={() => setDimensions((list) => list.filter((x) => x !== d))} title="Remove this filter">
                {SCHEME[d.scheme] ?? dimensionName(d.dimension)}: <span lang="pt-BR">{d.label}</span> <span aria-hidden>×</span>
                <span className="hidden">Remove filter</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <Results key={JSON.stringify([settled, filter, evidence])} text={settled} filter={filter} {...{ added, evidence, full, onAdd, onRemove }} />
    </section>
  )
}

function Results({ text, filter, evidence, added, full, onAdd, onRemove }: Props & { text: string; filter: SeriesFilter }) {
  const [pages, setPages] = useState<{ total: number; results: SearchResult[] } | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [loading, setLoading] = useState(false)
  const abort = useRef<AbortController | null>(null)

  const load = (offset: number) => {
    abort.current?.abort()
    const mine = new AbortController()
    abort.current = mine
    setLoading(true)
    setError(null)
    searchSeries(text, filter, offset, evidence, mine.signal).then(
      (page) => {
        if (mine.signal.aborted) return
        setLoading(false)
        setPages((old) => ({ total: page.total, results: offset && old ? [...old.results, ...page.results] : page.results }))
      },
      (e: unknown) => {
        if (mine.signal.aborted) return
        setLoading(false)
        setError(e instanceof Error ? e.message : String(e))
      },
    )
  }
  const pinned = evidence.asOf !== null || evidence.recordedBy !== null
  // This component is remounted for every new question, so one load on mount is enough.
  useEffect(() => {
    load(0)
    return () => abort.current?.abort()
  }, [])

  return (
    <div className="results" aria-busy={loading}>
      <p className="count" role="status">
        {error ? null : pages ? `${pages.total.toLocaleString('en-US')} series${text ? '' : ' in the catalogue'}${pinned ? ', with their latest values under the chosen dates' : ''}` : 'Searching'}
      </p>
      {error && (
        <div className="problem" role="alert">
          <p>{error}</p>
          <button type="button" onClick={() => load(pages?.results.length ?? 0)}>Search again</button>
        </div>
      )}
      {pages?.total === 0 && (
        <p className="empty">
          No series contains all of these words. Use fewer words or remove a filter. Titles are in English;
          indicator names keep the language of their source, often Portuguese.
        </p>
      )}
      {full && <p className="empty">The workspace is full. Remove a series before adding another.</p>}
      <ul>
        {pages?.results.map((r) => {
          const isAdded = added.has(r.info.id)
          return (
            <li key={r.info.id} className="result">
              <button
                type="button" className="add" aria-pressed={isAdded} disabled={full && !isAdded}
                aria-label={`${isAdded ? 'Remove' : 'Add'} ${r.info.title}`}
                onClick={() => (isAdded ? onRemove(r.info.id) : onAdd(r.info))}
              >{isAdded ? '✓' : '+'}</button>
              <div>
                <strong>{r.info.title}</strong>
                <span className="indicator" lang={/[ãõçáéíóúâêô]/i.test(r.info.indicator.name) ? 'pt-BR' : undefined}>{r.info.indicator.name}</span>
                <span className="meta">
                  {r.info.origin === 'DERIVED' ? <span className="tag">{DERIVED}</span> : <span>{r.info.dataset.publisher}</span>}
                  <span>{FREQUENCY[r.info.frequency]}</span>
                  <span>{r.info.unit.name}</span>
                  {r.info.transformation !== 'NONE' && <span>{TRANSFORMATION[r.info.transformation]}</span>}
                  <Geography info={r.info} />
                </span>
                <LatestValue result={r} pinned={pinned} />
              </div>
            </li>
          )
        })}
      </ul>
      {pages && pages.results.length < pages.total && (
        <button type="button" className="more" disabled={loading} onClick={() => load(pages.results.length)}>
          {loading ? 'Loading' : `Show ${Math.min(PAGE_SIZE, pages.total - pages.results.length)} more (${pages.results.length} of ${pages.total.toLocaleString('en-US')} shown)`}
        </button>
      )}
    </div>
  )
}

function Geography({ info }: { info: SeriesInfo }) {
  const place = info.dimensions.find((d) => d.dimension === 'geography')
  return place ? <span lang="pt-BR">{place.label}</span> : null
}

function LatestValue({ result: { latest, info }, pinned }: { result: SearchResult; pinned: boolean }) {
  if (!latest) return <span className="latest">{pinned ? 'No value known under the chosen dates' : 'No values yet'}</span>
  const all = latest.value === null ? (latest.candidates ?? []).map((c) => c.value) : [latest.value]
  const write = (format: (text: string) => string) => all.map((v) => (v === null ? 'no value' : format(v))).join(' or ')
  const mark = markText(latest.kind, latest.stage)
  return (
    <span className="latest">
      <b title={write(groupDigits)}>{write(shorten)}</b> {info.unit.symbol} in{' '}
      {periodLabel({ start: toDay(latest.period.start), end: toDay(latest.period.end) })}
      {mark && <em> {mark}</em>}
    </span>
  )
}

/** Places with the same name, such as São Paulo, differ by the list their code is from. */
const SCHEME: Record<string, string> = { 'iso-3166-1-alpha-2': 'Country', 'ibge-uf': 'State', 'ibge-municipality': 'Municipality' }

export function dimensionName(code: string): string {
  const name = code.startsWith('ibge-c') ? `IBGE classification ${code.slice(6)}` : code.replaceAll('-', ' ')
  return name[0]!.toUpperCase() + name.slice(1)
}

/** Lists only dimensions and values that some series matching the other filters has. */
function DimensionPicker({ filter, onPick }: { filter: SeriesFilter; onPick(value: DimensionValue): void }) {
  const [open, setOpen] = useState(false)
  const button = useRef<HTMLButtonElement>(null)
  const close = () => {
    setOpen(false)
    button.current?.focus()
  }
  return (
    <div className="picker" onKeyDown={(e) => { if (e.key === 'Escape' && open) close() }}>
      <button ref={button} type="button" aria-expanded={open} onClick={() => setOpen(!open)}>Place or category</button>
      {open && <DimensionChoices filter={filter} onPick={(v) => { onPick(v); close() }} />}
    </div>
  )
}

function DimensionChoices({ filter, onPick }: { filter: SeriesFilter; onPick(value: DimensionValue): void }) {
  const [chosen, setChosen] = useState('geography')
  const [text, setText] = useState('')
  const key = JSON.stringify(filter)
  const facets = useQuery(`dimensions ${key}`, (signal) => loadDimensions(filter, signal))
  const values = useQuery(`values ${key} ${chosen} ${text}`, async (signal) => {
    await new Promise((resolve) => setTimeout(resolve, text ? 200 : 0))
    signal.throwIfAborted()
    return loadDimensionValues(chosen, null, filter, text, signal)
  })
  const names = [...new Set(['geography', ...(facets.data ?? []).map((f) => f.dimension)])]
  const total = (name: string) => facets.data?.filter((f) => f.dimension === name).reduce((sum, f) => sum + f.valueCount, 0)
  return (
    <div className="choices">
      <select aria-label="Category" value={chosen} onChange={(e) => { setChosen(e.target.value); setText('') }}>
        {names.map((name) => <option key={name} value={name}>{dimensionName(name)}{total(name) === undefined ? '' : ` (${total(name)})`}</option>)}
      </select>
      <input type="search" autoFocus aria-label="Filter the values" placeholder="Filter the values" value={text} onChange={(e) => setText(e.target.value)} />
      {values.status === 'error' && <p className="problem" role="alert">{values.message}</p>}
      {values.status === 'loading' && <p className="empty">Loading</p>}
      {values.data?.values.length === 0 && <p className="empty">Nothing matches.</p>}
      <ul>
        {values.data?.values.map((v) => (
          <li key={`${v.scheme} ${v.code}`}>
            <button type="button" onClick={() => onPick(v)} title={`${v.scheme}: ${v.code}`}>
              <span><span lang="pt-BR">{v.label}</span>{SCHEME[v.scheme] && `, ${SCHEME[v.scheme]!.toLowerCase()}`}</span> <small>{v.seriesCount.toLocaleString('en-US')}</small>
            </button>
          </li>
        ))}
      </ul>
      {values.data && values.data.total > values.data.values.length && (
        <p className="empty">{values.data.values.length} of {values.data.total} shown. Type to narrow the list.</p>
      )}
    </div>
  )
}
