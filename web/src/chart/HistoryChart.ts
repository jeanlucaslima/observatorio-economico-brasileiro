import {
  ColorType, createChart, CrosshairMode, customSeriesDefaultOptions, LineSeries, LineStyle,
  type CustomData, type CustomSeriesOptions, type IChartApi, type ICustomSeriesPaneView, type IPanePrimitive,
  type ISeriesApi, type Logical, type MouseEventParams, type Time, type UTCTimestamp,
} from 'lightweight-charts'
import { indexContaining, lastStartingBy, toIso, type Day } from '../domain/calendar'
import { formatAxis } from '../domain/decimal'
import type { Path } from '../domain/gaps'
import { drawActivePeriod, drawGaps, drawNumbers, drawPath, LANE_HEIGHT, type Context, type LineNumber } from './draw'
import { clampRange, sliceFor, timeline, xOf, type Calendar, type Scale } from './geometry'

export interface ChartSeries {
  id: string
  number: number
  color: string
  style: 'line' | 'steps'
  path: Path
}

export interface ChartPane {
  axes: { side: 'left' | 'right'; series: ChartSeries[] }[]
  height: number
}

export interface ChartTheme {
  surface: string
  text: string
  grid: string
  line: string
  font: string
}

export interface ChartContent {
  calendar: Calendar
  panes: ChartPane[]
  bridgeGaps: boolean
  range: { from: Day; to: Day } | null
}

export interface Hover {
  day: Day
  pane: number
  x: number
  y: number
}

export interface ChartEvents {
  onHover(hover: Hover | null): void
  /** The series is the one whose value is closest to the pointer. */
  onPick(seriesId: string, day: Day): void
  /** Null when everything is in view, so that series added later are shown whole too. */
  onRange(range: { from: Day; to: Day } | null): void
  onLayout(): void
}

interface Item extends CustomData<Time> {
  value: number
}

type CustomApi = ISeriesApi<'Custom', Time>

interface Drawn {
  series: ChartSeries
  api: CustomApi
}

const seconds = (day: Day) => (day * 86_400) as UTCTimestamp

/** Owns the Lightweight Charts instance. Knows nothing about React or about where the data comes from. */
export class HistoryChart {
  private readonly chart: IChartApi
  private readonly timeline: ISeriesApi<'Line', Time>
  private readonly primitives: { pane: number; primitive: IPanePrimitive<Time> }[] = []
  private calendar: Calendar = { from: 0, to: -1 }
  private panes: Drawn[][] = []
  private bridgeGaps = false
  /** True while `showDay` moves the crosshair, which reports the hover itself. */
  private placing = false
  /** Set when a new width moves the dates under a resting pointer, until the pointer moves. */
  private resting = false
  private pinned: Day | null = null
  /** Height of the legend over each pane. */
  private insets: readonly number[] = []
  private readonly redraws = new Set<() => void>()
  private hoverDay: Day | null = null
  /** The range to keep when the chart changes its width. Null shows everything. */
  private wanted: { from: number; to: number } | null = null
  /** Until when a new range can be the user's doing. New data and new sizes move the range as well. */
  private userUntil = 0
  private readonly removed = new AbortController()
  private width = 0
  private theme: ChartTheme
  private readonly events: ChartEvents

  constructor(container: HTMLElement, theme: ChartTheme, events: ChartEvents) {
    this.events = events
    this.theme = theme
    this.chart = createChart(container, {
      autoSize: true,
      crosshair: { mode: CrosshairMode.Normal },
      timeScale: {
        minBarSpacing: 0.001, maxBarSpacing: 60, fixLeftEdge: true, fixRightEdge: true, timeVisible: false,
      },
      localization: { timeFormatter: (time: Time) => toIso((time as number) / 86_400), priceFormatter: formatAxis },
      rightPriceScale: { minimumWidth: 64 },
      leftPriceScale: { minimumWidth: 64 },
    })
    this.timeline = this.chart.addSeries(LineSeries, {
      // On a scale of its own, so that its one value never counts for the range of the others.
      priceScaleId: 'timeline', visible: false, crosshairMarkerVisible: false, lastValueVisible: false, priceLineVisible: false,
    })
    this.setTheme(theme)
    // Panning and zooming go on for a moment after the last event, because the library eases them out.
    const settle = () => { this.userUntil = performance.now() + 1000 }
    container.addEventListener('pointerdown', () => { this.userUntil = Infinity }, true)
    container.addEventListener('wheel', settle, { capture: true, passive: true })
    // Only for a press that began in the chart: buttons elsewhere load data, which moves the range too.
    const release = () => { if (this.userUntil === Infinity) settle() }
    window.addEventListener('pointerup', release, { signal: this.removed.signal })
    window.addEventListener('pointercancel', release, { signal: this.removed.signal })
    this.chart.subscribeCrosshairMove(this.onMove)
    this.chart.subscribeClick(this.onClick)
    this.chart.timeScale().subscribeVisibleLogicalRangeChange(this.onRange)
  }

  setTheme(theme: ChartTheme): void {
    this.theme = theme
    const line = { color: theme.line, labelBackgroundColor: theme.text, style: LineStyle.Solid, width: 1 as const }
    this.chart.applyOptions({
      layout: {
        background: { type: ColorType.Solid, color: theme.surface }, textColor: theme.text, fontFamily: theme.font, fontSize: 11,
        attributionLogo: true, panes: { separatorColor: theme.line, separatorHoverColor: theme.grid, enableResize: true },
      },
      grid: { vertLines: { color: theme.grid }, horzLines: { color: theme.grid } },
      crosshair: { vertLine: line, horzLine: { ...line, style: LineStyle.Dotted } },
      rightPriceScale: { borderColor: theme.line },
      leftPriceScale: { borderColor: theme.line },
      timeScale: { borderColor: theme.line },
    })
  }

  setContent(content: ChartContent): void {
    this.clear()
    this.bridgeGaps = content.bridgeGaps
    if (content.calendar.from !== this.calendar.from || content.calendar.to !== this.calendar.to) {
      this.calendar = content.calendar
      this.timeline.setData(timeline(content.calendar) as { time: UTCTimestamp }[])
    }
    this.chart.applyOptions({
      rightPriceScale: { visible: true },
      leftPriceScale: { visible: content.panes.some((p) => p.axes.some((a) => a.side === 'left')) },
    })
    this.panes = content.panes.map((pane, index) =>
      pane.axes.flatMap((axis) => axis.series.map((series) => ({ series, api: this.add(series, axis.side, index) }))))
    this.chart.panes().forEach((pane, index) => {
      pane.setStretchFactor(content.panes[index]?.height ?? 1)
      const primitive = this.overlay(index)
      pane.attachPrimitive(primitive)
      this.primitives.push({ pane: index, primitive })
    })
    this.showRange(content.range)
    this.events.onLayout()
  }

  showRange(range: { from: number; to: number } | null): void {
    this.wanted = range
    this.userUntil = 0
    const { from, to } = this.calendar
    if (to <= from) return
    const shown = clampRange(range, this.calendar) ?? this.calendar
    this.chart.timeScale().setVisibleLogicalRange({ from: shown.from - from, to: shown.to - from })
  }

  /** Marks the day under inspection in every pane. */
  pin(day: Day | null): void {
    this.pinned = day
    for (const redraw of this.redraws) redraw()
  }

  /** Moves the crosshair without a pointer. */
  showDay(day: Day): void {
    const target = this.panes.flat().find(({ series }) => series.path.drawn.length)
    if (!target) return
    const { drawn } = target.series.path
    const range = this.chart.timeScale().getVisibleLogicalRange()
    if (range && (day < this.calendar.from + range.from || day > this.calendar.from + range.to)) {
      const half = (range.to - range.from) / 2
      const moved = { from: Math.round(day - half), to: Math.round(day + half) }
      this.showRange(moved)
      this.events.onRange(moved)
    }
    const p = drawn[Math.max(0, indexContaining(drawn, day))]!
    this.placing = true
    this.chart.setCrosshairPosition(p.value, seconds(day), target.api)
    this.placing = false
    this.hoverDay = day
    const x = this.chart.timeScale().logicalToCoordinate((day - this.calendar.from) as Logical) ?? 0
    this.events.onHover({ day, pane: 0, x, y: 24 })
  }

  paneBoxes(): { top: number; height: number }[] {
    const container = this.chart.chartElement().getBoundingClientRect()
    return this.chart.panes().map((pane) => {
      const box = pane.getHTMLElement()?.getBoundingClientRect()
      return { top: (box?.top ?? 0) - container.top, height: box?.height ?? 0 }
    })
  }

  /** Keeps the values clear of the legend above and of the gap marks below. Sizes in pixels, one per pane. */
  setInsets(top: readonly number[]): void {
    this.insets = top
    this.chart.panes().forEach((pane, index) => {
      const height = pane.getHeight()
      const lanes = (this.panes[index] ?? []).filter(({ series }) => series.path.gaps.length).length
      if (height <= 0) return
      const scaleMargins = {
        top: Math.min(0.45, ((top[index] ?? 0) + 8) / height), bottom: Math.min(0.3, (lanes * LANE_HEIGHT + 10) / height),
      }
      for (const { api } of this.panes[index] ?? []) api.priceScale().applyOptions({ scaleMargins })
    })
  }

  paneHeights(): number[] {
    return this.chart.panes().map((pane) => pane.getHeight())
  }

  leftAxisWidth(): number {
    return this.chart.priceScale('left').width()
  }

  destroy(): void {
    this.removed.abort()
    this.chart.remove()
  }

  private clear(): void {
    for (const { pane, primitive } of this.primitives.splice(0)) this.chart.panes()[pane]?.detachPrimitive(primitive)
    for (const { api } of this.panes.flat()) this.chart.removeSeries(api)
    this.panes = []
    this.hoverDay = null
  }

  private add(series: ChartSeries, side: 'left' | 'right', pane: number): CustomApi {
    const view = new PathView((ctx, width, yOf) => {
      const { color, style, path } = series
      drawPath(ctx, path, this.scale(), width, yOf, { color, style, surface: this.theme.surface, bridgeGaps: this.bridgeGaps })
    })
    const api = this.chart.addCustomSeries(view, {
      color: series.color,
      priceScaleId: side,
      lastValueVisible: false,
      priceLineVisible: false,
      priceFormat: { type: 'custom', formatter: formatAxis, minMove: smallestStep(series.path) },
      autoscaleInfoProvider: () => this.valueRange(series.path),
    }, pane) as CustomApi
    api.setData(items(series.path))
    return api
  }

  /** The library only looks at periods starting in view. A year still counts when only its autumn is visible. */
  private valueRange(path: Path) {
    const range = this.chart.timeScale().getVisibleLogicalRange()
    if (!range) return null
    const from = this.calendar.from + Math.floor(range.from)
    const to = this.calendar.from + Math.ceil(range.to)
    const [first, last] = sliceFor(path.drawn, from, to)
    let minValue = Infinity
    let maxValue = -Infinity
    for (let i = first; i < last; i++) {
      const p = path.drawn[i]!
      const connected = (p.start < from && path.joined[i + 1]) || (p.start > to && path.joined[i])
      if (!(p.end >= from && p.start <= to) && !connected) continue
      minValue = Math.min(minValue, p.value)
      maxValue = Math.max(maxValue, p.value)
    }
    if (minValue > maxValue) return null
    // One value alone has no range, and the library would label it with several identical ticks.
    const room = minValue === maxValue ? Math.abs(minValue) * 0.05 || 1 : 0
    return { priceRange: { minValue: minValue - room, maxValue: maxValue + room } }
  }

  private scale(): Scale {
    const time = this.chart.timeScale()
    const x0 = time.logicalToCoordinate(0 as Logical) ?? 0
    const x1 = time.logicalToCoordinate(1000 as Logical) ?? 1
    return { origin: this.calendar.from, x0, pixelsPerDay: (x1 - x0) / 1000 }
  }

  private overlay(index: number): IPanePrimitive<Time> {
    const drawLanes = (ctx: Context, size: Size) => {
      const withGaps = (this.panes[index] ?? []).filter(({ series }) => series.path.gaps.length)
      ctx.font = `11px ${this.theme.font}`
      withGaps.forEach(({ series }, i) => {
        drawGaps(ctx, series.path.gaps, this.scale(), size.width, size.height - 6 - (withGaps.length - 1 - i) * LANE_HEIGHT,
          { number: series.number, color: series.color, ink: this.theme.text, surface: this.theme.surface })
      })
    }
    const drawHover = (ctx: Context, size: Size) => {
      if (this.pinned !== null) {
        const x = Math.round(xOf(this.scale(), this.pinned)) + 0.5
        ctx.strokeStyle = this.theme.text
        ctx.lineWidth = 1
        ctx.setLineDash([2, 3])
        ctx.beginPath()
        ctx.moveTo(x, 0)
        ctx.lineTo(x, size.height)
        ctx.stroke()
        ctx.setLineDash([])
      }
      const day = this.hoverDay
      if (day === null) return
      for (const { series, api } of this.panes[index] ?? []) {
        drawActivePeriod(ctx, series.path, this.scale(), day, (v) => api.priceToCoordinate(v),
          { color: series.color, surface: this.theme.surface })
      }
    }
    const drawEnds = (ctx: Context, size: Size) => {
      const scale = this.scale()
      const labels = (this.panes[index] ?? []).flatMap(({ series, api }): LineNumber[] => {
        const { drawn } = series.path
        const p = drawn[lastStartingBy(drawn, scale.origin + (size.width - scale.x0) / scale.pixelsPerDay)]
        const y = p ? api.priceToCoordinate(p.value) : null
        const x = p ? xOf(scale, series.style === 'steps' ? p.end + 1 : p.start) : -1
        return y === null || x < -4 ? [] : [{ number: series.number, color: series.color, x: Math.min(x, size.width), y }]
      })
      ctx.font = `600 11px ${this.theme.font}`
      drawNumbers(ctx, labels, { width: size.width, top: this.insets[index] ?? 0, bottom: size.height }, { ink: this.theme.text, surface: this.theme.surface })
    }
    const view = (zOrder: 'normal' | 'top', draw: (ctx: Context, size: Size) => void) => ({
      zOrder: () => zOrder,
      renderer: () => ({
        draw: (target: Target) => target.useMediaCoordinateSpace(({ context, mediaSize }) => draw(context, mediaSize)),
      }),
    })
    const views = [view('normal', drawLanes), view('top', drawEnds), view('top', drawHover)]
    let redraw: (() => void) | null = null
    return {
      paneViews: () => views,
      attached: ({ requestUpdate }) => { this.redraws.add(redraw = requestUpdate) },
      detached: () => { if (redraw) this.redraws.delete(redraw) },
    }
  }

  private readonly onMove = (param: MouseEventParams<Time>) => {
    if (param.sourceEvent) this.resting = false
    if (this.placing || this.resting) return
    if (param.logical === undefined || !param.point) {
      this.hoverDay = null
      this.events.onHover(null)
      return
    }
    const day = this.dayAt(param.logical)
    this.hoverDay = day
    const pane = param.paneIndex ?? 0
    const boxes = this.paneBoxes()
    this.events.onHover({ day, pane, x: param.point.x + this.leftAxisWidth(), y: (boxes[pane]?.top ?? 0) + param.point.y })
  }

  private readonly onClick = (param: MouseEventParams<Time>) => {
    if (param.logical === undefined || !param.point) return
    const day = this.dayAt(param.logical)
    let best: { id: string; distance: number } | null = null
    for (const { series, api } of this.panes[param.paneIndex ?? 0] ?? []) {
      const p = series.path.drawn[indexContaining(series.path.drawn, day)]
      const y = p ? api.priceToCoordinate(p.value) : null
      // A series with no value on that day can still be asked about, but only if nothing else is there.
      const distance = y === null ? 1e6 : Math.abs(y - param.point.y)
      if (!best || distance < best.distance) best = { id: series.id, distance }
    }
    if (best) this.events.onPick(best.id, day)
  }

  private readonly onRange = (range: { from: number; to: number } | null) => {
    if (!range || this.calendar.to <= this.calendar.from) return
    const width = this.chart.timeScale().width()
    if (width !== this.width) {
      // The library keeps the pixels per day when its width changes. We keep the dates.
      this.width = width
      this.resting = true
      this.hoverDay = null
      this.events.onHover(null)
      this.showRange(this.wanted)
      return
    }
    if (performance.now() > this.userUntil) return
    const shown = { from: this.dayAt(range.from), to: this.dayAt(range.to) }
    const everything = shown.from === this.calendar.from && shown.to === this.calendar.to
    this.wanted = everything ? null : { from: this.calendar.from + range.from, to: this.calendar.from + range.to }
    this.events.onRange(everything ? null : shown)
  }

  private dayAt(logical: number): Day {
    return Math.min(this.calendar.to, Math.max(this.calendar.from, this.calendar.from + Math.round(logical)))
  }
}

interface Size {
  width: number
  height: number
}

interface Target {
  useMediaCoordinateSpace<T>(draw: (scope: { context: CanvasRenderingContext2D; mediaSize: Size }) => T): T
}

/** Each value twice, on the first and last day of its period, so the library knows the period is occupied. */
function items(path: Path): Item[] {
  const result: Item[] = []
  for (const p of path.drawn) {
    result.push({ time: seconds(p.start), value: p.value })
    if (p.end > p.start) result.push({ time: seconds(p.end), value: p.value })
  }
  return result
}

/** The finest step an axis label may take, from the size of the values. */
function smallestStep(path: Path): number {
  let size = 0
  for (const p of path.drawn) size = Math.max(size, Math.abs(p.value))
  if (size >= 1000) return 1
  if (size >= 10) return 0.01
  return size >= 0.1 ? 0.0001 : 0.000001
}

class PathView implements ICustomSeriesPaneView<Time, Item, CustomSeriesOptions> {
  private readonly paint: (ctx: Context, width: number, yOf: (value: number) => number | null) => void

  constructor(paint: PathView['paint']) {
    this.paint = paint
  }

  renderer() {
    return {
      draw: (target: Target, yOf: (value: number) => number | null) =>
        target.useMediaCoordinateSpace(({ context, mediaSize }) => this.paint(context, mediaSize.width, yOf)),
    }
  }

  update(): void {}

  priceValueBuilder(item: Item): number[] {
    return [item.value]
  }

  isWhitespace(item: Partial<Item>): item is CustomData<Time> {
    return item.value === undefined
  }

  defaultOptions(): CustomSeriesOptions {
    return customSeriesDefaultOptions
  }
}

