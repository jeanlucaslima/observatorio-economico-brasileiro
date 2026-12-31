import { seriesId } from '../domain/workspace'

const files = import.meta.glob<string>('./examples/*.graphql', { query: '?raw', import: 'default', eager: true })

export interface Operation {
  name: string
  query: string
  variables: Record<string, unknown>
}

function operation(name: string, file: string, variables: Record<string, unknown>): Operation {
  const query = files[`./examples/${file}.graphql`]
  if (query === undefined) throw new Error(`No example file ${file}`)
  return { name, query, variables }
}

export const OPERATIONS: readonly { group: string; operations: Operation[] }[] = [
  { group: 'Finding series', operations: [
    operation('Search', 'search-series', { text: 'unemployment sao paulo', filter: { frequency: 'QUARTERLY' } }),
    operation('Places and categories', 'dimensions', { filter: { frequency: 'MONTHLY' }, dimension: 'geography' }),
    operation('Indicators by name', 'unemployment', { search: 'taxa de desocupacao', from: '2026-01-01' }),
  ] },
  { group: 'Reading values', operations: [
    operation('Ten headline series', 'ten-series', {
      ids: ['bcb-sgs-29037', 'bcb-sgs-29034', 'ibge-sidra-1737-2265', 'bcb-sgs-13762', 'ibge-sidra-4099-4099',
        'ibge-sidra-1620-583', 'bcb-sgs-1', 'epe-consumption-total', 'stn-rtn-1.5-2', 'bcb-sgs-432'].map(seriesId),
      from: '2026-07-01', to: '2026-12-31',
    }),
    operation('A price index', 'inflation', { code: 'IPCA', from: '2026-06-01' }),
    operation('Real interest rate', 'real-interest-rate', { month: '2026-11-01' }),
    operation('Public debt', 'public-debt', { from: '2026-05-01' }),
    operation('Credit delinquency in a state', 'credit-delinquency-by-state', { state: '35', from: '2026-07-01' }),
    operation('What the market expected of one year', 'expectations-of-a-year', { year: '2026', from: '2026-10-01' }),
    operation('Household debt, arrears and income', 'household-finances', {
      ids: ['bcb-sgs-29037', 'bcb-sgs-29034', 'bcb-sgs-21084', 'bcb-sgs-21148', 'bcb-sgs-29025', 'ibge-sidra-5606-6293'].map(seriesId),
      from: '2025-06-01', recordedBy: null,
    }),
    operation('Electricity', 'electricity', { from: '2026-06-01' }),
    operation('Estimates, forecasts and gaps', 'kinds-of-values', {
      ids: ['conab-algodao-pluma-area', 'bcb-sgs-432', 'ibge-sidra-9510-662-c12762-116880-uf11'].map(seriesId), last: 40,
    }),
    operation('A long history', 'long-history', { id: seriesId('bcb-sgs-11'), from: null }),
  ] },
  { group: 'Evidence', operations: [
    operation('One value', 'provenance', { id: seriesId('ipea-pnadc12-tdesocmd12'), periodStart: '2026-09-01' }),
    operation('Many periods', 'provenance-of-many-periods', { id: seriesId('bcb-sgs-29037'), last: 10 }),
    operation('Coverage and findings', 'coverage-and-findings', { id: seriesId('bcb-sgs-29037') }),
    operation('Earlier knowledge', 'time-travel', {
      id: seriesId('ipea-pnadc12-tdesocmd12'), period: '2026-09-01', recordedBy: '2026-12-30T09:00:00Z', asOf: '2026-12-29',
    }),
  ] },
  { group: 'Mistakes', operations: [
    operation('An impossible date', 'error-impossible-date', { id: seriesId('bcb-sgs-1') }),
    operation('An unknown series', 'unknown-series', { id: seriesId('does-not-exist') }),
  ] },
]
