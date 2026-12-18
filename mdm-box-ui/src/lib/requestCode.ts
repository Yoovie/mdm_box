/**
 * Человекочитаемый код запроса интерфейса: REQ-YYYYMMDD-HHmmss-XXXXXX.
 * Используется как request_id (ключ идемпотентности/трассировки),
 * но не является бизнес-идентификатором записи.
 */
function pad(value: number): string {
  return String(value).padStart(2, '0')
}

function randomSuffix(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID().replace(/-/g, '').slice(0, 6).toUpperCase()
  }
  return Math.random().toString(36).slice(2, 8).toUpperCase().padEnd(6, '0')
}

export function newRequestCode(): string {
  const now = new Date()
  const date = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}`
  const time = `${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`
  return `REQ-${date}-${time}-${randomSuffix()}`
}
