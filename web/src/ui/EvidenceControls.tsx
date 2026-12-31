import { useState } from 'react'
import type { RecordingSpan } from '../api/catalog'
import type { Evidence } from '../api/series'
import { parseDay } from '../domain/calendar'
import { isInstant } from '../domain/workspace'
import { exactInstant, instantsApart } from '../domain/instant'
import { Popover } from './Popover'

const BRAZIL_DATE = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Sao_Paulo' })

export function firstVintage(span: RecordingSpan | null): string | null {
  return span?.first ? BRAZIL_DATE.format(new Date(span.first)) : null
}

/** Why a time before our first record shows nothing, or null if the chosen times are not that early. */
export function tooEarly({ asOf, recordedBy }: Evidence, span: RecordingSpan | null): string | null {
  const first = firstVintage(span)
  if (!first || !span?.first) return null
  if (recordedBy && Date.parse(recordedBy) < Date.parse(span.first)) {
    const [asked, earliest] = instantsApart(recordedBy, span.first)
    return `Nothing had been recorded by ${asked}. Our first record is from ${earliest}.`
  }
  if (asOf && asOf < first) {
    return `You asked what was public on ${asOf}. We first retrieved data on ${first}, and only a source's own proof of an earlier publication could show an older version. Most figures were surely public before, but we cannot show which version.`
  }
  return null
}

export function EvidenceControls({ evidence, span, onChange }: { evidence: Evidence; span: RecordingSpan | null; onChange(e: Evidence): void }) {
  const { asOf, recordedBy } = evidence
  const label = asOf || recordedBy
    ? `Known ${[asOf && `as of ${asOf}`, recordedBy && `as recorded by ${exactInstant(recordedBy)}`].filter(Boolean).join(', ')}`
    : 'Latest knowledge'
  return (
    <Popover label={label} className={asOf || recordedBy ? 'active' : ''}>
      {(close) => <Form evidence={evidence} span={span} onChange={(e) => { onChange(e); close() }} />}
    </Popover>
  )
}

function Form({ evidence, span, onChange }: { evidence: Evidence; span: RecordingSpan | null; onChange(e: Evidence): void }) {
  const [asOf, setAsOf] = useState(evidence.asOf ?? '')
  const [recordedBy, setRecordedBy] = useState(evidence.recordedBy ?? '')
  const first = firstVintage(span)
  const badDate = asOf !== '' && parseDay(asOf) === null
  const badInstant = recordedBy !== '' && !isInstant(recordedBy)
  return (
    <form className="evidence-form" onSubmit={(e) => { e.preventDefault(); if (!badDate && !badInstant) onChange({ asOf: asOf || null, recordedBy: recordedBy || null }) }}>
      <h2>Which knowledge to show</h2>
      <label>
        <span>Public as of</span>
        <input type="date" value={asOf} onChange={(e) => setAsOf(e.target.value)} />
        <small>Versions we can show were public at the end of that day in Brazil.</small>
      </label>
      <label>
        <span>Recorded by us until</span>
        <input type="text" value={recordedBy} placeholder={span?.last ?? '2026-12-30T10:00:00Z'} aria-invalid={badInstant} onChange={(e) => setRecordedBy(e.target.value.trim())} />
        <small>{badInstant ? 'Write a full time with its zone, such as 2026-12-30T10:00:00Z.' : 'Repeats an earlier answer exactly, whatever we recorded since.'}</small>
      </label>
      {span?.first && span.last && (
        <p>
          Our records run from {instantsApart(span.first, span.last).join(' to ')}. Dates of retrieval are not dates of
          publication: earlier vintages, before {first}, are not available.
        </p>
      )}
      <div className="actions">
        <button type="submit" className="primary" disabled={badDate || badInstant}>Show</button>
        <button type="button" onClick={() => onChange({ asOf: null, recordedBy: null })}>Back to the latest</button>
      </div>
    </form>
  )
}
