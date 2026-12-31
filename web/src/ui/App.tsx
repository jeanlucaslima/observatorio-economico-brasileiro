import { useCallback, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { loadRecordingSpan } from '../api/catalog'
import { useHistories } from '../app/useHistories'
import { useQuery } from '../app/useQuery'
import { linkTo, useWorkspace } from '../app/useWorkspace'
import { layoutOf, place, viewsOf, type SeriesView } from '../app/view'
import { calendarOf, clampRange } from '../chart/geometry'
import type { HistoryChart } from '../chart/HistoryChart'
import { commonBase, firstValue, needsPositiveBase } from '../domain/baseline'
import { dayLabel, indexContaining, toDay, type Day } from '../domain/calendar'
import { todayInBrazil } from '../domain/instant'
import { panesByUnit, paneForNew } from '../domain/layout'
import { presetRange } from '../domain/presets'
import { choiceLabel, CHOICES, makeTransform, unavailable, type Choice, type Transform } from '../domain/transform'
import type { SeriesInfo } from '../domain/types'
import { originalUnit } from '../domain/units'
import { EMPTY, MAX_SERIES, moveSeries, newSeries, updateSeries, type Workspace } from '../domain/workspace'
import { EXAMPLES, openExample } from '../workflows/examples'
import { ChartArea } from './ChartArea'
import { DataTable } from './DataTable'
import { EvidenceControls, tooEarly } from './EvidenceControls'
import { Inspector, type Freshness } from './Inspector'
import { Key } from './Key'
import { Popover } from './Popover'
import { SearchPanel } from './SearchPanel'
import { DateInput, SeriesTable } from './SeriesTable'
import { useTheme } from './theme'

type Range = { from: Day; to: Day }

const PRESETS = [['1Y', 1], ['5Y', 5], ['10Y', 10], ['20Y', 20]] as const

export function App() {
  const { workspace, setWorkspace, replace, replaced, undo, opened, badLink, dismissLink } = useWorkspace()
  const { dark, theme, setTheme } = useTheme()
  const span = useQuery('span', loadRecordingSpan)
  const evidence = useMemo(() => ({ asOf: workspace.asOf, recordedBy: workspace.recordedBy }), [workspace.asOf, workspace.recordedBy])
  const { histories, retry } = useHistories(workspace.series.map((s) => s.id), evidence)
  const views = useMemo(() => viewsOf(workspace, histories), [workspace.series, histories])
  const layout = useMemo(() => layoutOf(views), [views])
  const drawable = useMemo(() => views.filter((v) => v.entry.visible && v.path.drawn.length), [views])
  const calendar = useMemo(() => calendarOf(drawable.map((v) => v.transformed.points)), [drawable])
  /** What the chart, the date fields and the table all show. The saved range may reach beyond the data. */
  const range = useMemo(() => clampRange(workspace.range, calendar), [workspace.range, calendar])
  const [inspected, setInspected] = useState<{ id: string; day: Day | null } | null>(null)
  const [freshness, setFreshness] = useState<ReadonlyMap<string, Freshness>>(new Map())
  const [dock, setDock] = useState<'series' | 'table'>('series')
  const [message, setMessage] = useState<string | null>(null)
  const chart = useRef<HistoryChart>(null)

  const change = useCallback((update: (w: Workspace) => Workspace) => setWorkspace(update), [setWorkspace])
  const setEntry = (id: string, part: Parameters<typeof updateSeries>[2]) => change((w) => updateSeries(w, id, part))

  const showRange = (range: Range | null) => {
    change((w) => ({ ...w, range }))
    chart.current?.showRange(range)
  }
  const rangeTimer = useRef(0)
  const onRange = useCallback((range: Range | null) => {
    clearTimeout(rangeTimer.current)
    rangeTimer.current = window.setTimeout(() => change((w) => ({ ...w, range })), 200)
  }, [change])

  // A range still waiting to be saved belongs to the workspace before, and must not reach the one now open.
  useLayoutEffect(() => {
    if (!opened) return
    clearTimeout(rangeTimer.current)
    chart.current?.showRange(range)
    setInspected(null)
    setMessage(null)
  }, [opened])

  /** What the search said about the series added, for placing the next one before they have loaded. */
  const added = useRef(new Map<string, SeriesInfo>())
  const add = (info: SeriesInfo) => {
    setMessage(null)
    added.current.set(info.id, info)
    change((w) => {
      if (w.series.length >= MAX_SERIES || w.series.some((s) => s.id === info.id)) return w
      const placed = w.series.flatMap((s) => {
        const view = views.find((v) => v.entry.id === s.id)
        if (view) return [place(view)]
        const known = added.current.get(s.id)
        return known ? [{ id: s.id, indicatorId: known.indicator.id, pane: s.pane, unit: originalUnit(known), ownScale: s.ownScale }] : []
      })
      const pane = paneForNew(placed, originalUnit(info), w.series.map((s) => s.pane))
      return { ...w, series: [...w.series, newSeries(w, info.id, pane)], paneHeights: [] }
    })
  }
  const remove = (id: string) => {
    change((w) => ({ ...w, series: w.series.filter((s) => s.id !== id), paneHeights: [] }))
    if (inspected?.id === id) setInspected(null)
  }

  const visible: Range = range ?? (calendar ? { from: calendar.from, to: calendar.to } : { from: 0, to: 1 })
  const choose = ({ history: { points } }: SeriesView, choice: Choice, common?: Day): Transform => {
    const positive = needsPositiveBase(choice)
    const all = { from: -Infinity, to: Infinity }
    const from = common ?? (firstValue(points, visible, positive) ?? firstValue(points, all, positive) ?? points[0])?.start ?? visible.from
    const to = points.findLast((p) => p.value !== null && p.start >= visible.from && p.start <= visible.to)?.start ?? visible.to
    return makeTransform(choice, from, { from, to: to > from ? to : from + 1 })
  }
  const chooseAll = (choice: Choice) => {
    const able = views.filter((v) => unavailable(choice, v.history.info, v.history.points) === null)
    const skipped = views.filter((v) => !able.includes(v))
    const usesBase = choice === 'rebase' || choice.endsWith('interval')
    const base = usesBase ? commonBase(able.map((v) => ({ title: v.history.info.title, points: v.history.points })), visible, needsPositiveBase(choice)) : null
    change((w) => able.reduce((next, v) => updateSeries(next, v.entry.id, { transform: choose(v, choice, base?.day) }), w))
    setMessage([
      base?.setBy && `All are compared with ${dayLabel(base.day)}, because “${base.setBy}” has no usable value in view before. To start earlier, leave it out or change the date of each series.`,
      skipped.length > 0 && `Left as they were, because the calculation is not meaningful for them: ${skipped.map((v) => v.history.info.title).join('; ')}.`,
    ].filter(Boolean).join(' ') || null)
  }
  const arrange = (how: 'unit' | 'separate' | 'together') => change((w) => {
    const units = panesByUnit(views.map(place))
    const byId = new Map(views.map((v, i) => [v.entry.id, units[i]!]))
    return {
      ...w, paneHeights: [],
      series: w.series.map((s, i) => ({ ...s, pane: how === 'together' ? 0 : how === 'separate' ? i : byId.get(s.id) ?? s.pane })),
    }
  })

  const shareLink = async () => {
    const link = linkTo(workspace)
    try {
      await navigator.clipboard.writeText(link)
      setMessage('Link copied. It opens this workspace on this machine.')
    } catch {
      setMessage(link)
    }
  }

  const inspectedView = inspected && views.find((v) => v.entry.id === inspected.id)
  const pinnedAt = inspectedView && inspected?.day != null ? inspectedView.history.points[indexContaining(inspectedView.history.points, inspected.day)] : null
  const pinned = pinnedAt?.start ?? null
  const loading = workspace.series.some((s) => histories.get(s.id)?.status === 'loading')
  const early = tooEarly(evidence, span.data)
  const nothingKnown = views.length > 0 && views.every((v) => !v.history.points.length)

  return (
    <div className={`app${inspectedView ? ' inspecting' : ''}`}>
      <header className="top">
        <h1>Observatório</h1>
        <input
          className="workspace-name" aria-label="Workspace name" value={workspace.name} maxLength={120}
          onChange={(e) => change((w) => ({ ...w, name: e.target.value }))}
        />
        <Popover label="Examples">
          {(close) => <Examples onOpen={(w) => { replace(w); close() }} />}
        </Popover>
        <button type="button" disabled={!workspace.series.length} onClick={() => replace(EMPTY)}>Clear</button>
        {replaced && <button type="button" onClick={undo}>Bring back “{replaced.name}”</button>}
        <button type="button" disabled={!workspace.series.length} onClick={() => void shareLink()}>Copy link</button>
        <span className="spacer" />
        <EvidenceControls evidence={evidence} span={span.data} onChange={(e) => change((w) => ({ ...w, ...e }))} />
        <Popover label="Key" className="right">{() => <Key dark={dark} />}</Popover>
        <select aria-label="Appearance" value={theme} onChange={(e) => setTheme(e.target.value as typeof theme)}>
          <option value="system">System</option><option value="light">Light</option><option value="dark">Dark</option>
        </select>
        <a href="/playground">GraphQL playground</a>
      </header>

      <SearchPanel added={new Set(workspace.series.map((s) => s.id))} full={workspace.series.length >= MAX_SERIES} evidence={evidence} onAdd={add} onRemove={remove} />

      <main>
        <div className="toolbar" role="group" aria-label="Chart controls">
          <span className="group" role="group" aria-label="Range">
            {PRESETS.map(([name, years]) => (
              <button key={name} type="button" disabled={!calendar} onClick={() => showRange(presetRange(years, drawable.map((v) => v.transformed.points), toDay(todayInBrazil())))}>{name}</button>
            ))}
            <button type="button" disabled={!calendar} onClick={() => showRange(null)}>All</button>
          </span>
          {calendar && <span className="group">
            <DateInput value={visible.from} label="Show from" onCommit={(from) => showRange({ from: Math.min(from, visible.to - 1), to: visible.to })} />
            <span>to</span>
            <DateInput value={visible.to} label="Show until" onCommit={(to) => showRange({ from: visible.from, to: Math.max(to, visible.from + 1) })} />
          </span>}
          <select aria-label="Arrange panes" value="" disabled={!views.length} onChange={(e) => arrange(e.target.value as 'unit')}>
            <option value="" disabled>Arrange panes</option>
            <option value="unit">One pane per unit</option>
            <option value="separate">One pane per series</option>
            <option value="together">As few panes as two scales each allow</option>
          </select>
          <select aria-label="Calculate for all series" value="" disabled={!views.length} onChange={(e) => chooseAll(e.target.value as Choice)}>
            <option value="" disabled>Calculate for all</option>
            {CHOICES.map((c) => <option key={c} value={c}>{views[0] ? genericLabel(c, views[0].history.info) : c}</option>)}
          </select>
          <label title="Draws a dotted line between the values around a gap. Nothing is known about the periods in between.">
            <input type="checkbox" checked={workspace.bridgeGaps} onChange={(e) => change((w) => ({ ...w, bridgeGaps: e.target.checked }))} /> Connect across gaps
          </label>
        </div>
        {message && <p className="notice" role="status">{message} <button type="button" onClick={() => setMessage(null)}>Dismiss</button></p>}
        {badLink && <p className="notice" role="status">The link holds no readable workspace, so nothing was opened from it. <button type="button" onClick={dismissLink}>Dismiss</button></p>}
        {workspace.range && calendar && !range && !loading && (
          <p className="notice" role="status">
            The saved range, {dayLabel(workspace.range.from)} to {dayLabel(workspace.range.to)}, holds nothing of the series shown, so everything is shown.{' '}
            <button type="button" onClick={() => showRange(null)}>Forget the range</button>
          </p>
        )}
        {early && <p className="notice" role="status">{early} <button type="button" onClick={() => change((w) => ({ ...w, asOf: null, recordedBy: null }))}>Back to the latest</button></p>}
        {workspace.bridgeGaps && <p className="notice quiet">Dotted lines connect values across gaps. They are drawn at your request and are not data.</p>}

        <div className="stage" aria-busy={loading}>
          {/* The chart stays mounted, so its size and range survive an empty moment. */}
          <ChartArea
            views={drawable} layout={layout} range={range} bridgeGaps={workspace.bridgeGaps} paneHeights={workspace.paneHeights}
            dark={dark} chartRef={chart} pinned={pinned} onRange={onRange} onPick={(id, day) => setInspected({ id, day })}
            onPaneHeights={(paneHeights) => change((w) => ({ ...w, paneHeights }))}
          />
          {!layout.length && (
            <div className="stage-empty">
              {!workspace.series.length ? <Welcome onOpen={(w) => replace(w)} />
                : loading ? <p role="status">Loading histories</p>
                : nothingKnown ? <p>Nothing was known about these series under the chosen dates.</p>
                : <p>Nothing to draw. Every series is hidden or has no value to show; the list below says why.</p>}
            </div>
          )}
        </div>

        <section className="dock">
          <div className="tabs" role="group" aria-label="Below the chart">
            <button type="button" aria-pressed={dock === 'series'} onClick={() => setDock('series')}>Series ({workspace.series.length})</button>
            <button type="button" aria-pressed={dock === 'table'} onClick={() => setDock('table')}>Table</button>
          </div>
          {dock === 'series' ? (
            <div className="series-scroll">
              <SeriesTable
                series={workspace.series} views={views} layout={layout} pinned={!!(evidence.asOf || evidence.recordedBy)} freshness={freshness} histories={histories} inspected={inspected?.id ?? null} onChange={setEntry} onRemove={remove} onRetry={retry}
                onChoose={(id, choice) => { const v = views.find((x) => x.entry.id === id); if (v) setEntry(id, { transform: choose(v, choice) }) }}
                onMove={(id, by) => change((w) => moveSeries(w, id, by))}
                onInspect={(id) => setInspected({ id, day: null })}
              />
            </div>
          ) : <DataTable views={views} range={range} evidence={evidence} onInspect={(id, day) => setInspected({ id, day })} />}
        </section>
      </main>

      {inspected && inspectedView && (
        <Inspector views={views} view={inspectedView} day={inspected.day} evidence={evidence} onSelect={(id, day) => setInspected({ id, day })} onClose={() => setInspected(null)} onFreshness={(id, status) => setFreshness((known) => new Map(known).set(id, status))} />
      )}
    </div>
  )
}

/** The menu for all series covers levels and rates at once. */
function genericLabel(choice: Choice, info: SeriesInfo): string {
  return choiceLabel(choice, { ...info, unit: { ...info.unit, code: 'any' } }).replace(/^Change/, 'Change, or percentage points,')
}

function Examples({ onOpen }: { onOpen(workspace: Workspace): void }) {
  return (
    <ul className="examples">
      {EXAMPLES.map((e) => (
        <li key={e.name}>
          <button type="button" onClick={() => onOpen(openExample(e, new Date().toISOString().slice(0, 10)))}>
            <b>{e.name}</b><span>{e.about}</span>
          </button>
        </li>
      ))}
    </ul>
  )
}

function Welcome({ onOpen }: { onOpen(workspace: Workspace): void }) {
  return (
    <div className="welcome">
      <p>Find a series on the left and add it with +, or start from an example and change it.</p>
      <Examples onOpen={onOpen} />
    </div>
  )
}
