import { indexContaining, type Day } from '../domain/calendar'
import type { Gap, GapReason, Path } from '../domain/gaps'
import { DASHES, dashOf, sliceFor, thin, xOf, type Dash, type Scale, type XY } from './geometry'

export type Context = CanvasRenderingContext2D

export interface DrawOptions {
  color: string
  surface: string
  style: 'line' | 'steps'
  bridgeGaps: boolean
}

const POINT_ROOM = 12
const MARKED_POINT_ROOM = 8

/** Draws one series in media coordinates. A segment looks like the less certain of its two ends. */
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
  const endOf = (i: number) => xOf(scale, drawn[i]!.end + 1)

  ctx.strokeStyle = options.color
  ctx.lineJoin = 'round'

  let run: XY[] = []
  let runDash: Dash = 'solid'
  const flush = () => {
    stroke(ctx, run.length > width * 2 ? thin(run) : run, DASHES[runDash], 2)
    run = []
  }
  for (let i = from; i < to; i++) {
    const here = at[i - from]!
    const dash = dashOf(drawn[i]!)
    if (i > from) {
      const before = at[i - from - 1]!
      const beforeDash = dashOf(drawn[i - 1]!)
      const start = options.style === 'steps' ? { x: Math.min(endOf(i - 1), here.x), y: before.y } : before
      if (joined[i]) {
        const segment = options.style === 'steps' ? beforeDash : dash === 'solid' ? beforeDash : dash
        if (segment !== runDash || !run.length) {
          flush()
          runDash = segment
          run.push(before)
        }
        if (start !== before) run.push(start)
        run.push(here)
        continue
      }
      flush()
      if (options.bridgeGaps) {
        ctx.globalAlpha = 0.65
        stroke(ctx, [start, here], [1, 5], 1.5)
        ctx.globalAlpha = 1
      }
    }
    if (options.style === 'steps' && !joined[i + 1]) stroke(ctx, [here, { x: endOf(i), y: here.y }], DASHES[dash], 2)
  }
  flush()
  if (options.style === 'steps') {
    // The last period of a joined stretch still has its own length.
    for (let i = from; i < to; i++) {
      if (joined[i] && !joined[i + 1]) stroke(ctx, [at[i - from]!, { x: endOf(i), y: at[i - from]!.y }], DASHES[dashOf(drawn[i]!)], 2)
    }
  }

  const room = to - from > 1 ? (at.at(-1)!.x - at[0]!.x) / (to - from - 1) : Infinity
  for (let i = from; i < to; i++) {
    const p = drawn[i]!
    const alone = !joined[i] && !joined[i + 1]
    const marked = dashOf(p) !== 'solid'
    if (room >= (marked ? MARKED_POINT_ROOM : POINT_ROOM) || alone) {
      drawMarker(ctx, at[i - from]!, p, options, room < 8 && !marked ? 1.5 : 3)
    }
  }
}

function stroke(ctx: Context, points: readonly XY[], dash: number[], width: number): void {
  if (points.length < 2) return
  ctx.lineWidth = width
  ctx.setLineDash(dash)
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
export function drawGaps(ctx: Context, gaps: readonly Gap[], scale: Scale, width: number, y: number, color: string): void {
  let covered = -Infinity
  for (const gap of gaps) {
    const left = xOf(scale, gap.start)
    const right = xOf(scale, gap.end + 1)
    if (right < 0 || left > width || right <= covered + 0.5) continue
    covered = Math.max(right, left + 1)
    drawGap(ctx, gap.reason, Math.max(left, -5), Math.min(right, width + 5), y, color)
  }
}

export function drawGap(ctx: Context, reason: GapReason, left: number, right: number, y: number, color: string): void {
  ctx.strokeStyle = color
  ctx.fillStyle = color
  ctx.lineWidth = 1.25
  if (reason === 'ABSENT' || reason === 'NOT_CALCULATED') {
    ctx.globalAlpha = reason === 'ABSENT' ? 1 : 0.45
    stroke(ctx, [{ x: left, y }, { x: Math.max(right, left + 1), y }], [1, 3], 1.5)
    ctx.globalAlpha = 1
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
