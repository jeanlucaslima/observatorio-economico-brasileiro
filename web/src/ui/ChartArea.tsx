import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type RefObject } from 'react'
import { setHover, useHover } from '../app/hover'
import type { SeriesView } from '../app/view'
import { calendarOf } from '../chart/geometry'
import { HistoryChart, type ChartTheme } from '../chart/HistoryChart'
import { dayLabel, lastStartingBy, type Day } from '../domain/calendar'
import type { PaneLayout } from '../domain/layout'
import { readAt } from '../domain/readout'

export const seriesColor = (slot: number) => `var(--series-${slot})`

interface Props {
  views: readonly SeriesView[]
  layout: readonly PaneLayout[]
  range: { from: Day; to: Day } | null
  bridgeGaps: boolean
  paneHeights: readonly number[]
  /** The start of the period under inspection. */
  pinned: Day | null
  dark: boolean
  chartRef: RefObject<HistoryChart | null>
  onPick(id: string, day: Day): void
  onRange(range: { from: Day; to: Day } | null): void
  onPaneHeights(heights: number[]): void
}

export function ChartArea(props: Props) {
  const { views, layout, bridgeGaps, dark, chartRef } = props
  const host = useRef<HTMLDivElement>(null)
  const latest = useRef(props)
  useLayoutEffect(() => { latest.current = props })
  const [boxes, setBoxes] = useState<{ top: number; height: number }[]>([])
  const [keyboard, setKeyboard] = useState(false)

  useEffect(() => {
    const element = host.current!
    const measure = () => {
      const next = chart.paneBoxes()
      setBoxes((old) => (JSON.stringify(old) === JSON.stringify(next) ? old : next))
    }
    const chart = new HistoryChart(element, readTheme(element), {
      onHover: setHover,
      onPick: (id, day) => latest.current.onPick(id, day),
      onRange: (range) => latest.current.onRange(range),
      // The library sizes new panes in the next frame. A new list, even an equal one, renews the insets.
      onLayout: () => requestAnimationFrame(() => requestAnimationFrame(() => { if (chartRef.current === chart) setBoxes(chart.paneBoxes()) })),
    })
    chartRef.current = chart
    const resized = new ResizeObserver(measure)
    resized.observe(element)
    // Dragging a separator resizes panes without any event from the library.
    let dragging = false
    const down = () => { dragging = true }
    const move = () => { if (dragging) measure() }
    const up = () => {
      if (!dragging) return
      dragging = false
      measure()
      latest.current.onPaneHeights(chart.paneHeights())
    }
    element.addEventListener('pointerdown', down, true)
    window.addEventListener('pointermove', move)
    window.addEventListener('pointerup', up)
    return () => {
      resized.disconnect()
      window.removeEventListener('pointermove', move)
      window.removeEventListener('pointerup', up)
      element.removeEventListener('pointerdown', down, true)
      setHover(null)
      chart.destroy()
      chartRef.current = null
    }
  }, [chartRef])

  // Everything that changes what is drawn. The range is left out: the chart itself changes it.
  const byId = new Map(views.map((v) => [v.entry.id, v]))
  const drawn = layout.map((pane) => pane.axes.map((axis) => ({ axis, views: axis.seriesIds.map((id) => byId.get(id)!) })))
  const signature = JSON.stringify([dark, bridgeGaps, layout, views.map((v) => [v.entry.id, v.number, v.entry.color, v.entry.style])])
  // A path is remembered until its history, its calculation or the price index changes.
  const paths = views.map((v) => v.path)
  useEffect(() => {
    const chart = chartRef.current!
    const style = getComputedStyle(host.current!)
    chart.setTheme(readTheme(host.current!))
    const calendar = calendarOf(drawn.flat().flatMap((a) => a.views.map((v) => v.transformed.points)))
    chart.setContent({
      calendar: calendar ?? { from: 0, to: 0 },
      range: latest.current.range,
      bridgeGaps,
      panes: drawn.map((axes, i) => ({
        height: latest.current.paneHeights[i] ?? average(latest.current.paneHeights),
        axes: axes.map(({ axis, views }) => ({
          side: axis.side,
          series: views.map((v) => ({
            id: v.entry.id, number: v.number, style: v.entry.style, path: v.path,
            color: style.getPropertyValue(`--series-${v.entry.color}`).trim(),
          })),
        })),
      })),
    })
  }, [signature, ...padded(paths)])

  // The legends wrap, so their height is known only after they are laid out.
  useEffect(() => {
    const heads = [...host.current!.parentElement!.querySelectorAll<HTMLElement>('.pane-head')]
    chartRef.current?.setInsets(heads.map((h) => h.offsetHeight))
  }, [boxes, signature, ...padded(paths)])

  useEffect(() => chartRef.current?.pin(props.pinned), [props.pinned])

  const onKeyDown = (event: KeyboardEvent) => {
    const target = drawn.flat()[0]?.views[0]
    if (!target || !['ArrowLeft', 'ArrowRight', 'Enter', 'Escape'].includes(event.key)) return
    event.preventDefault()
    const points = target.path.drawn
    if (event.key === 'Escape') return setHover(null)
    const shown = lastDay.current ?? latest.current.range?.to ?? points.at(-1)!.start
    const at = lastStartingBy(points, shown)
    if (event.key === 'Enter') return latest.current.onPick(target.entry.id, shown)
    const step = event.shiftKey ? 12 : 1
    const next = points[Math.min(points.length - 1, Math.max(0, at + (event.key === 'ArrowLeft' ? -step : step)))]!
    lastDay.current = next.start
    chartRef.current!.showDay(next.start)
  }
  const lastDay = useRef<Day | null>(null)

  return (
    <div
      className="chart" tabIndex={0} role="group"
      aria-label="Chart. Left and right arrows move through the periods of the first series, with Shift by twelve. Enter inspects the value."
      onKeyDown={onKeyDown} onFocus={(e) => setKeyboard(e.target.matches(':focus-visible'))}
      onBlur={() => { setKeyboard(false); setHover(null) }}
    >
      <div ref={host} className="chart-host" />
      {drawn.map((axes, i) => boxes[i] && (
        <div key={i} className="pane-head" style={{ top: boxes[i].top }}>
          {(['left', 'right'] as const).map((side) => {
            const group = axes.find((a) => a.axis.side === side)
            if (!group) return <div key={side} />
            return (
              <div key={side} className={`axis-head ${side}`}>
                <b>{axes.length > 1 ? `${side === 'left' ? 'Left' : 'Right'} scale: ` : ''}{group.axis.label}</b>
                {group.axis.caution && <i>{group.axis.caution}</i>}
                {layout[i]!.overflow && side === 'right' && <i>separate pane: a pane holds two scales at most</i>}
                {group.views.map((v) => (
                  <span key={v.entry.id}><Swatch view={v} />{v.history.info.title}</span>
                ))}
              </div>
            )
          })}
        </div>
      ))}
      <Tooltip views={drawn.flat().flatMap((a) => a.views)} live={keyboard} />
    </div>
  )
}

/** The colour of a series and its number, which also stands at the end of its line. */
export function Swatch({ view: { entry, number } }: { view: SeriesView }) {
  return <span className="mark"><span className="swatch" style={{ background: seriesColor(entry.color) }} aria-hidden />{number}</span>
}

function Tooltip({ views, live }: { views: readonly SeriesView[]; live: boolean }) {
  const hover = useHover()
  const box = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const element = box.current
    if (!element || !hover) return
    const parent = element.parentElement!
    const { offsetWidth: width, offsetHeight: height } = element
    const left = hover.x + 16 + width > parent.clientWidth ? hover.x - 16 - width : hover.x + 16
    const top = Math.min(hover.y + 12, parent.clientHeight - height - 4)
    element.style.transform = `translate(${Math.max(4, left)}px, ${Math.max(4, top)}px)`
  })
  return (
    <div ref={box} className="tooltip" hidden={!hover || !views.length} role="status" aria-live={live ? 'polite' : 'off'}>
      {hover && (
        <>
          <p>{dayLabel(hover.day)}</p>
          <ul>
            {views.map((v) => {
              const r = readAt(v.transformed, v.path.gaps, v.history.info.frequency, hover.day)
              return (
                <li key={v.entry.id}>
                  <Swatch view={v} />
                  <span>
                    {r.value !== null && <><b>{r.value}</b> {v.transformed.unit.symbol} </>}
                    {r.period && <span className="period">{r.period}</span>}
                    {r.detail && <em>{r.detail}</em>}
                    <small>{v.history.info.title}</small>
                    {v.transformed.unit.label !== v.history.info.unit.name && <small>{v.transformed.unit.label}</small>}
                  </span>
                </li>
              )
            })}
          </ul>
        </>
      )}
    </div>
  )
}

function readTheme(element: HTMLElement): ChartTheme {
  const style = getComputedStyle(element)
  const read = (name: string) => style.getPropertyValue(name).trim()
  return { surface: read('--surface'), text: read('--ink-2'), grid: read('--grid'), line: read('--rule'), font: style.fontFamily }
}

function average(values: readonly number[]): number {
  return values.length ? values.reduce((a, b) => a + b, 0) / values.length : 1
}

/** React wants a constant number of dependencies; the workspace holds at most twelve series. */
function padded(list: readonly unknown[]): unknown[] {
  return Array.from({ length: 12 }, (_, i) => list[i] ?? null)
}
