import { clsx, type ClassValue } from 'clsx'
import { twMerge } from 'tailwind-merge'

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs))
}

export function formatDate(value: string | null | undefined) {
  if (!value) return '—'
  if (value.startsWith('infinity')) return '∞'
  const normalized = value.replace(' ', 'T').replace(/([+-]\d{2})$/, '$1:00')
  const date = new Date(normalized)
  if (Number.isNaN(date.getTime())) return value
  const parts = new Intl.DateTimeFormat('ru-RU', {
    day: '2-digit', month: '2-digit', year: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit',
    hour12: false, timeZone: 'Europe/Moscow',
  }).formatToParts(date)
  const values = Object.fromEntries(parts.map(part => [part.type, part.value]))
  return `${values.day}/${values.month}/${values.year}, ${values.hour}:${values.minute}:${values.second}`
}

export function dateValue(value: string) {
  const normalized = value.replace(' ', 'T').replace(/([+-]\d{2})$/, '$1:00')
  return new Date(normalized)
}
