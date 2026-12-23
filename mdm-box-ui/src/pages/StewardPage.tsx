import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Check, RefreshCw, X } from 'lucide-react'
import { api } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input, Label, Select } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { formatDate } from '@/lib/utils'
import { usePageState } from '@/lib/pageState'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

export function StewardPage() {
  const queryClient = useQueryClient()
  const [statusFilter, setStatusFilter] = usePageState('steward.statusFilter', 'pending')
  const [taskStatusFilter, setTaskStatusFilter] = usePageState('steward.taskStatusFilter', 'open')
  const [author, setAuthor] = usePageState('steward.author', 'steward')
  const [reason, setReason] = usePageState('steward.reason', '')
  const [newValues, setNewValues] = useState<Record<string, string>>({})
  const [error, setError] = usePageState('steward.error', '')
  const [notice, setNotice] = usePageState('steward.notice', '')

  const list = useQuery({
    queryKey: ['pending-requests', statusFilter],
    queryFn: () => api.pendingRequests(statusFilter),
  })
  const tasks = useQuery({
    queryKey: ['steward-tasks', taskStatusFilter],
    queryFn: () => api.stewardTasks(taskStatusFilter),
  })

  const resolve = useMutation({
    mutationFn: async (input: { id: string; action: 'reactivate' | 'replace' | 'reject' | 'cancel-planned' }) => {
      if (!author.trim() || !reason.trim()) throw new Error('Заполните автора и причину решения')
      const body = { author: author.trim(), reason: reason.trim() }
      if (input.action === 'reactivate') return api.reactivatePending(input.id, body)
      if (input.action === 'reject') return api.rejectPending(input.id, body)
      if (input.action === 'cancel-planned') return api.cancelPlannedAcceptCreate(input.id, body)
      const raw = (newValues[input.id] || '').trim()
      return api.replacePendingKey(input.id, { ...body, new_value: raw === '' ? null : raw })
    },
    onSuccess: result => {
      setNotice(result.resolution === 'reactivated'
        ? `Запись ${result.matched_golden_key} реактивирована`
        : result.resolution === 'key_replaced'
          ? `Ключ архивной записи заменён, создана запись ${result.result_golden_key || ''}`
          : result.resolution === 'planned_cancelled'
            ? `Planned-версия отменена, создана запись ${result.result_golden_key || ''}`
            : result.resolution === 'key_free'
              ? `Ключ уже свободен, создана запись ${result.result_golden_key || ''}`
              : result.resolution === 'already_active'
                ? `Ключ уже принадлежит записи ${result.matched_golden_key}`
                : 'Заявка отклонена')
      setError('')
      setReason('')
      void queryClient.invalidateQueries({ queryKey: ['pending-requests'] })
      void queryClient.invalidateQueries({ queryKey: ['records'] })
      void queryClient.invalidateQueries({ queryKey: ['record-current'] })
      void queryClient.invalidateQueries({ queryKey: ['outbox'] })
      void queryClient.invalidateQueries({ queryKey: ['entities'] })
    },
    onError: err => { setError(errorText(err)); setNotice('') },
  })

  const resolveTask = useMutation({
    mutationFn: async (input: { id: string; action: 'resolve' | 'reject' }) => {
      if (!author.trim() || !reason.trim()) throw new Error('Заполните автора и причину решения')
      const body = { author: author.trim(), reason: reason.trim() }
      return input.action === 'resolve'
        ? api.resolveStewardTask(input.id, body)
        : api.rejectStewardTask(input.id, body)
    },
    onSuccess: task => {
      const label = task.rule_code || task.task_type || task.id
      setNotice(task.status === 'resolved' ? `Задача ${label} отмечена решённой` : `Задача ${label} отклонена`)
      setError(''); setReason('')
      void queryClient.invalidateQueries({ queryKey: ['steward-tasks'] })
      void queryClient.invalidateQueries({ queryKey: ['dq-rules'] })
      void queryClient.invalidateQueries({ queryKey: ['records'] })
      void queryClient.invalidateQueries({ queryKey: ['record-current'] })
      void queryClient.invalidateQueries({ queryKey: ['outbox'] })
    },
    onError: err => { setError(errorText(err)); setNotice('') },
  })

  const rows = list.data ?? []
  const taskRows = tasks.data ?? []
  return <><PageHeader title="Стюард" description="Очередь PENDING-заявок create-request и задачи стюарду" />
    <div className="space-y-5 p-6">
      {error && <ErrorAlert>{error}</ErrorAlert>}
      {notice && <SuccessAlert>{notice}</SuccessAlert>}
      <Panel>
        <PanelHeader>
          <div className="flex items-center justify-between gap-3">
            <div>
              <PanelTitle>Параметры решения</PanelTitle>
              <PanelDescription>Автор и причина обязательны для заявки и задачи.</PanelDescription>
            </div>
            <Button variant="outline" size="sm" onClick={() => { void list.refetch(); void tasks.refetch() }} disabled={list.isFetching || tasks.isFetching}>
              <RefreshCw className={`h-4 w-4 ${(list.isFetching || tasks.isFetching) ? 'animate-spin' : ''}`} />Обновить
            </Button>
          </div>
        </PanelHeader>
        <PanelContent>
          <div className="grid gap-3 md:grid-cols-[240px_1fr_220px_220px] md:items-end">
            <div><Label htmlFor="steward-author">Автор</Label><Input id="steward-author" value={author} onChange={e => setAuthor(e.target.value)} /></div>
            <div><Label htmlFor="steward-reason">Причина</Label><Input id="steward-reason" value={reason} onChange={e => setReason(e.target.value)} placeholder="Например: подтверждено по обращению" /></div>
            <div><Label htmlFor="steward-status">Статус заявок</Label><Select id="steward-status" value={statusFilter} onChange={e => setStatusFilter(e.target.value)}>
              <option value="pending">pending</option>
              <option value="resolved">resolved</option>
              <option value="rejected">rejected</option>
            </Select></div>
            <div><Label htmlFor="steward-task-status">Статус задач</Label><Select id="steward-task-status" value={taskStatusFilter} onChange={e => setTaskStatusFilter(e.target.value)}>
              <option value="open">open</option>
              <option value="resolved">resolved</option>
              <option value="rejected">rejected</option>
            </Select></div>
          </div>
        </PanelContent>
      </Panel>

      <Panel>
        <PanelHeader><PanelTitle>Заявки</PanelTitle><PanelDescription>Показано: {rows.length}</PanelDescription></PanelHeader>
        <PanelContent className="p-0">
          {list.isLoading ? <div className="p-4"><Loading label="Загрузка заявок…" /></div>
            : list.error ? <div className="p-4"><ErrorAlert>{errorText(list.error)}</ErrorAlert></div>
              : !rows.length ? <div className="p-4"><Empty>Заявок нет</Empty></div>
                : <div className="overflow-x-auto"><Table>
                  <TableHeader><TableRow>
                    <TableHead>Создана</TableHead><TableHead>Заявка</TableHead><TableHead>Сущность</TableHead>
                    <TableHead>Конфликт</TableHead><TableHead>Ключ</TableHead><TableHead>Атрибуты</TableHead><TableHead>Результат</TableHead><TableHead>Действия</TableHead>
                  </TableRow></TableHeader>
                  <TableBody>{rows.map(row => <TableRow key={row.id}>
                    <TableCell className="whitespace-nowrap text-xs">{formatDate(row.created_at)}</TableCell>
                    <TableCell className="text-xs"><div className="mono">{row.request_source_system}</div><div className="mono text-muted-foreground">{row.request_id}</div></TableCell>
                    <TableCell className="mono text-xs">{row.entity_code}</TableCell>
                    <TableCell className="text-xs">{row.conflict_type === 'planned_key' ? 'Ключ будущей версии' : 'Ключ архивной записи'}</TableCell>
                    <TableCell className="text-xs"><div className="mono font-semibold">{row.matched_golden_key}</div><div className="mono text-muted-foreground">{row.matched_attribute_code}</div></TableCell>
                    <TableCell><pre className="max-h-32 max-w-72 overflow-auto rounded bg-slate-950 p-2 font-mono text-[10px] text-slate-100">{row.attributes}</pre></TableCell>
                    <TableCell className="text-xs"><Badge variant={row.status === 'pending' ? 'warning' : row.status === 'resolved' ? 'success' : 'destructive'}>{row.status}</Badge>{row.resolution && <div className="mt-1 text-muted-foreground">{row.resolution}</div>}{row.result_golden_key && <div className="mono mt-1 font-semibold">{row.result_golden_key}</div>}{row.reason && <div className="mt-1 text-muted-foreground">{row.reason}</div>}</TableCell>
                    <TableCell>{row.status === 'pending' ? <div className="min-w-52 space-y-2">
                      {row.conflict_type === 'planned_key' ? <>
                        <Button size="sm" className="w-full" onClick={() => resolve.mutate({ id: row.id, action: 'cancel-planned' })} disabled={resolve.isPending}><Check className="h-4 w-4" />Отменить planned и создать</Button>
                      </> : <>
                        <Button size="sm" className="w-full" onClick={() => resolve.mutate({ id: row.id, action: 'reactivate' })} disabled={resolve.isPending}><Check className="h-4 w-4" />Реактивировать запись</Button>
                        <div className="flex gap-1">
                          <Input value={newValues[row.id] || ''} onChange={e => setNewValues(values => ({ ...values, [row.id]: e.target.value }))} placeholder="Новое значение match-атрибута" className="h-8 text-xs" />
                          <Button size="sm" variant="outline" onClick={() => resolve.mutate({ id: row.id, action: 'replace' })} disabled={resolve.isPending} title="Заменить значение у архивной записи и создать новую запись">Заменить</Button>
                        </div>
                      </>}
                      <Button size="sm" variant="ghost" className="w-full text-red-700" onClick={() => resolve.mutate({ id: row.id, action: 'reject' })} disabled={resolve.isPending}><X className="h-4 w-4" />Отклонить</Button>
                    </div> : <span className="text-xs text-muted-foreground">Обработана</span>}</TableCell>
                  </TableRow>)}</TableBody>
                </Table></div>}
        </PanelContent>
      </Panel>

      <Panel>
        <PanelHeader><PanelTitle>Задачи стюарду</PanelTitle><PanelDescription>Проверки DQ после изменения метамодели и ошибки активации записей · показано: {taskRows.length}</PanelDescription></PanelHeader>
        <PanelContent className="p-0">
          {tasks.isLoading ? <div className="p-4"><Loading label="Загрузка задач…" /></div>
            : tasks.error ? <div className="p-4"><ErrorAlert>{errorText(tasks.error)}</ErrorAlert></div>
              : !taskRows.length ? <div className="p-4"><Empty>Задач нет</Empty></div>
                : <div className="overflow-x-auto"><Table>
                  <TableHeader><TableRow>
                    <TableHead>Создана</TableHead><TableHead>Тип</TableHead><TableHead>Сущность</TableHead><TableHead>Правило</TableHead>
                    <TableHead>Атрибут</TableHead><TableHead>Изменение</TableHead><TableHead>Статус</TableHead><TableHead>Действия</TableHead>
                  </TableRow></TableHeader>
                  <TableBody>{taskRows.map(task => <TableRow key={task.id}>
                    <TableCell className="whitespace-nowrap text-xs">{formatDate(task.created_at)}</TableCell>
                    <TableCell className="mono text-xs">{task.task_type}</TableCell>
                    <TableCell className="mono text-xs">{task.entity_code}</TableCell>
                    <TableCell className="mono text-xs">{task.rule_code || '—'}</TableCell>
                    <TableCell className="mono text-xs">{task.attribute_code || '—'}</TableCell>
                    <TableCell><pre className="max-h-40 max-w-80 overflow-auto rounded bg-slate-950 p-2 font-mono text-[10px] text-slate-100">{JSON.stringify(task.details, null, 2)}</pre></TableCell>
                    <TableCell className="text-xs"><Badge variant={task.status === 'open' ? 'warning' : task.status === 'resolved' ? 'success' : 'destructive'}>{task.status}</Badge>{task.resolution && <div className="mt-1 text-muted-foreground">{task.resolution}</div>}{task.reason && <div className="mt-1 text-muted-foreground">{task.reason}</div>}</TableCell>
                    <TableCell>{task.status === 'open' ? <div className="flex min-w-36 flex-col gap-1">
                      <Button size="sm" onClick={() => resolveTask.mutate({ id: task.id, action: 'resolve' })} disabled={resolveTask.isPending}><Check className="h-4 w-4" />Решено</Button>
                      <Button size="sm" variant="ghost" className="text-red-700" onClick={() => resolveTask.mutate({ id: task.id, action: 'reject' })} disabled={resolveTask.isPending}><X className="h-4 w-4" />Отклонить</Button>
                    </div> : <span className="text-xs text-muted-foreground">Обработана</span>}</TableCell>
                  </TableRow>)}</TableBody>
                </Table></div>}
        </PanelContent>
      </Panel>
    </div></>
}
