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
  {
    name: 'Income, debt service and spending',
    about: 'Change on a year earlier of real wages, real disposable income and household consumption, beside the share of income that debt service takes.',
    from: '2013-01-01',
    series: [
      { id: 'ibge-sidra-5606-6293', pane: 0, transform: YEAR_OVER_YEAR },
      { id: 'bcb-sgs-29025', pane: 0, transform: YEAR_OVER_YEAR },
      { id: 'ibge-sidra-1621-584-c11255-93404', pane: 0, transform: YEAR_OVER_YEAR },
      { id: 'bcb-sgs-29034', pane: 1 },
      { id: 'bcb-sgs-29033', pane: 1 },
    ],
  },
  {
    name: 'Household arrears by kind of loan',
    about: 'Share of credit more than 90 days late: rural, cards, personal, private payroll, vehicles, housing. New accounting rules from January 2025 keep late loans on the books longer, so levels before and after do not compare.',
    from: '2019-01-01',
    series: [
      { id: 'bcb-sgs-21084', pane: 0 },
      { id: 'bcb-sgs-21148', pane: 1 },
      { id: 'bcb-sgs-21129', pane: 1 },
      { id: 'bcb-sgs-21114', pane: 1 },
      { id: 'bcb-sgs-21116', pane: 1 },
      { id: 'bcb-sgs-21121', pane: 1 },
      { id: 'bcb-sgs-21151', pane: 1 },
    ],
  },
  {
    name: 'Public accounts in real terms',
    about: 'Real growth of central government revenue and spending over 12 months, then the public sector\'s interest bill, primary deficit and gross debt as shares of GDP.',
    from: '2011-01-01',
    series: [
      { id: 'stn-rtn-1.1-3', pane: 0, adjust: { real: true, sum: true }, transform: YEAR_OVER_YEAR },
      { id: 'stn-rtn-1.1-4', pane: 0, adjust: { real: true, sum: true }, transform: YEAR_OVER_YEAR },
      { id: 'bcb-sgs-5760', pane: 1 },
      { id: 'bcb-sgs-5793', pane: 1 },
      { id: 'bcb-sgs-13762', pane: 2 },
    ],
  },
  {
    name: 'Hiring and dismissals',
    about: 'Formal admissions and separations over 12 months against a year earlier, and the change of the number of formal jobs over a year.',
    from: '2021-01-01',
    series: [
      { id: 'ipea-caged12-admisnaju12', pane: 0, adjust: { sum: true }, transform: YEAR_OVER_YEAR },
      { id: 'ipea-caged12-deslignaju12', pane: 0, adjust: { sum: true }, transform: YEAR_OVER_YEAR },
      { id: 'bcb-sgs-28763', pane: 1, transform: YEAR_OVER_YEAR },
    ],
  },
  {
    name: 'What the market expected of inflation',
    about: 'Median Focus expectation of each year\'s IPCA as the survey dates went by, how far respondents disagree, and the 12-month IPCA that happened.',
    from: '2021-01-01',
    series: [
      { id: 'bcb-focus-ipca-2024', pane: 0 },
      { id: 'bcb-focus-ipca-2025', pane: 0 },
      { id: 'bcb-focus-ipca-2026', pane: 0 },
      { id: 'bcb-focus-ipca-2027', pane: 0 },
      { id: 'ibge-sidra-1737-2265', pane: 0, style: 'steps' },
      { id: 'bcb-focus-ipca-stddev-2026', pane: 1 },
      { id: 'bcb-focus-ipca-stddev-2027', pane: 1 },
    ],
  },
  {
    name: 'External accounts',
    about: 'Current account and direct investment as shares of GDP, reserves beside short-term external debt, and the exchange rate.',
    from: '2010-01-01',
    series: [
      { id: 'bcb-sgs-23079', pane: 0 },
      { id: 'bcb-sgs-23080', pane: 0 },
      { id: 'bcb-sgs-3546', pane: 1 },
      { id: 'bcb-sgs-21519', pane: 1 },
      { id: 'bcb-sgs-1', pane: 2 },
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
