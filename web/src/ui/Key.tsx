import { useEffect, useRef } from 'react'
import { drawGap, drawMarker, type Context } from '../chart/draw'
import { DASHES, dashOf } from '../chart/geometry'
import type { GapReason } from '../domain/gaps'
import { GAP } from '../domain/wording'
import notices from '../../build/notices.txt?url&no-inline'

const KINDS = [
  ['Observed', 'OBSERVED', 'UNSPECIFIED'], ['Provisional: the source expects to revise it', 'OBSERVED', 'PROVISIONAL'],
  ['Estimated', 'ESTIMATED', 'UNSPECIFIED'], ['Estimated, provisional', 'ESTIMATED', 'PROVISIONAL'],
  ['Forecast', 'FORECAST', 'UNSPECIFIED'], ['Forecast, provisional', 'FORECAST', 'PROVISIONAL'],
  ['Scheduled: decided for a future period', 'SCHEDULED', 'UNSPECIFIED'],
] as const

const GAPS: GapReason[] = ['UNAVAILABLE', 'SUPPRESSED', 'WITHDRAWN', 'NOT_STATED', 'AMBIGUOUS', 'ABSENT', 'NOT_CALCULATED']

/** Explains the marks with the code that draws them, so the two cannot disagree. */
export function Key({ dark }: { dark: boolean }) {
  return (
    <div className="key">
      <h2>Reading the chart</h2>
      <p>
        Equal time takes equal width. A value sits at the start of its period; the crosshair underlines the whole
        period and shows the value of the period containing that day.
      </p>
      <ul>
        {KINDS.map(([label, kind, stage]) => (
          <li key={label}>
            <Sample dark={dark} draw={(ctx, color, surface) => {
              ctx.strokeStyle = color
              ctx.lineWidth = 2
              ctx.setLineDash(DASHES[dashOf({ kind, stage })])
              ctx.beginPath(); ctx.moveTo(0, 8); ctx.lineTo(44, 8); ctx.stroke()
              ctx.setLineDash([])
              drawMarker(ctx, { x: 22, y: 8 }, { kind, stage }, { color, surface })
            }} />{label}
          </li>
        ))}
      </ul>
      <p>
        The number beside a colour is the place in the series list. It also stands at the end of the line, because
        colours repeat beyond eight series. Long decimals are shortened here and in the list; the table and the
        inspector have every digit.
      </p>
      <p>A line breaks wherever a period has no value. The foot of the pane says why:</p>
      <ul>
        {GAPS.map((reason) => (
          <li key={reason}><Sample dark={dark} draw={(ctx, color) => drawGap(ctx, reason, 10, 34, 8, color)} />{GAP[reason]}</li>
        ))}
      </ul>
      <p>
        Business-day series break after seven days without a record, since weekends and holidays are not recorded
        as missing. Their change on a year earlier starts from the last recorded day on or before the same date, at
        most seven days back; a day without such a base breaks the line. Irregular series are drawn as points, because nothing says what lies between them.
      </p>
      <p>
        Charts by <a href="https://www.tradingview.com/" target="_blank" rel="noreferrer noopener">TradingView</a>{' '}
        Lightweight Charts™, © 2025 TradingView, Inc., under the Apache License 2.0. <a href={notices} target="_blank">All notices</a>
      </p>
    </div>
  )
}

function Sample({ draw, dark }: { draw(ctx: Context, color: string, surface: string): void; dark: boolean }) {
  const canvas = useRef<HTMLCanvasElement>(null)
  useEffect(() => {
    const element = canvas.current!
    const ratio = devicePixelRatio || 1
    element.width = 44 * ratio
    element.height = 16 * ratio
    const ctx = element.getContext('2d')!
    ctx.scale(ratio, ratio)
    const style = getComputedStyle(element)
    draw(ctx, style.getPropertyValue('--ink').trim(), style.getPropertyValue('--surface').trim())
  }, [dark])
  return <canvas ref={canvas} style={{ width: 44, height: 16 }} aria-hidden />
}
