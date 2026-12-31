import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, request } from '../src/api/client'
import { searchSeries } from '../src/api/catalog'
import { parseWithDecimals } from '../src/api/json'
import { loadHistory } from '../src/api/series'
import { toIso } from '../src/domain/calendar'

afterEach(() => vi.unstubAllGlobals())

function table(starts: string[], truncated: boolean, recordedBy = '2026-12-30T10:00:00Z') {
  return {
    count: starts.length, truncated, recordedBy, periodStarts: starts, periodEnds: starts, startTimes: starts.map(() => null),
    values: starts.map((_, i) => i), kinds: starts.map(() => 'OBSERVED'), missingReasons: starts.map(() => null),
    stages: starts.map(() => 'UNSPECIFIED'), knownFrom: starts.map(() => '2026-12-30'), revisionCounts: starts.map(() => 1),
  }
}

const INFO = {
  id: 'a', externalCode: '1', title: 'T', frequency: 'DAILY', transformation: 'NONE', unit: { code: 'brl', name: '', symbol: '' },
  dimensions: null, indicator: { id: 'i', code: '', name: '', producer: null }, dataset: { id: 'd', code: '', title: '', publisher: null },
}

function serve(...answers: unknown[]) {
  const sent: { variables: Record<string, unknown> }[] = []
  vi.stubGlobal('fetch', (_: string, init: { body: string }) => {
    sent.push(JSON.parse(init.body))
    return Promise.resolve(new Response(JSON.stringify(answers[sent.length - 1])))
  })
  return sent
}

describe('decimals', () => {
  it('keeps the digits the server wrote', () => {
    expect(parseWithDecimals('{"value":1.500,"values":[12345678901234567.89,null,0.10],"count":3}'))
      .toEqual({ value: '1.500', values: ['12345678901234567.89', null, '0.10'], count: 3 })
  })
})

describe('history', () => {
  it('pages until nothing is left out, against one state of the log', async () => {
    const sent = serve(
      { data: { node: { ...INFO, observations: table(['2026-12-28', '2026-12-29'], true) } } },
      { data: { node: { observations: table(['2026-12-30'], false) } } },
    )
    const history = await loadHistory('a', { asOf: null, recordedBy: null }, new AbortController().signal)
    expect(history.points.map((p) => toIso(p.start))).toEqual(['2026-12-28', '2026-12-29', '2026-12-30'])
    expect(history.pages).toBe(2)
    expect(sent[1]!.variables).toMatchObject({ from: '2026-12-30', recordedBy: '2026-12-30T10:00:00Z', info: false })
  })
  it('fails on an unknown series', async () => {
    serve({ data: { node: null } })
    await expect(loadHistory('a', { asOf: null, recordedBy: null }, new AbortController().signal)).rejects.toThrow(/does not exist/)
  })
})

it('asks for the latest values under the chosen dates', async () => {
  const sent = serve({ data: { catalog: { search: { total: 0, series: [] } } } })
  await searchSeries('ipca', {}, 0, { asOf: '2026-12-31', recordedBy: '2026-12-30T10:00:00Z' }, new AbortController().signal)
  expect(sent[0]!.variables).toMatchObject({ asOf: '2026-12-31', recordedBy: '2026-12-30T10:00:00Z' })
})

describe('errors', () => {
  it('never treats an answer with errors as complete', async () => {
    serve({ data: { node: {} }, errors: [{ message: 'Too costly', extensions: { code: 'QUERY_TOO_COMPLEX' } }] })
    const error = await request('{x}', {}).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect(error).toMatchObject({ message: 'Too costly', code: 'QUERY_TOO_COMPLEX' })
  })
  it('says when the server is not there', async () => {
    vi.stubGlobal('fetch', () => Promise.reject(new TypeError('Failed to fetch')))
    await expect(request('{x}', {})).rejects.toThrow(/does not answer/)
  })
})
