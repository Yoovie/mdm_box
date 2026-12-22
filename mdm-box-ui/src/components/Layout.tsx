import { ClipboardCheck, Database, Download, FilePlus2, Files, Inbox, Radio, Shapes, Upload } from 'lucide-react'
import { NavLink, Outlet } from 'react-router-dom'
import { cn } from '@/lib/utils'

const navigation = [
  { to: '/metamodel', label: 'Метамодель', icon: Database },
  { to: '/records', label: 'Записи', icon: Files },
  { to: '/requests', label: 'Запросы', icon: FilePlus2 },
  { to: '/import', label: 'Импорт', icon: Upload },
  { to: '/export', label: 'Экспорт', icon: Download },
  { to: '/outbox', label: 'События', icon: Radio },
  { to: '/checks', label: 'Проверки', icon: ClipboardCheck },
  { to: '/steward', label: 'Стюард', icon: Inbox },
  { to: '/types', label: 'Типы данных', icon: Shapes },
]

export function Layout() {
  return <div className="flex min-h-screen">
    <aside className="fixed inset-y-0 left-0 flex w-56 flex-col border-r bg-slate-950 text-slate-300">
      <div className="border-b border-slate-800 px-5 py-5">
        <div className="font-mono text-sm font-bold tracking-[0.18em] text-white">MDM BOX</div>
        <div className="mt-1 text-[11px] uppercase tracking-wider text-slate-500">Operations console</div>
      </div>
      <nav className="flex-1 space-y-1 p-3" aria-label="Основная навигация">
        {navigation.map(({ to, label, icon: Icon }) => <NavLink key={to} to={to} className={({ isActive }) => cn(
          'flex h-10 items-center gap-3 rounded-md px-3 text-sm transition-colors',
          isActive ? 'bg-slate-800 font-medium text-white' : 'hover:bg-slate-900 hover:text-white',
        )}><Icon className="h-4 w-4" />{label}</NavLink>)}
      </nav>
      <div className="border-t border-slate-800 p-4 font-mono text-[10px] text-slate-500">API · localhost:8080</div>
    </aside>
    <main className="ml-56 min-w-0 flex-1"><Outlet /></main>
  </div>
}

export function PageHeader({ title, description, actions }: { title: string; description: string; actions?: React.ReactNode }) {
  return <header className="flex min-h-[72px] items-center justify-between border-b bg-white px-6 py-4">
    <div><h1 className="text-xl font-semibold tracking-tight text-slate-950">{title}</h1><p className="mt-1 text-xs text-muted-foreground">{description}</p></div>
    {actions && <div className="flex items-center gap-2">{actions}</div>}
  </header>
}
