type Reviver = (this: unknown, key: string, value: unknown, context?: { source?: string }) => unknown

/**
 * Observation values are JSON numbers with more digits than a double may hold. Numbers in lists and under
 * `value` come back as the text the server wrote; browsers without source access give the rounded number.
 */
const keepDecimals: Reviver = function (key, value, context) {
  if (typeof value !== 'number') return value
  return key === 'value' || Array.isArray(this) ? context?.source ?? String(value) : value
}

export function parseWithDecimals(text: string): unknown {
  return JSON.parse(text, keepDecimals as Parameters<typeof JSON.parse>[1])
}
