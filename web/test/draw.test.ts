import { describe, expect, it } from 'vitest'
import { drawNumbers, drawPath, type Context, type DrawOptions } from '../src/chart/draw'
import { DASHES, xOf, type Scale } from '../src/chart/geometry'
import { toDay } from '../src/domain/calendar'
import { buildPath } from '../src/domain/gaps'
import { applyTransform } from '../src/domain/transform'
import type { Point } from '../src/domain/types'
import { info, monthly, point } from './fixtures'

type Op = [name: string, ...numbers: number[]]

interface Painted {
  how: 'stroke' | 'fill'
  color: string
  dash: number[]
  offset: number
  ops: Op[]
}

/** A canvas context that remembers what was painted. */
function recorder(): { ctx: Context; painted: Painted[]; texts: [string, number, number][] } {
  const painted: Painted[] = []
  const texts: [string, number, number][] = []
  let ops: Op[] = []
  let dash: number[] = []
  const op = (name: string) => (...numbers: number[]) => { ops.push([name, ...numbers]) }
  const paint = (how: 'stroke' | 'fill') => () => {
    painted.push({ how, color: String(how === 'fill' ? ctx.fillStyle : ctx.strokeStyle), dash, offset: ctx.lineDashOffset, ops: [...ops] })
  }
  const ctx = {
    strokeStyle: '', fillStyle: '', lineDashOffset: 0, lineWidth: 1, globalAlpha: 1,
    beginPath: () => { ops = [] }, closePath: () => {}, setLineDash: (d: number[]) => { dash = d },
    moveTo: op('moveTo'), lineTo: op('lineTo'), arc: op('arc'), rect: op('rect'), fillRect: () => {},
    stroke: paint('stroke'), fill: paint('fill'),
    fillText: (text: string, x: number, y: number) => { texts.push([text, x, y]) }, measureText: () => ({ width: 7 }),
  }
  return { ctx: ctx as unknown as Context, painted, texts }
}

const WIDTH = 1100

/** Draws a whole history across the chart, as "All" does. */
function drawAll(points: Point[], frequency: 'DAILY' | 'MONTHLY', style: DrawOptions['style'] = 'line') {
  const path = buildPath(applyTransform(info({ frequency }), points, { kind: 'original' }).points, frequency)
  const from = points[0]!.start
  const scale: Scale = { origin: from, x0: 0, pixelsPerDay: WIDTH / (points.at(-1)!.end + 1 - from) }
  const { ctx, painted } = recorder()
  drawPath(ctx, path, scale, WIDTH, (v) => v, { color: 'blue', surface: 'white', style, bridgeGaps: false })
  return { painted, scale, lines: painted.filter((p) => p.how === 'stroke' && p.ops.some(([name]) => name === 'lineTo') && p.ops[0]![0] === 'moveTo') }
}

const markers = (painted: Painted[], shape: 'rect' | 'arc') => painted.filter((p) => p.how === 'fill' && p.ops[0]?.[0] === shape)

describe.each(['line', 'steps'] as const)('uncertain values at low zoom, drawn as %s', (style) => {
  const days = Array.from({ length: 10_000 }, (_, i): Point => {
    const day = toDay('1999-03-05') + i
    return { ...point('2000-01-01', '2000-01-01', 10), start: day, end: day, kind: i < 9_972 ? 'OBSERVED' : 'SCHEDULED' }
  })
  const { painted, lines, scale } = drawAll(days, 'DAILY', style)

  it('marks 28 scheduled days at the end of 27 years', () => {
    const squares = markers(painted, 'rect')
    expect(squares.length).toBeGreaterThan(0)
    expect(squares[0]!.ops[0]![1]! + 3).toBeCloseTo(xOf(scale, days[9_972]!.start))
  })
  it('starts their dash with its gap, since a short stretch would otherwise be all line', () => {
    const scheduled = lines.filter((l) => l.dash === DASHES.scheduled)
    expect(scheduled.length).toBeGreaterThan(0)
    expect(scheduled.every((l) => l.offset === DASHES.scheduled[0])).toBe(true)
  })
  it('marks one provisional month at the end of 40 years', () => {
    const months = monthly('1986-01-01', Array.from({ length: 480 }, (_, i) => i))
    months[479] = { ...months[479]!, stage: 'PROVISIONAL' }
    const hollow = markers(drawAll(months, 'MONTHLY', style).painted, 'arc').filter((m) => m.color === 'white')
    expect(hollow).toHaveLength(1)
  })
  it('marks every separate stretch, and leaves observed values bare', () => {
    const months = monthly('1986-01-01', Array.from({ length: 480 }, (_, i) => i))
    for (const i of [100, 101, 300]) months[i] = { ...months[i]!, kind: 'SCHEDULED' }
    const drawing = drawAll(months, 'MONTHLY', style).painted
    expect(markers(drawing, 'rect')).toHaveLength(2)
    expect(markers(drawing, 'arc')).toHaveLength(0)
  })
})

it('draws a segment like the less certain of its ends, in either order', () => {
  const months = monthly('2026-01-01', [1, 2, 3])
  const kinds = (...list: Point['kind'][]) => months.map((m, i) => ({ ...m, kind: list[i]! }))
  const dashes = (points: Point[]) => drawAll(points, 'MONTHLY').lines.map((l) => l.dash)
  expect(dashes(kinds('OBSERVED', 'FORECAST', 'ESTIMATED'))).toEqual([DASHES.forecast])
  expect(dashes(kinds('ESTIMATED', 'FORECAST', 'FORECAST'))).toEqual([DASHES.forecast])
  expect(dashes(kinds('ESTIMATED', 'OBSERVED', 'OBSERVED'))).toEqual([DASHES.estimated, DASHES.solid])
})

describe('numbers at the ends of lines', () => {
  const draw = (lines: [number: number, x: number, y: number][]) => {
    const { ctx, texts } = recorder()
    drawNumbers(ctx, lines.map(([number, x, y]) => ({ number, x, y, color: 'grey' })), { width: 1100, top: 20, bottom: 200 }, { ink: 'black', surface: 'white' })
    return new Map(texts.map(([text, x, y]) => [Number(text), { x, y }]))
  }
  it('keep the order of the lines and never cover each other or leave the pane', () => {
    const at = draw([[9, 1100, 195], [10, 1100, 52], [11, 1100, 198], [12, 1100, 53], [1, 1100, 5], [2, 1100, 197]])
    const ys = [1, 10, 12, 9, 2, 11].map((n) => at.get(n)!.y)
    expect(ys.slice(1).every((y, i) => y - ys[i]! >= 12)).toBe(true)
    expect(ys[0]).toBeGreaterThanOrEqual(26)
    expect(ys.at(-1)).toBeLessThanOrEqual(194)
  })
  it('stand beside a line that ends within the chart, and do not move for labels elsewhere', () => {
    expect(draw([[1, 1100, 60], [2, 300, 50]]).get(2)).toEqual({ x: 317, y: 50 })
  })
})
