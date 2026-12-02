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
  return new Intl.DateTimeFormat('ru-RU', {
    dateStyle: 'short', timeStyle: 'medium', timeZone: 'UTC',
  }).format(date) + ' UTC'
}

export function dateValue(value: string) {
  const normalized = value.replace(' ', 'T').replace(/([+-]\d{2})$/, '$1:00')
  return new Date(normalized)
}
