import { parseWithDecimals } from './json'

/** A request that failed as a whole, or an answer with errors and no usable data. */
export class ApiError extends Error {
  readonly code: string | null
  constructor(message: string, code: string | null = null) {
    super(message)
    this.code = code
  }
}

interface Answer<T> {
  data?: T | null
  errors?: { message: string; extensions?: { code?: string } }[]
}

export async function request<T>(query: string, variables: object, signal?: AbortSignal): Promise<T> {
  let response: Response
  try {
    response = await fetch('/graphql', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ query, variables }),
      signal: signal ?? null,
    })
  } catch (error) {
    if (signal?.aborted) throw error
    throw new ApiError('The Observatório server does not answer. Start it, then try again.')
  }
  const text = await response.text()
  let answer: Answer<T>
  try {
    answer = parseWithDecimals(text) as Answer<T>
  } catch {
    if (response.status === 503) throw new ApiError('The server is busy with other queries. Try again in a moment.')
    throw new ApiError(response.status >= 502
      ? 'The Observatório server does not answer. Start it, then try again.'
      : `The server answered with status ${response.status} and no readable data.`)
  }
  // Partial data would look complete on a chart, so any error fails the request.
  const first = answer.errors?.[0]
  if (first) throw new ApiError(first.message, first.extensions?.code ?? null)
  if (!answer.data) throw new ApiError(`The server answered with status ${response.status} and no data.`)
  return answer.data
}
