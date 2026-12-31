import { readFileSync } from 'node:fs'
import { buildSchema, parse, validate } from 'graphql'
import { afterEach, describe, expect, it, vi } from 'vitest'
import * as catalog from '../src/api/catalog'
import { loadObservation, loadSeriesDetails } from '../src/api/inspect'
import { loadHistory } from '../src/api/series'
import { OPERATIONS } from '../src/playground/examples'

// Every operation the client sends is checked against the schema files the server is built from.
const read = (path: string) => readFileSync(new URL(`../../tenants/${path}`, import.meta.url), 'utf8')
const VIADUCT = `
  directive @resolver(isBatching: Boolean, isSelective: Boolean) on FIELD_DEFINITION | OBJECT
  directive @namespaceType on OBJECT
  directive @idOf(type: String!) on ARGUMENT_DEFINITION | INPUT_FIELD_DEFINITION | FIELD_DEFINITION
  scalar Date
  scalar DateTime
  scalar BigDecimal
  scalar Long
  interface Node { id: ID! }
  type Query { node(id: ID!): Node nodes(ids: [ID!]!): [Node]! }`
const schema = buildSchema([
  VIADUCT, read('catalog/src/main/viaduct/schema/catalog.graphqls'), read('economy/src/main/viaduct/schema/economy.graphqls'),
].join('\n'))
const problems = (query: string) => validate(schema, parse(query)).map((e) => e.message)

afterEach(() => vi.unstubAllGlobals())

describe('operations match the schema', () => {
  const signal = new AbortController().signal
  const latest = { asOf: null, recordedBy: null }
  it.each<[string, () => Promise<unknown>]>([
    ['search', () => catalog.searchSeries('x', {}, 0, latest, signal)],
    ['datasets', () => catalog.loadDatasets(signal)],
    ['dimensions', () => catalog.loadDimensions({}, signal)],
    ['dimension values', () => catalog.loadDimensionValues('geography', null, {}, '', signal)],
    ['recording span', () => catalog.loadRecordingSpan(signal)],
    ['history', () => loadHistory('x', latest, signal)],
    ['series details', () => loadSeriesDetails('x', signal)],
    ['observation', () => loadObservation('x', '2026-01-01', latest, signal)],
  ])('%s', async (_, send) => {
    let query = ''
    vi.stubGlobal('fetch', (_: string, init: { body: string }) => {
      query = (JSON.parse(init.body) as { query: string }).query
      return Promise.reject(new Error('not sent'))
    })
    await send().catch(() => undefined)
    expect(problems(query)).toEqual([])
  })

  it.each(OPERATIONS.flatMap((g) => g.operations).map((o) => [o.name, o.query]))('example: %s', (_, query) => {
    expect(problems(query)).toEqual([])
  })
})
