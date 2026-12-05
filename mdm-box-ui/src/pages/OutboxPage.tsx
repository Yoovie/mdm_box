import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { RefreshCw } from 'lucide-react'
import { api } from '@/lib/api'
import { formatDate } from '@/lib/utils'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Label, Select } from '@/components/ui/input'
import { Panel, PanelContent } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Badge } from '@/components/ui/badge'
import { Empty, ErrorAlert, Loading } from '@/components/ui/alert'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

export function OutboxPage() {
  const [entity, setEntity] = useState('')
  const [limit, setLimit] = useState(100)
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const events = useQuery({ queryKey: ['outbox', entity, limit], queryFn: () => api.outbox(entity, limit) })
  return <><PageHeader title="Outbox" description="Транзакционная лента событий · occurred_at DESC" actions={<Button variant="outline" onClick={() => void events.refetch()} disabled={events.isFetching}><RefreshCw className={`h-4 w-4 ${events.isFetching ? 'animate-spin' : ''}`} />Обновить</Button>} />
    <div className="space-y-4 p-6">
      <Panel><PanelContent className="flex items-end gap-3 py-3"><div className="w-72"><Label htmlFor="outbox-entity">Сущность</Label><Select id="outbox-entity" value={entity} onChange={e => setEntity(e.target.value)}><option value="">Все сущности</option>{entities.data?.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div><div className="w-36"><Label htmlFor="outbox-limit">Лимит</Label><Select id="outbox-limit" value={limit} onChange={e => setLimit(Number(e.target.value))}><option value={50}>50</option><option value={100}>100</option><option value={200}>200</option></Select></div></PanelContent></Panel>
      {events.isLoading ? <Loading label="Загрузка событий…" /> : events.error ? <ErrorAlert>{errorText(events.error)}</ErrorAlert> : !events.data?.length ? <Empty>Событий по выбранному фильтру нет</Empty> : <Panel><PanelContent className="p-0"><Table><TableHeader><TableRow><TableHead>Время (МСК)</TableHead><TableHead>Тип</TableHead><TableHead>Сущность</TableHead><TableHead>Golden key</TableHead><TableHead>Source</TableHead><TableHead>Payload</TableHead></TableRow></TableHeader><TableBody>
        {events.data.map(event => <TableRow key={event.message_id}><TableCell className="mono whitespace-nowrap text-xs">{formatDate(event.occurred_at)}</TableCell><TableCell><Badge variant={event.event_type === 'Created' ? 'success' : 'warning'}>{event.event_type}</Badge></TableCell><TableCell className="mono">{event.entity_type}<div className="text-[10px] text-muted-foreground">metamodel v{event.entity_version}</div></TableCell><TableCell className="mono font-semibold">{event.entity_key}</TableCell><TableCell><div>{event.source_system || '—'}</div><div className="mono max-w-36 truncate text-[10px] text-muted-foreground" title={event.correlation_id || ''}>{event.correlation_id || '—'}</div></TableCell><TableCell><details className="group min-w-44"><summary className="cursor-pointer text-xs font-medium text-slate-600 group-open:mb-2">Показать JSON</summary><pre className="max-h-64 max-w-md overflow-auto rounded-md bg-slate-950 p-3 font-mono text-[11px] leading-4 text-slate-100">{JSON.stringify(event.payload, null, 2)}</pre></details></TableCell></TableRow>)}
      </TableBody></Table></PanelContent></Panel>}
    </div></>
}
