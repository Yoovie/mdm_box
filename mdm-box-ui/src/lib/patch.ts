type JsonObject = Record<string, unknown>

function isObject(value: unknown): value is JsonObject {
  return Boolean(value) && typeof value === 'object' && !Array.isArray(value)
}

function hasKey(value: JsonObject, key: string): boolean {
  return Object.prototype.hasOwnProperty.call(value, key)
}

function deepEqual(left: unknown, right: unknown): boolean {
  if (left === right) return true
  if (Array.isArray(left) && Array.isArray(right)) {
    return left.length === right.length && left.every((item, index) => deepEqual(item, right[index]))
  }
  if (isObject(left) && isObject(right)) {
    const leftKeys = Object.keys(left)
    const rightKeys = Object.keys(right)
    return leftKeys.length === rightKeys.length
      && leftKeys.every(key => hasKey(right, key) && deepEqual(left[key], right[key]))
  }
  return false
}

/**
 * Строит патч для PATCH-обновления:
 * - отсутствующее в newValue поле -> null (удалить);
 * - отсутствующее в baseline и появившееся поле -> новое значение;
 * - вложенные объекты (composed) сливаются рекурсивно;
 * - массивы сравниваются и заменяются целиком.
 */
export function buildPatch(baseline: JsonObject, newValue: JsonObject): JsonObject {
  const patch: JsonObject = {}
  const keys = new Set([...Object.keys(baseline), ...Object.keys(newValue)])
  for (const key of keys) {
    const inBaseline = hasKey(baseline, key)
    const inNew = hasKey(newValue, key)
    if (!inNew) {
      if (inBaseline) patch[key] = null
      continue
    }
    const next = newValue[key]
    if (!inBaseline) {
      patch[key] = next
      continue
    }
    const before = baseline[key]
    if (isObject(before) && isObject(next)) {
      const nested = buildPatch(before, next)
      if (Object.keys(nested).length) patch[key] = nested
    } else if (!deepEqual(before, next)) {
      patch[key] = next
    }
  }
  return patch
}
