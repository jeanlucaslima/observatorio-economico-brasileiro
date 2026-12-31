/** Adds thousands separators to a decimal's text and changes nothing else, so no digit is lost. */
export function groupDigits(text: string): string {
  const match = /^(-?)(\d+)(\.\d+)?$/.exec(text)
  if (!match) return text
  return match[1]! + match[2]!.replace(/\B(?=(\d{3})+$)/g, ',') + (match[3] ?? '')
}

/** For drawing and display calculations only. */
export function toNumber(text: string | null): number | null {
  if (text === null) return null
  const value = Number(text)
  return text.trim() !== '' && Number.isFinite(value) ? value : null
}

/** Too small for six decimals, which would show it as zero. Old price indices reach 1E-9. */
function isTiny(value: number): boolean {
  return value !== 0 && Math.abs(value) < 0.00001
}

function decimalsFor(value: number): number {
  const size = Math.abs(value)
  if (size >= 1000) return 1
  if (size >= 10 || size === 0) return 2
  if (size >= 0.1) return 3
  return 6
}

/** A calculated value, rounded for reading. Recorded values use `groupDigits` instead. */
export function formatComputed(value: number): string {
  if (isTiny(value)) return value.toExponential(3)
  return value.toLocaleString('en-US', { maximumFractionDigits: decimalsFor(value) })
}

/** A recorded value cut to a readable length. The full digits must be one step away wherever this is used. */
export function shorten(text: string): string {
  const value = toNumber(text)
  const decimals = /\.(\d+)/.exec(text)?.[1]?.length ?? 0
  const digits = text.replace(/E.*$/i, '').replace(/^-?[0.]*/, '').replace('.', '').length
  return value === null || decimals <= 2 || (digits <= 7 && !isTiny(value)) ? groupDigits(text) : formatComputed(value)
}

/** Short labels for a price axis. */
export function formatAxis(value: number): string {
  if (isTiny(value)) return value.toExponential(2)
  if (Math.abs(value) >= 1e6) {
    return value.toLocaleString('en-US', { notation: 'compact', minimumFractionDigits: 1, maximumFractionDigits: 2 })
  }
  const size = Math.abs(value)
  const digits = size >= 1000 ? 1 : size >= 100 ? 2 : size >= 10 ? 3 : size >= 1 ? 4 : 6
  return value.toLocaleString('en-US', { maximumFractionDigits: digits })
}
