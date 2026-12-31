import { UNADJUSTED, type Adjust } from '../domain/adjust'
import { toDay } from '../domain/calendar'
import type { Transform } from '../domain/transform'
import { EMPTY, newSeries, seriesId, type Workspace } from '../domain/workspace'

interface ExampleSeries {
  id: string
  pane: number
  style?: 'line' | 'steps'
  adjust?: Partial<Adjust>
  transform?: Transform
}

export interface Example {
  name: string
  about: string
  from: string
  series: ExampleSeries[]
}

const YEAR_OVER_YEAR: Transform = { kind: 'percent', basis: { type: 'year' } }

/** Starting points. Each loads into the ordinary workspace, where everything can be changed. */
export const EXAMPLES: readonly Example[] = [
  {
    name: 'Household debt and interest',
    about: 'Debt and debt service as shares of household income, the rate households pay and the policy rate.',
    from: '2011-03-01',
    series: [
      { id: 'bcb-sgs-29037', pane: 0 },
      { id: 'bcb-sgs-29034', pane: 1 },
      { id: 'bcb-sgs-20716', pane: 2 },
      { id: 'bcb-sgs-432', pane: 2, style: 'steps' },
    ],
  },
  {
    name: 'Inflation, income and employment',
    about: 'IPCA over 12 months, real monthly earnings and unemployment.',
    from: '2012-01-01',
    series: [
      { id: 'ibge-sidra-1737-2265', pane: 0 },
      { id: 'ibge-sidra-5436-5933', pane: 1 },
      { id: 'ibge-sidra-4099-4099', pane: 2 },
      { id: 'ipea-pnadc12-tdesocmd12', pane: 2 },
    ],
  },
  {
    name: 'Government revenue, spending and debt',
    about: 'Central government flows in current reais, and two measures of public debt as shares of GDP.',
    from: '2008-01-01',
    series: [
      { id: 'stn-rtn-1.1-3', pane: 0 },
      { id: 'stn-rtn-1.1-4', pane: 0 },
      { id: 'bcb-sgs-13762', pane: 1 },
      { id: 'bcb-sgs-4513', pane: 1 },
    ],
  },
  {
    name: 'GDP and electricity',
    about: 'Change on a year earlier: quarterly GDP volume and monthly electricity consumption.',
    from: '2005-01-01',
    series: [
      { id: 'ibge-sidra-1620-583', pane: 0, transform: YEAR_OVER_YEAR },
      { id: 'epe-consumption-total', pane: 0, transform: YEAR_OVER_YEAR },
    ],
  },
  {
    name: 'Exchange rate and monetary policy',
    about: 'Reais per US dollar, the Selic target and 12-month inflation.',
    from: '1999-07-01',
    series: [
      { id: 'bcb-sgs-1', pane: 0 },
      { id: 'bcb-sgs-432', pane: 1, style: 'steps' },
      { id: 'ibge-sidra-1737-2265', pane: 2 },
    ],
  },
  {
    name: 'São Paulo and Brazil',
    about: 'Unemployment in both, and electricity consumption rebased to January 2015.',
    from: '2012-01-01',
    series: [
      { id: 'ibge-sidra-4099-4099', pane: 0 },
      { id: 'ibge-sidra-4099-4099-uf35', pane: 0 },
      { id: 'epe-consumption-total', pane: 1, transform: { kind: 'rebase', reference: toDay('2015-01-01') } },
      { id: 'epe-consumption-total-uf35', pane: 1, transform: { kind: 'rebase', reference: toDay('2015-01-01') } },
    ],
  },
]

/** `to` ends the visible range; the chart clips it to the last period it has. */
export function openExample(example: Example, to: string): Workspace {
  return example.series.reduce<Workspace>((workspace, s) => ({
    ...workspace,
    series: [...workspace.series, {
      ...newSeries(workspace, seriesId(s.id), s.pane), style: s.style ?? 'line',
      adjust: { ...UNADJUSTED, ...s.adjust }, transform: s.transform ?? { kind: 'original' },
    }],
  }), { ...EMPTY, name: example.name, range: { from: toDay(example.from), to: toDay(to) } })
}
