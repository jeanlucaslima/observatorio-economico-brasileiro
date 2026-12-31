import { indexContaining, type Day } from '../domain/calendar'
import type { Gap, GapReason, Path } from '../domain/gaps'
import { DASHES, dashOf, lessCertain, sliceFor, thin, xOf, type Dash, type Scale, type XY } from './geometry'

export type Context = CanvasRenderingContext2D

export interface DrawOptions {
  color: string
  surface: string
  style: 'line' | 'steps'
  bridgeGaps: boolean
}

const POINT_ROOM = 12
const MARKED_POINT_ROOM = 8

/** Distance between the marks of a stretch whose values are too close together to mark each one. */
const STRETCH_MARK_DISTANCE = 48

/**
 * Draws one series in media coordinates. A line between two values looks like the less certain of the two;
 * a step looks like its own value. Every stretch of uncertain values has a mark, however short it is.
 */
export function drawPath(
  ctx: Context, path: Path, scale: Scale, width: number, yOf: (value: number) => number | null, options: DrawOptions,
): void {
  const { drawn, joined } = path
  const firstDay = scale.origin - scale.x0 / scale.pixelsPerDay
  const [from, to] = sliceFor(drawn, Math.floor(firstDay), Math.ceil(firstDay + width / scale.pixelsPerDay))
  if (from >= to) return
  const at: XY[] = []
  for (let i = from; i < to; i++) {
    const y = yOf(drawn[i]!.value)
    if (y === null) return
    at.push({ x: xOf(scale, drawn[i]!.start), y })
  }
  const steps = options.style === 'steps'
  const endOf = (i: number) => xOf(scale, drawn[i]!.end + 1)

  ctx.strokeStyle = options.color
  ctx.lineJoin = 'round'

  let run: XY[] = []
  let runDash: Dash = 'solid'
  const flush = () => {
    stroke(ctx, run.length > width * 2 ? thin(run) : run, DASHES[runDash], 2)
    run = []
  }
  const extend = (dash: Dash, start: XY, ...rest: XY[]) => {
    if (dash !== runDash || !run.length) {
      flush()
      runDash = dash
      run.push(start)
    }
    run.push(...rest)
  }
  for (let i = from; i < to; i++) {
    const here = at[i - from]!
    const dash = dashOf(drawn[i]!)
    if (i > from) {
      const before = at[i - from - 1]!
      const beforeDash = dashOf(drawn[i - 1]!)
      const corner = { x: Math.min(endOf(i - 1), here.x), y: before.y }
      if (joined[i]) {
        if (steps) extend(beforeDash, before, corner, here)
        else extend(lessCertain(beforeDash, dash), before, here)
      } else {
        flush()
        if (options.bridgeGaps) {
          ctx.globalAlpha = 0.65
          stroke(ctx, [steps ? corner : before, here], [1, 5], 1.5)
          ctx.globalAlpha = 1
        }
      }
    }
    // The last period of a joined stretch still has its own length.
    if (steps && !joined[i + 1]) extend(dash, here, { x: endOf(i), y: here.y })
  }
  flush()
  drawMarkers(ctx, path, from, at, width, options)
}

function drawMarkers(ctx: Context, { drawn, joined }: Path, from: number, at: readonly XY[], width: number, options: DrawOptions): void {
  const room = at.length > 1 ? (at.at(-1)!.x - at[0]!.x) / (at.length - 1) : Infinity
  let stretch = ''
  let lastMark = -Infinity
  at.forEach((here, k) => {
    const i = from + k
    const p = drawn[i]!
    const alone = !joined[i] && !joined[i + 1]
    if (dashOf(p) === 'solid') {
      stretch = ''
      if (room >= POINT_ROOM || alone) drawMarker(ctx, here, p, options, room < 8 ? 1.5 : 3)
      return
    }
    const look = `${p.kind} ${p.stage}`
    const starts = look !== stretch || !joined[i]
    const visible = here.x >= 0 && here.x <= width
    if (room >= MARKED_POINT_ROOM || alone || (visible && (starts || here.x - lastMark >= STRETCH_MARK_DISTANCE))) {
      drawMarker(ctx, here, p, options)
      lastMark = here.x
    }
    // A stretch that began out of view gets its mark at the first value in view.
    stretch = visible ? look : ''
  })
}

/** Dashed lines start with their gap: a short stretch would otherwise be one long dash, like an ordinary line. */
function stroke(ctx: Context, points: readonly XY[], dash: number[], width: number): void {
  if (points.length < 2) return
  ctx.lineWidth = width
  ctx.setLineDash(dash)
  ctx.lineDashOffset = dash[0] ?? 0
  ctx.beginPath()
  ctx.moveTo(points[0]!.x, points[0]!.y)
  for (let i = 1; i < points.length; i++) ctx.lineTo(points[i]!.x, points[i]!.y)
  ctx.stroke()
  ctx.setLineDash([])
}

/** Circle: observed. Triangle: estimated. Diamond: forecast. Square: scheduled. Hollow: provisional. */
export function drawMarker(
  ctx: Context, { x, y }: XY, p: { kind: string; stage: string }, colors: { color: string; surface: string }, r = 3,
): void {
  ctx.beginPath()
  if (p.kind === 'ESTIMATED') polygon(ctx, [[x, y - r - 1.5], [x + r + 1, y + r], [x - r - 1, y + r]])
  else if (p.kind === 'FORECAST') polygon(ctx, [[x, y - r - 1.5], [x + r + 1.5, y], [x, y + r + 1.5], [x - r - 1.5, y]])
  else if (p.kind === 'SCHEDULED') ctx.rect(x - r, y - r, 2 * r, 2 * r)
  else ctx.arc(x, y, r, 0, 2 * Math.PI)
  const hollow = p.stage === 'PROVISIONAL'
  ctx.fillStyle = hollow ? colors.surface : colors.color
  ctx.fill()
  if (hollow) {
    ctx.strokeStyle = colors.color
    ctx.lineWidth = 1.5
    ctx.stroke()
  }
}

function polygon(ctx: Context, corners: [number, number][]): void {
  corners.forEach(([x, y], i) => (i ? ctx.lineTo(x, y) : ctx.moveTo(x, y)))
  ctx.closePath()
}

export const LANE_HEIGHT = 8

/** Marks the periods without a value on a line of their own at the foot of the pane, one line per series. */
export function drawGaps(
  ctx: Context, gaps: readonly Gap[], scale: Scale, width: number, y: number,
  { number, color, ink, surface }: { number: number; color: string; ink: string; surface: string },
): void {
  let covered = -Infinity
  for (const gap of gaps) {
    const left = xOf(scale, gap.start)
    const right = xOf(scale, gap.end + 1)
    if (right < 0 || left > width || right <= covered + 0.5) continue
    covered = Math.max(right, left + 1)
    const from = Math.max(left, -5)
    const to = Math.min(right, width + 5)
    // Nothing recorded at all is easily taken for a line that merely pauses, so it is shaded and named.
    if (gap.reason === 'ABSENT' && to - from >= 16) {
      ctx.globalAlpha = 0.1
      ctx.fillStyle = color
      ctx.fillRect(from, 0, to - from, y)
      ctx.globalAlpha = 1
    }
    drawGap(ctx, gap.reason, from, to, y, color)
    if (gap.reason === 'ABSENT') {
      const text = `${number} no record`
      const room = ctx.measureText(text).width + 8
      if (to - from < room + 12) continue
      ctx.fillStyle = surface
      ctx.fillRect((from + to - room) / 2, y - 7, room, 14)
      ctx.fillStyle = ink
      ctx.textAlign = 'center'
      ctx.textBaseline = 'middle'
      ctx.fillText(text, (from + to) / 2, y)
    }
  }
}

export function drawGap(ctx: Context, reason: GapReason, left: number, right: number, y: number, color: string): void {
  ctx.strokeStyle = color
  ctx.fillStyle = color
  ctx.lineWidth = 1.25
  if (reason === 'NOT_CALCULATED') {
    ctx.globalAlpha = 0.45
    stroke(ctx, [{ x: left, y }, { x: Math.max(right, left + 1), y }], [1, 3], 1.5)
    ctx.globalAlpha = 1
    return
  }
  if (reason === 'ABSENT') {
    stroke(ctx, [{ x: left, y }, { x: Math.max(right, left + 1), y }], [], 1.5)
    if (right - left >= 7) for (const x of [left + 0.75, right - 0.75]) stroke(ctx, [{ x, y: y - 3 }, { x, y: y + 3 }], [], 1.5)
    return
  }
  if (right - left < 7) {
    // Too narrow for a sign. Withheld values stay full height so they still stand out.
    const h = reason === 'SUPPRESSED' ? 6 : 3
    ctx.fillRect(left, y - h / 2, Math.max(1, right - left - 0.5), h)
    return
  }
  const x = left + Math.min((right - left) / 2, 6)
  const r = 2.5
  ctx.beginPath()
  switch (reason) {
    case 'SUPPRESSED':
      ctx.moveTo(x - r, y - r); ctx.lineTo(x + r, y + r); ctx.moveTo(x + r, y - r); ctx.lineTo(x - r, y + r)
      break
    case 'UNAVAILABLE':
      ctx.rect(x - r, y - r, 2 * r, 2 * r)
      break
    case 'WITHDRAWN':
      ctx.moveTo(x - r - 1, y); ctx.lineTo(x + r + 1, y)
      break
    case 'AMBIGUOUS':
      polygon(ctx, [[x, y - r - 1], [x + r + 1, y], [x, y + r + 1], [x - r - 1, y]])
      break
    default:
      ctx.arc(x, y, r, 0, 2 * Math.PI)
  }
  ctx.stroke()
}

/** Underlines the whole period the crosshair is in, so a quarter never reads as a day. */
export function drawActivePeriod(
  ctx: Context, path: Path, scale: Scale, day: Day, yOf: (value: number) => number | null,
  colors: { color: string; surface: string },
): void {
  const p = path.drawn[indexContaining(path.drawn, day)]
  const y = p ? yOf(p.value) : null
  if (!p || y === null) return
  const x = xOf(scale, p.start)
  const end = xOf(scale, p.end + 1)
  if (end - x > 6) {
    ctx.globalAlpha = 0.3
    ctx.fillStyle = colors.color
    ctx.fillRect(x, y - 3.5, end - x, 7)
    ctx.globalAlpha = 1
  }
  ctx.beginPath()
  ctx.arc(x, y, 6, 0, 2 * Math.PI)
  ctx.fillStyle = colors.surface
  ctx.fill()
  drawMarker(ctx, { x, y }, p, colors, 4)
}

export interface LineNumber extends XY {
  number: number
  color: string
}

const LABEL = { width: 26, height: 12 }

/** Numbers the lines at their ends, because a workspace may hold more series than there are distinct colours. */
export function drawNumbers(
  ctx: Context, lines: readonly LineNumber[], area: { width: number; top: number; bottom: number }, colors: { ink: string; surface: string },
): void {
  // Beside the end if there is room, otherwise above the line.
  const labels = lines.map((line) => (line.x + LABEL.width + 6 <= area.width
    ? { ...line, x: line.x + 6 } : { ...line, x: area.width - LABEL.width, y: line.y - 10 }))
  spread(labels, area.top + LABEL.height / 2, area.bottom - LABEL.height / 2)
  ctx.textAlign = 'left'
  ctx.textBaseline = 'middle'
  for (const { x, y, color, number } of labels) {
    ctx.globalAlpha = 0.8
    ctx.fillStyle = colors.surface
    ctx.fillRect(x - 2, y - LABEL.height / 2, LABEL.width + 2, LABEL.height)
    ctx.globalAlpha = 1
    ctx.fillStyle = color
    ctx.fillRect(x, y - 1.5, 8, 3)
    ctx.fillStyle = colors.ink
    ctx.fillText(String(number), x + 11, y)
  }
}

/** Moves labels apart until none covers another, keeping them in the order of their lines from top to bottom. */
function spread(labels: XY[], top: number, bottom: number): void {
  const order = [...labels].sort((a, b) => a.y - b.y)
  const meets = (a: XY, b: XY) => Math.abs(a.x - b.x) < LABEL.width
  order.forEach((label, i) => {
    label.y = Math.max(label.y, top, ...order.slice(0, i).filter((o) => meets(o, label)).map((o) => o.y + LABEL.height))
  })
  order.reverse().forEach((label, i) => {
    label.y = Math.min(label.y, bottom, ...order.slice(0, i).filter((o) => meets(o, label)).map((o) => o.y - LABEL.height))
  })
}
