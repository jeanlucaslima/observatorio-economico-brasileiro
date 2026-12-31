import { groupDigits, toNumber } from './decimal'
import type { MissingReason, ReleaseStage, ValueKind } from './types'
import { GAP, KIND, STAGE } from './wording'

interface Version {
  value: string | null
  kind: ValueKind
  stage: ReleaseStage
  missingReason: MissingReason | null
}

function valueOf({ value, missingReason }: Version): string {
  return value === null ? `none (${GAP[missingReason ?? 'NOT_STATED']})` : groupDigits(value)
}

/** Compares a version with the one before it. */
export function whatChanged(before: Version, after: Version): string {
  const sameValue = before.value === null || after.value === null
    ? valueOf(before) === valueOf(after) : toNumber(before.value) === toNumber(after.value)
  const parts = [
    { name: 'value', same: sameValue, from: valueOf(before), to: valueOf(after) },
    { name: 'kind', same: before.kind === after.kind, from: KIND[before.kind], to: KIND[after.kind] },
    { name: 'release stage', same: before.stage === after.stage, from: STAGE[before.stage], to: STAGE[after.stage] },
  ]
  const changed = parts.filter((p) => !p.same).map((p) => `${p.name[0]!.toUpperCase()}${p.name.slice(1)}: ${p.from}, now ${p.to}.`)
  const same = parts.filter((p) => p.same).map((p) => p.name)
  const list = same.length > 1 ? `${same.slice(0, -1).join(', ')} and ${same.at(-1)}` : same[0]
  return [...changed, ...(list ? [`The ${list} ${same.length > 1 ? 'are' : 'is'} the same.`] : [])].join(' ')
}
