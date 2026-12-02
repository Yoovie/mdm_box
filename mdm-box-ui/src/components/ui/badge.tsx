import type { HTMLAttributes } from 'react'
import { cn } from '@/lib/utils'

type BadgeProps = HTMLAttributes<HTMLSpanElement> & { variant?: 'default' | 'secondary' | 'success' | 'warning' | 'destructive' | 'outline' }
export function Badge({ className, variant = 'default', ...props }: BadgeProps) {
  const styles = {
    default: 'border-slate-700 bg-slate-700 text-white',
    secondary: 'border-slate-200 bg-slate-100 text-slate-700',
    success: 'border-emerald-200 bg-emerald-50 text-emerald-800',
    warning: 'border-amber-200 bg-amber-50 text-amber-800',
    destructive: 'border-red-200 bg-red-50 text-red-800',
    outline: 'border-slate-300 bg-white text-slate-700',
  }
  return <span className={cn('inline-flex items-center rounded border px-2 py-0.5 text-[11px] font-semibold leading-4', styles[variant], className)} {...props} />
}
