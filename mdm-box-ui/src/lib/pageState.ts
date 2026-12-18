import { useEffect, useState, type Dispatch, type SetStateAction } from 'react'

/**
 * Состояние UI-страницы, переживающее переход между разделами и перезагрузку вкладки.
 * Значение хранится в sessionStorage (вкладка = сессия) и дублируется в памяти,
 * чтобы несериализуемые значения (например, выбранный File) жили до перезагрузки страницы.
 * Ключи версионированы: при несовместимом изменении формы поднимите STATE_VERSION.
 */
const STATE_VERSION = 'v1'
const PREFIX = `mdm-box-ui:page-state:${STATE_VERSION}:`

const memory = new Map<string, unknown>()

function isPersistable(value: unknown): boolean {
  if (value === null || value === undefined) return true
  const type = typeof value
  if (type === 'string' || type === 'number' || type === 'boolean') return true
  if (type !== 'object') return false
  if (value instanceof File || value instanceof Blob) return false
  if (Array.isArray(value)) return value.every(isPersistable)
  const proto = Object.getPrototypeOf(value)
  if (proto !== Object.prototype && proto !== null) return false
  return Object.values(value as Record<string, unknown>).every(isPersistable)
}

function readSession(key: string): { found: boolean; value?: unknown } {
  if (typeof window === 'undefined') return { found: false }
  try {
    const raw = window.sessionStorage.getItem(PREFIX + key)
    if (raw === null) return { found: false }
    return { found: true, value: JSON.parse(raw) as unknown }
  } catch {
    return { found: false }
  }
}

export function usePageState<T>(key: string, initial: T | (() => T)): [T, Dispatch<SetStateAction<T>>] {
  const fullKey = PREFIX + key
  const [state, setState] = useState<T>(() => {
    if (memory.has(key)) return memory.get(key) as T
    const stored = readSession(key)
    if (stored.found) {
      memory.set(key, stored.value)
      return stored.value as T
    }
    const value = typeof initial === 'function' ? (initial as () => T)() : initial
    memory.set(key, value)
    return value
  })

  useEffect(() => {
    memory.set(key, state)
    if (!isPersistable(state)) {
      try { window.sessionStorage.removeItem(fullKey) } catch { /* хранилище недоступно */ }
      return
    }
    try {
      window.sessionStorage.setItem(fullKey, JSON.stringify(state))
    } catch {
      /* квота или приватный режим — остаётся копия в памяти до перезагрузки */
    }
  }, [fullKey, key, state])

  return [state, setState]
}
