import type { MissingReason, ReleaseStage, ValueKind } from '../domain/types'
import type { BASIS, FRESHNESS, ORIGIN } from '../domain/wording'
import { request } from './client'
import type { Evidence } from './series'

export interface Commit {
  commitId: string
  recordedAt: string
  serviceId: string
  parserVersion: string
}

export interface Retrieval {
  id: string
  retrievedAt: string
  requestUrl: string | null
  contentSha256: string
  contentType: string | null
  byteCount: number
  httpStatus: number | null
  retained: boolean
  acquisition: {
    actor: string
    acquiredAt: string | null
    sourcePage: string | null
    originUrl: string | null
    fileName: string | null
    note: string | null
  } | null
}

export interface Pointer {
  locator: string | null
  retrieval: Retrieval | null
}

export interface Finding {
  ruleId: string
  dimension: string
  severity: 'INFO' | 'WARNING' | 'ERROR'
  message: string
  periodStart: string | null
  evidence: Pointer[]
  recordedIn: Commit | null
}

export interface Quarantined {
  periodStart: string | null
  content: string
  reasons: string[]
  recordedIn: Commit | null
}

const RETRIEVAL = `retrieval {
  id retrievedAt requestUrl contentSha256 contentType byteCount httpStatus retained
  acquisition { actor acquiredAt sourcePage originUrl fileName note }
}`
const COMMIT = 'recordedIn { commitId recordedAt serviceId parserVersion }'
const FINDING = `ruleId dimension severity message periodStart evidence { locator ${RETRIEVAL} } ${COMMIT}`

export interface SeriesDetails {
  indicator: {
    code: string
    name: string
    description: string | null
    methodologies: { title: string; summary: string | null; url: string | null }[] | null
    producer: { name: string; url: string | null } | null
  }
  dataset: { code: string; title: string; url: string | null; license: string | null; publisher: { name: string; url: string | null } | null }
  coverage: {
    firstPeriodStart: string | null
    lastPeriodStart: string | null
    lastPeriodEnd: string | null
    lastValuePeriodStart: string | null
    periodCount: number
    missingCount: number
    lastRecordedAt: string | null
    lastCheckedAt: string | null
    freshness: { status: keyof typeof FRESHNESS; reason: string; nextExpectedAt: string | null; assessedAt: string } | null
  } | null
  findings: Finding[] | null
  quarantined: Quarantined[] | null
}

export async function loadSeriesDetails(id: string, signal: AbortSignal): Promise<SeriesDetails | null> {
  const data = await request<{ node: SeriesDetails | null }>(
    `query SeriesDetails($id: ID!) { node(id: $id) { ... on Series {
      indicator { code name description methodologies { title summary url } producer { name url } }
      dataset { code title url license publisher { name url } }
      coverage {
        firstPeriodStart lastPeriodStart lastPeriodEnd lastValuePeriodStart periodCount missingCount
        lastRecordedAt lastCheckedAt freshness { status reason nextExpectedAt assessedAt }
      }
      findings(limit: 50) { ${FINDING} }
      quarantined(limit: 50) { periodStart content reasons ${COMMIT} }
    } } }`, { id }, signal,
  )
  return data.node
}

export interface EvidenceItem extends Pointer {
  claim: string
  date: string | null
  supersededRevisionId: string | null
}

interface NamedInstitution {
  code: string | null
  name: string | null
}

/** What a calculated revision was made from. `used` inputs, `missing` and `notApplicable` add up to `expected`. */
export interface Derivation {
  expected: number
  used: number
  missing: NamedInstitution[]
  notApplicable: NamedInstitution[]
  inputs: { revisionId: string; series: { id: string; title: string | null } | null }[]
}

export interface Revision {
  revisionId: string
  number: number
  origin: keyof typeof ORIGIN | null
  value: string | null
  kind: ValueKind
  missingReason: MissingReason | null
  stage: ReleaseStage
  publishedOn: string | null
  sourceModifiedOn: string | null
  knownFrom: string
  knownFromBasis: string | null
  methodology: { title: string; summary: string | null } | null
  derivation: Derivation | null
  recordedIn: Commit
  evidence: EvidenceItem[]
}

export interface ObservationDetails {
  observation: {
    value: string | null
    kind: ValueKind
    stage: ReleaseStage
    currentBasis: keyof typeof BASIS
    revision: { revisionId: string } | null
    candidates: { revisionId: string }[] | null
    revisions: Revision[]
  } | null
  findings: Finding[] | null
  quarantined: Quarantined[] | null
}

export async function loadObservation(
  id: string, periodStart: string, evidence: Evidence, signal: AbortSignal,
): Promise<ObservationDetails | null> {
  const data = await request<{ node: ObservationDetails | null }>(
    `query ObservationDetails($id: ID!, $periodStart: Date!, $asOf: Date, $recordedBy: DateTime) {
      node(id: $id) { ... on Series {
        observation(periodStart: $periodStart, asOf: $asOf, recordedBy: $recordedBy) {
          value kind stage currentBasis revision { revisionId } candidates { revisionId }
          revisions {
            revisionId number origin value kind missingReason stage publishedOn sourceModifiedOn knownFrom knownFromBasis
            methodology { title summary } ${COMMIT}
            derivation { expected used missing { code name } notApplicable { code name } inputs { revisionId series { id title } } }
            evidence { claim date supersededRevisionId locator ${RETRIEVAL} }
          }
        }
        findings(periodStart: $periodStart) { ${FINDING} }
        quarantined(periodStart: $periodStart) { periodStart content reasons ${COMMIT} }
      } }
    }`, { id, periodStart, ...evidence }, signal,
  )
  return data.node
}
