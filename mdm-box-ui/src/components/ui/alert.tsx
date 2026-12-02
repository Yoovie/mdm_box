import type { HTMLAttributes } from 'react'
import { AlertCircle, CheckCircle2, Loader2 } from 'lucide-react'
import { cn } from '@/lib/utils'

export function ErrorAlert({ children, className, ...props }: HTMLAttributes<HTMLDivElement>) {
  return <div role="alert" className={cn('flex gap-2 rounded-md border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800', className)} {...props}><AlertCircle className="mt-0.5 h-4 w-4 shrink-0" /> <div className="min-w-0 whitespace-pre-wrap break-words">{children}</div></div>
}
export function SuccessAlert({ children, className, ...props }: HTMLAttributes<HTMLDivElement>) {
  return <div role="status" className={cn('flex gap-2 rounded-md border border-emerald-200 bg-emerald-50 px-3 py-2 text-sm text-emerald-800', className)} {...props}><CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0" />{children}</div>
}
export function Loading({ label = 'Загрузка…' }: { label?: string }) {
  return <div className="flex items-center gap-2 py-8 text-sm text-muted-foreground"><Loader2 className="h-4 w-4 animate-spin" />{label}</div>
}
export function Empty({ children }: { children: React.ReactNode }) {
  return <div className="rounded-md border border-dashed px-4 py-8 text-center text-sm text-muted-foreground">{children}</div>
}
