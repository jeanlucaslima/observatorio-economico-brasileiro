import { useEffect, type ReactNode } from 'react'
import { loadObservation, loadSeriesDetails, type Commit, type Derivation, type EvidenceItem, type Finding, type Pointer, type Quarantined, type Revision } from '../api/inspect'
import type { Evidence } from '../api/series'
import { useQuery } from '../app/useQuery'
import type { SeriesView } from '../app/view'
import { dayLabel, indexContaining, periodLabel, toDay, toIso, type Day } from '../domain/calendar'
import { groupDigits } from '../domain/decimal'
import { absences } from '../domain/gaps'
import { instant } from '../domain/instant'
import { groupRepeated } from '../domain/repeated'
import { whatChanged } from '../domain/revisions'
import { noValueText, readAt, valueText } from '../domain/readout'
import type { SeriesInfo } from '../domain/types'
import { originalUnit } from '../domain/units'
import { internalId } from '../domain/workspace'
import { BASIS, DERIVED, FREQUENCY, FRESHNESS, GAP, KIND, KIND_MEANING, knownFromText, ORIGIN, STAGE, TRANSFORMATION } from '../domain/wording'
import { Swatch } from './ChartArea'
import { dimensionName } from './SearchPanel'

const CLAIMS: Record<string, string> = {
  OBSERVATION_VALUE: 'The source served this value when we retrieved it',
  DERIVED_VALUE: 'We calculated this. The file is our own snapshot of the inputs, from which it can be repeated',
  PAST_EDITION_VALUE: 'The file states this as the value of a past edition',
  PUBLICATION_TIMING: 'The source published something for this period on that date',
  VERSION_AVAILABILITY: 'This exact version was public on that date',
  MODIFICATION_TIMING: 'The source says it last modified this period on that date',
  SUPERSEDES: 'The source says this version replaced another',
  METHODOLOGY: 'Produced with a stated methodology',
  POLICY_DECISION: 'Set by a decision of an authority',
}

interface Props {
  views: readonly SeriesView[]
  view: SeriesView
  day: Day | null
  evidence: Evidence
  onSelect(id: string, day: Day | null): void
  onClose(): void
  onFreshness(id: string, status: Freshness): void
}

export type Freshness = keyof typeof FRESHNESS

export function Inspector({ views, view, day, evidence, onSelect, onClose, onFreshness }: Props) {
  const { info } = view.history
  return (
    <aside className="inspector" aria-label="Inspector">
      <header>
        <select aria-label="Series to inspect" value={info.id} onChange={(e) => onSelect(e.target.value, day)}>
          {views.map((v) => <option key={v.entry.id} value={v.entry.id}>{v.history.info.title}</option>)}
        </select>
        <button type="button" onClick={onClose} aria-label="Close the inspector">×</button>
      </header>
      <div className="tabs" role="group" aria-label="What to inspect">
        <button type="button" aria-pressed={day !== null} onClick={() => onSelect(info.id, day ?? view.path.drawn.at(-1)?.start ?? null)}>Value</button>
        <button type="button" aria-pressed={day === null} onClick={() => onSelect(info.id, null)}>Series</button>
      </div>
      <div className="inspector-body" key={`${info.id} ${day}`}>
        {day === null ? <SeriesFacts view={view} evidence={evidence} onFreshness={onFreshness} /> : <ValueFacts view={view} day={day} evidence={evidence} onSelect={onSelect} />}
      </div>
    </aside>
  )
}

function ValueFacts({ view, day, evidence, onSelect }: { view: SeriesView; day: Day; evidence: Evidence; onSelect: Props['onSelect'] }) {
  const { info, points } = view.history
  const i = indexContaining(points, day)
  const point = points[i]
  const step = (by: number) => onSelect(info.id, points[i + by]!.start)
  if (!point) {
    const r = readAt(view.transformed, view.path.gaps, info.frequency, day)
    return (
      <>
        <h2>{dayLabel(day)}</h2>
        <p>{r.detail}. We hold no record covering this day, so there is no provenance to show. Pick another date on the chart or in the table.</p>
      </>
    )
  }
  const shown = view.transformed.points.find((p) => p.start === point.start)
  const calculated = view.transformed.calculation
  const nothing = view.transformed.outside && !shown ? 'no value, because the period is outside the chosen interval' : 'no value'
  return (
    <>
      <div className="period-nav">
        <button type="button" disabled={i === 0} onClick={() => step(-1)} aria-label="Earlier period">‹</button>
        <h2>{periodLabel(point)}</h2>
        <button type="button" disabled={i === points.length - 1} onClick={() => step(1)} aria-label="Later period">›</button>
      </div>
      <p className="big">
        {point.text === null ? <em>No value</em> : <><b>{groupDigits(point.text)}</b> {info.unit.symbol}</>}
      </p>
      <p><Swatch view={view} />{info.title}</p>
      {point.text === null && <p>{point.missingReason ? GAP[point.missingReason] : GAP.AMBIGUOUS}.</p>}
      {calculated && (
        <div className="derived">
          <p>The chart shows <b>{(shown && valueText(shown)) ?? nothing}</b> {shown?.value != null && view.transformed.unit.symbol}, calculated from the recorded values: {calculated.formula}.{calculated.reference && ` Reference: ${calculated.reference}.`}</p>
          {shown?.value === null && <p>{noValueText(shown)}.</p>}
        </div>
      )}
      <Facts rows={[
        ['Period', `${toIso(point.start)} to ${toIso(point.end)}, ${FREQUENCY[info.frequency].toLowerCase()}`],
        ['Kind', <>{KIND[point.kind]}. {KIND_MEANING[point.kind]}</>],
        ['Release stage', { UNSPECIFIED: 'Not stated by the source', PROVISIONAL: 'Provisional: the source expects to revise it', FINAL: 'Final: the source does not expect to revise it' }[point.stage]],
        ['Unit', originalUnit(info).label],
        info.origin === 'DERIVED' ? ['Origin', `${DERIVED}. No publisher states it`] : ['Publisher', info.dataset.publisher ?? 'Unknown'],
        ['Dataset', info.dataset.title],
      ]} />
      <Provenance key={toIso(point.start)} info={info} start={toIso(point.start)} evidence={evidence} />
    </>
  )
}

function Provenance({ info, start, evidence }: { info: SeriesInfo; start: string; evidence: Evidence }) {
  const query = useQuery(`observation ${info.id} ${start} ${evidence.asOf} ${evidence.recordedBy}`,
    (signal) => loadObservation(info.id, start, evidence, signal))
  if (query.status === 'loading') return <p className="empty" role="status">Loading the evidence</p>
  if (query.status === 'error') return <Failed message={query.message} retry={query.retry} />
  const o = query.data?.observation
  if (!o) return <p className="empty">Nothing was known about this period under the chosen dates.</p>
  const revisions = [...o.revisions].reverse()
  return (
    <>
      <h3>{revisions.length === 1 ? 'One recorded version' : `${revisions.length} recorded versions, latest first`}</h3>
      <p className="hint">{BASIS[o.currentBasis]}</p>
      {revisions.map((r, i) => (
        <RevisionFacts key={r.revisionId} revision={r} before={revisions[i + 1] ?? null} symbol={info.unit.symbol} current={r.revisionId === o.revision?.revisionId}
          candidate={!o.revision && !!o.candidates?.some((c) => c.revisionId === r.revisionId)} />
      ))}
      <Findings title={`Quality findings for this period${whenPinned(evidence)}`} findings={query.data?.findings ?? []} none="No finding names this period." />
      <Refused records={query.data?.quarantined ?? []} evidence={evidence} />
    </>
  )
}

function RevisionFacts({ revision: r, before, symbol, current, candidate }: { revision: Revision; before: Revision | null; symbol: string; current: boolean; candidate: boolean }) {
  return (
    <section className="revision">
      <h4>
        Version {r.number}: {r.value === null ? 'no value' : `${groupDigits(r.value)} ${symbol}`}
        {current && <span className="tag">Current</span>}
        {candidate && <span className="tag">May be current</span>}
      </h4>
      {r.origin && <p>{ORIGIN[r.origin]}</p>}
      {before && <p><b>Compared with version {before.number}.</b> {whatChanged(before, r)}</p>}
      <Facts rows={[
        ['Value', r.value === null ? GAP[r.missingReason ?? (r.kind === 'AMBIGUOUS' ? 'AMBIGUOUS' : 'NOT_STATED')] : `${groupDigits(r.value)} ${symbol}`],
        ['Kind', KIND[r.kind]],
        ['Release stage', STAGE[r.stage]],
        ['Availability', knownFromText(r.knownFrom, r.knownFromBasis)],
        r.publishedOn && ['Source published', `Something for this period on ${r.publishedOn}, possibly an earlier version`],
        r.sourceModifiedOn && ['Source modified', r.sourceModifiedOn],
        r.methodology && ['Methodology', <>{r.methodology.title}{r.methodology.summary && <>. {r.methodology.summary}</>}</>],
        ['Recorded by us', <CommitText commit={r.recordedIn} />],
        ['Version ID', <code>{r.revisionId}</code>],
      ]} />
      {r.derivation && <DerivationFacts derivation={r.derivation} />}
      <details open={current}>
        <summary>{r.evidence.length === 1 ? '1 piece of evidence' : `${r.evidence.length} pieces of evidence`}</summary>
        {r.evidence.map((e, i) => <EvidenceFacts key={i} evidence={e} />)}
      </details>
    </section>
  )
}

/** How complete the inputs were, said before anything else, since a sum that lacks a part looks like any other. */
function DerivationFacts({ derivation: d }: { derivation: Derivation }) {
  const names = (list: Derivation['missing']) => list.map((i) => i.name ?? i.code ?? 'Unknown').join('; ')
  return (
    <div className="derived">
      <p><b>{DERIVED}</b> from {d.used.toLocaleString('en-US')} of {count(d.expected, 'input')}.</p>
      {d.missing.length > 0 && <p><b>No total, because {d.missing.length === 1 ? '1 input is' : `${d.missing.length} inputs are`} missing:</b> <span lang="pt-BR">{names(d.missing)}</span>.</p>}
      {d.notApplicable.length > 0 && <p><b>Partial: the method leaves out</b> <span lang="pt-BR">{names(d.notApplicable)}</span>.</p>}
      <details>
        <summary>{count(d.inputs.length, 'input version')} used</summary>
        <ul>{d.inputs.map((i) => <li key={i.revisionId}><span lang="pt-BR">{i.series?.title ?? 'Unknown series'}</span> <code>{i.revisionId}</code></li>)}</ul>
      </details>
    </div>
  )
}

function count(n: number, noun: string, plural = 's'): string {
  return `${n.toLocaleString('en-US')} ${noun}${n === 1 ? '' : plural}`
}

function CommitText({ commit }: { commit: Commit }) {
  return <>{instant(commit.recordedAt)}, by {commit.serviceId}, parser version {commit.parserVersion}</>
}

function EvidenceFacts({ evidence }: { evidence: EvidenceItem }) {
  return (
    <div className="evidence">
      <p>{CLAIMS[evidence.claim] ?? evidence.claim}{evidence.date && ` (${evidence.date})`}</p>
      <Artifact pointer={evidence} />
      {evidence.supersededRevisionId && <Facts rows={[['Replaced', <code>{evidence.supersededRevisionId}</code>]]} />}
    </div>
  )
}

function Artifact({ pointer: { locator, retrieval: r } }: { pointer: Pointer }) {
  return (
    <Facts rows={[
      ['Place in the file', locator ? <code>{locator}</code> : 'Not stated'],
      r && ['Requested from', <Url url={r.requestUrl} />],
      r && ['Retrieved by us', instant(r.retrievedAt)],
      r && ['SHA-256', <code>{r.contentSha256}</code>],
      r && ['File', `${Number(r.byteCount).toLocaleString('en-US')} bytes${r.contentType ? `, ${r.contentType}` : ''}${r.retained ? ', kept' : '. Not kept, so this evidence cannot be checked again'}`],
      r?.acquisition && ['Acquired', <>
        By {r.acquisition.actor === 'engine' ? 'our own fetcher' : r.acquisition.actor}{r.acquisition.acquiredAt && ` on ${instant(r.acquisition.acquiredAt)}`}
        {r.acquisition.fileName && `, as ${r.acquisition.fileName}`}
        {r.acquisition.originUrl && <>, from <Url url={r.acquisition.originUrl} /></>}
        {r.acquisition.sourcePage && <>, found on <Url url={r.acquisition.sourcePage} /></>}
        {r.acquisition.note && <>. {r.acquisition.note}</>}
      </>],
    ]} />
  )
}

/** Coverage, findings and refused records take no dates, so under chosen dates their headings say so. */
function whenPinned({ asOf, recordedBy }: Evidence): string {
  return asOf || recordedBy ? ', as known today and not under the chosen dates' : ''
}

function SeriesFacts({ view, evidence, onFreshness }: { view: SeriesView; evidence: Evidence; onFreshness: Props['onFreshness'] }) {
  const { info, points, pages } = view.history
  const query = useQuery(`series ${info.id}`, (signal) => loadSeriesDetails(info.id, signal))
  const details = query.data
  const c = details?.coverage
  const status = c?.freshness?.status
  useEffect(() => { if (status) onFreshness(info.id, status) }, [info.id, status])
  const absent = absences(points, info.frequency)
  const day = (iso: string | null | undefined) => (iso ? dayLabel(toDay(iso)) : 'None')
  return (
    <>
      <h2>{info.title}</h2>
      {details?.indicator.description && <p lang={/[ãõçáéíóúâêô]/i.test(details.indicator.description) ? 'pt-BR' : undefined}>{details.indicator.description}</p>}
      <Facts rows={[
        info.origin === 'DERIVED' && ['Origin', `${DERIVED}. No publisher states it`],
        ['Indicator', info.indicator.name],
        ['Producer', info.indicator.producer ?? 'Unknown'],
        ['Publisher', info.dataset.publisher ?? 'Unknown'],
        ['Dataset', details?.dataset.url ? <><Url url={details.dataset.url} text={info.dataset.title} /></> : info.dataset.title],
        details?.dataset.license && ['Licence', details.dataset.license],
        ['Frequency', FREQUENCY[info.frequency]],
        ['Unit', `${info.unit.name} (${info.unit.symbol})`],
        ['Transformation', TRANSFORMATION[info.transformation]],
        ...info.dimensions.map((d): Row => [dimensionName(d.dimension), <span title={`${d.scheme}: ${d.code}`}>{d.label}</span>]),
        ['Source code', <code>{info.externalCode}</code>],
        ['Our ID', <code>{internalId(info.id)}</code>],
      ]} />
      <h3>History shown</h3>
      <p>{points.length.toLocaleString('en-US')} periods loaded{pages > 1 && ` in ${pages} requests`}, the complete history {evidence.asOf || evidence.recordedBy ? 'under the chosen dates' : 'as known today'}.</p>
      {absent.length > 0 && (
        <>
          <p>
            <b>No record {absent.every((a) => a.periods !== null)
              ? `for ${count(absent.reduce((sum, a) => sum + a.periods!, 0), 'period')}`
              : `during ${count(absent.length, 'stretch', 'es')}`}</b>{' '}
            within this history. The source did not report {absent.every((a) => a.periods !== null) ? 'them' : 'these times'} as missing either; we hold nothing.
          </p>
          <ul>{absent.slice(0, 12).map((a) => <li key={a.start}>{dayLabel(a.start)} to {dayLabel(a.end)}{a.periods !== null && `, ${count(a.periods, 'period')}`}</li>)}</ul>
          {absent.length > 12 && <p>And {count(absent.length - 12, 'more stretch', 'es')}.</p>}
        </>
      )}
      <h3>Coverage{whenPinned(evidence)}</h3>
      {query.status === 'loading' && <p className="empty" role="status">Loading coverage and findings</p>}
      {query.status === 'error' && <Failed message={query.message} retry={query.retry} />}
      {c && (
        <Facts rows={[
          ['First period', day(c.firstPeriodStart)],
          ['Last period', c.lastPeriodStart && c.lastPeriodEnd ? periodLabel({ start: toDay(c.lastPeriodStart), end: toDay(c.lastPeriodEnd) }) : 'None'],
          c.lastValuePeriodStart !== c.lastPeriodStart && ['Last with a value', `Starts ${day(c.lastValuePeriodStart)}`],
          ['Periods held', `${c.periodCount.toLocaleString('en-US')}, of which ${c.missingCount.toLocaleString('en-US')} without a value`],
          ['Last recorded', c.lastRecordedAt ? instant(c.lastRecordedAt) : 'Never'],
          ['Last checked', c.lastCheckedAt ? `${instant(c.lastCheckedAt)}, against the source` : 'Never compared with the source'],
          ['Freshness', c.freshness ? <><b>{FRESHNESS[c.freshness.status]}</b>. {c.freshness.reason}</> : 'Unknown'],
          c.freshness?.nextExpectedAt && ['Next release', `May appear ${instant(c.freshness.nextExpectedAt)}`],
        ]} />
      )}
      {details?.indicator.methodologies?.map((m) => (
        <section key={m.title}>
          <h3>Methodology</h3>
          <p><Url url={m.url} text={m.title} /></p>
          {m.summary && <p>{m.summary}</p>}
        </section>
      ))}
      {details && <Findings title={`Quality findings${whenPinned(evidence)}`} findings={details.findings ?? []} none="Validation noticed nothing about this series." />}
      {details && <Refused records={details.quarantined ?? []} evidence={evidence} />}
    </>
  )
}

const SEVERITY = {
  INFO: 'Note', WARNING: 'Warning: the data was published with this finding attached',
  ERROR: 'Error: the data was kept from being published',
} as const

function Findings({ title, findings, none }: { title: string; findings: Finding[]; none: string }) {
  const groups = groupRepeated(findings, (f) => [f.ruleId, f.severity, f.message, f.periodStart])
  return (
    <>
      <h3>{title}{groups.length > 0 && ` (${groups.length}${findings.length === 50 ? ', from the latest 50 entries' : ''})`}</h3>
      {groups.length === 0 && <p className="empty">{none}</p>}
      {groups.map(({ item: f, count }, i) => (
        <details key={i} className={`finding ${f.severity.toLowerCase()}`}>
          <summary>{f.message}{f.periodStart && ` (${f.periodStart})`}</summary>
          <p>{SEVERITY[f.severity]}.{count > 1 && ` Noted ${count} times, by successive runs.`}</p>
          <Facts rows={[['Rule', <code>{f.ruleId}</code>], ['Aspect', f.dimension.toLowerCase().replaceAll('_', ' ')], f.recordedIn && ['Last noted', <CommitText commit={f.recordedIn} />]]} />
          {f.evidence.map((e, j) => <Artifact key={j} pointer={e} />)}
        </details>
      ))}
    </>
  )
}

function Refused({ records, evidence }: { records: Quarantined[]; evidence: Evidence }) {
  if (!records.length) return null
  const groups = groupRepeated(records, (r) => [r.periodStart, r.reasons, r.content])
  return (
    <>
      <h3>Records we refused{whenPinned(evidence)} ({groups.length}{records.length === 50 ? ', from the latest 50 entries' : ''})</h3>
      <p className="hint">Retrieved but never published. A later fetch may have accepted the same period.</p>
      {groups.map(({ item: q, count }, i) => (
        <details key={i} className="finding">
          <summary>{q.reasons.join('; ')}{q.periodStart && ` (${q.periodStart})`}</summary>
          <pre>{q.content}</pre>
          {count > 1 && <p>Refused {count} times, by successive runs.</p>}
        </details>
      ))}
    </>
  )
}

type Row = [string, ReactNode]

function Facts({ rows }: { rows: (Row | null | undefined | false | '' | 0)[] }) {
  return (
    <dl>
      {rows.filter((r): r is Row => Array.isArray(r)).map(([name, value]) => (
        <div key={name}><dt>{name}</dt><dd>{value}</dd></div>
      ))}
    </dl>
  )
}

/** Links only to web addresses: files acquired by hand have `file:` addresses, and data must not add others. */
function Url({ url, text }: { url: string | null; text?: string }) {
  if (!url) return <>{text ?? 'Not recorded'}</>
  if (!/^https?:\/\//.test(url)) return <code>{text ?? url}</code>
  return <a href={url} target="_blank" rel="noreferrer noopener">{text ?? url}</a>
}

export function Failed({ message, retry }: { message: string; retry(): void }) {
  return <div className="problem" role="alert"><p>{message}</p><button type="button" onClick={retry}>Try again</button></div>
}
