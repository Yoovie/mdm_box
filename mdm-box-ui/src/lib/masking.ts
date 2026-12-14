export const MASK = '***'

/** true, если в дереве остался маркер маскирования — его нельзя отправлять в API. */
export function containsMask(value: unknown): boolean {
  if (value === MASK) return true
  if (Array.isArray(value)) return value.some(containsMask)
  if (value && typeof value === 'object') return Object.values(value as Record<string, unknown>).some(containsMask)
  return false
}

/** Пути скрытых значений для предупреждения при редактировании. */
export function maskedPaths(value: unknown, prefix = ''): string[] {
  if (value === MASK) return [prefix || '(значение)']
  if (Array.isArray(value)) {
    return value.flatMap((item, index) => maskedPaths(item, `${prefix}[${index}]`))
  }
  if (value && typeof value === 'object') {
    return Object.entries(value as Record<string, unknown>).flatMap(([key, item]) =>
      maskedPaths(item, prefix ? `${prefix}.${key}` : key))
  }
  return []
}

/** Убирает маски из снапшота, чтобы они не попали обратно в запись. */
export function stripMaskedValues(value: unknown): unknown {
  if (value === MASK) return undefined
  if (Array.isArray(value)) {
    return value.map(stripMaskedValues).filter(item => item !== undefined)
  }
  if (value && typeof value === 'object') {
    const result: Record<string, unknown> = {}
    for (const [key, item] of Object.entries(value as Record<string, unknown>)) {
      const next = stripMaskedValues(item)
      if (next !== undefined) result[key] = next
    }
    return result
  }
  return value
}
