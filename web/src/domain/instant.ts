const PRECISIONS: Intl.DateTimeFormatOptions[] = [{}, { second: '2-digit' }, { second: '2-digit', fractionalSecondDigits: 3 }]
const FORMATS = PRECISIONS.map((precision) => new Intl.DateTimeFormat('en-GB', {
  day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', ...precision, timeZone: 'America/Sao_Paulo',
}))

const write = (format: Intl.DateTimeFormat, iso: string) => `${format.format(new Date(iso))} (Brasília)`

/** A time in Brazil, to the minute. */
export function instant(iso: string): string {
  return write(FORMATS[0]!, iso)
}

/** Two times with as many digits as it takes to tell them apart. */
export function instantsApart(a: string, b: string): [string, string] {
  const pairs = FORMATS.map((format): [string, string] => [write(format, a), write(format, b)])
  return pairs.find(([x, y]) => x !== y) ?? pairs[0]!
}

/** To the second, for a time that has to be recognised. */
export function exactInstant(iso: string): string {
  return write(FORMATS[1]!, iso)
}

/** Today's date in Brazil, YYYY-MM-DD. */
export function todayInBrazil(): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Sao_Paulo' }).format(new Date())
}
