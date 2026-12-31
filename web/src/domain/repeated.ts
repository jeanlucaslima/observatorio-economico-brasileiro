/** Every run that meets the same problem logs it again. Keeps the first of each, which is the newest, and counts. */
export function groupRepeated<T>(items: readonly T[], identity: (item: T) => unknown): { item: T; count: number }[] {
  const groups = new Map<string, { item: T; count: number }>()
  for (const item of items) {
    const key = JSON.stringify(identity(item))
    const group = groups.get(key)
    if (group) group.count++
    else groups.set(key, { item, count: 1 })
  }
  return [...groups.values()]
}
