import { useEffect, useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Search } from 'lucide-react'
import { api, ApiError, type RecordData } from '@/lib/api'
import { dateValue, formatDate } from '@/lib/utils'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Input, Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Badge } from '@/components/ui/badge'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

async function loadTimeline(entity: string, key: string) {
  const versions = new Map<number, RecordData>()
  let cursor = await api.record(entity, key, '9999-12-31T00:00:00Z')
  versions.set(cursor.version, cursor)
  while (cursor.version > 1) {
    const previousInstant = new Date(dateValue(cursor.valid_from).getTime() - 1).toISOString()
    const previous = await api.record(entity, key, previousInstant)
    if (versions.has(previous.version) || previous.version >= cursor.version) break
    versions.set(previous.version, previous)
    cursor = previous
  }
  return [...versions.values()].sort((a, b) => b.version - a.version)
}

export function RecordsPage() {
  const queryClient = useQueryClient()
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const [entity, setEntity] = useState('')
  const [goldenKey, setGoldenKey] = useState('')
  const [search, setSearch] = useState<{ entity: string; key: string } | null>(null)
  const [mode, setMode] = useState<'current' | 'asOf'>('current')
  const [asOf, setAsOf] = useState('')
  const [attributes, setAttributes] = useState('{}')
  const [edit, setEdit] = useState({ sourceSystem: 'ui', correlationId: `ui-${Date.now()}`, author: 'steward', reason: '', validFrom: '' })
  const [formError, setFormError] = useState('')
  const [notice, setNotice] = useState('')

  useEffect(() => {
    if (entities.data?.length) setEntity(value => value || entities.data[0].code)
  }, [entities.data])
  const current = useQuery({ queryKey: ['record-current', search?.entity, search?.key], queryFn: () => api.record(search!.entity, search!.key), enabled: Boolean(search) })
  const timeline = useQuery({ queryKey: ['record-timeline', search?.entity, search?.key], queryFn: () => loadTimeline(search!.entity, search!.key), enabled: Boolean(search) })
  const asOfQuery = useQuery({
    queryKey: ['record-as-of', search?.entity, search?.key, asOf],
    queryFn: () => api.record(search!.entity, search!.key, new Date(asOf).toISOString()),
    enabled: Boolean(search) && mode === 'asOf' && Boolean(asOf),
  })
  useEffect(() => { if (current.data) setAttributes(JSON.stringify(current.data.attributes, null, 2)) }, [current.data])

  function invalidate() {
    void queryClient.invalidateQueries({ queryKey: ['record-current', search?.entity, search?.key] })
    void queryClient.invalidateQueries({ queryKey: ['record-timeline', search?.entity, search?.key] })
    void queryClient.invalidateQueries({ queryKey: ['record-as-of'] })
    void queryClient.invalidateQueries({ queryKey: ['outbox'] })
  }
  const update = useMutation({
    mutationFn: (body: Parameters<typeof api.updateRecord>[2]) => api.updateRecord(search!.entity, search!.key, body),
    onSuccess: result => { setNotice(`Сохранена версия ${result.version}`); setFormError(''); setEdit(value => ({ ...value, correlationId: `ui-${Date.now()}`, reason: '', validFrom: '' })); invalidate() },
    onError: error => { setFormError(errorText(error)); setNotice('') },
  })
  const cancel = useMutation({
    mutationFn: (version: number) => api.cancelVersion(search!.entity, search!.key, version),
    onSuccess: (_, version) => { setNotice(`Запланированная версия ${version} отменена`); setFormError(''); invalidate() },
    onError: error => { setFormError(errorText(error)); setNotice('') },
  })

  function submitSearch(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!entity) return setFormError('Выберите сущность')
    if (!goldenKey.trim()) return setFormError('Укажите golden key')
    setMode('current'); setSearch({ entity, key: goldenKey.trim() })
  }
  function submitUpdate(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!current.data) return
    let parsed: Record<string, unknown>
    try {
      parsed = JSON.parse(attributes) as Record<string, unknown>
      if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error()
    } catch { return setFormError('Attributes должен быть JSON-объектом') }
    if (!edit.sourceSystem.trim() || !edit.correlationId.trim() || !edit.author.trim()) return setFormError('Заполните source system, correlation ID и автора')
    const validFrom = edit.validFrom ? new Date(edit.validFrom).toISOString() : undefined
    if (validFrom && dateValue(validFrom) < new Date() && !edit.reason.trim()) return setFormError('Для исправления задним числом укажите причину изменения')
    update.mutate({ expected_version: current.data.version, source_system: edit.sourceSystem, correlation_id: edit.correlationId, author: edit.author, change_reason: edit.reason, valid_from: validFrom, attributes: parsed })
  }

  const displayed = mode === 'current' ? current.data : asOfQuery.data
  const displayedError = mode === 'current' ? current.error : asOfQuery.error
  return <><PageHeader title="Записи" description="Поиск по golden key, valid-time история и версионированное редактирование" />
    <div className="space-y-5 p-6">
      <Panel><PanelContent><form onSubmit={submitSearch} className="grid grid-cols-[260px_1fr_auto] items-end gap-3">
        <div><Label htmlFor="record-entity">Сущность</Label><Select id="record-entity" value={entity} onChange={e => setEntity(e.target.value)}><option value="">Выберите сущность</option>{entities.data?.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
        <div><Label htmlFor="golden-key">Golden key</Label><Input id="golden-key" className="mono" value={goldenKey} onChange={e => setGoldenKey(e.target.value)} placeholder="LE-000001" /></div>
        <Button type="submit"><Search className="h-4 w-4" />Найти</Button>
      </form></PanelContent></Panel>
      {formError && <ErrorAlert>{update.error instanceof ApiError && update.error.status === 409 ? <><strong>Конфликт версии (409).</strong><br /></> : null}{formError}</ErrorAlert>}
      {notice && <SuccessAlert>{notice}</SuccessAlert>}
      {!search ? <Empty>Укажите сущность и golden key записи</Empty> : current.isLoading ? <Loading label="Поиск записи…" /> : current.error ? <ErrorAlert>{errorText(current.error)}</ErrorAlert> : current.data && <>
        <Panel><PanelHeader className="flex-row items-center justify-between space-y-0"><div><PanelTitle className="mono text-base">{current.data.golden_key}</PanelTitle><PanelDescription>{search.entity}</PanelDescription></div><div className="flex items-center gap-2"><Badge variant={current.data.record_status === 'active' ? 'success' : 'secondary'}>{current.data.record_status}</Badge><Badge variant="outline">текущая v{current.data.version}</Badge></div></PanelHeader>
          <PanelContent className="space-y-4">
            <div className="flex items-end gap-3 border-b pb-4"><div className="flex rounded-md border bg-slate-50 p-1"><Button size="sm" variant={mode === 'current' ? 'default' : 'ghost'} onClick={() => setMode('current')}>Текущая</Button><Button size="sm" variant={mode === 'asOf' ? 'default' : 'ghost'} onClick={() => setMode('asOf')}>На момент</Button></div>
              {mode === 'asOf' && <div><Label htmlFor="as-of">Дата и время</Label><Input id="as-of" type="datetime-local" value={asOf} onChange={e => setAsOf(e.target.value)} /></div>}</div>
            {mode === 'asOf' && !asOf ? <Empty>Выберите дату и время для чтения записи</Empty> : mode === 'asOf' && asOfQuery.isLoading ? <Loading label="Чтение valid-time…" /> : displayedError ? <ErrorAlert>{errorText(displayedError)}</ErrorAlert> : displayed && <div className="grid grid-cols-[1fr_320px] gap-5">
              <div><h3 className="mb-2 text-xs font-semibold uppercase tracking-wide text-slate-500">Атрибуты · v{displayed.version}</h3><dl className="divide-y rounded-md border bg-white">{Object.entries(displayed.attributes).map(([key, value]) => <div key={key} className="grid grid-cols-[180px_1fr] px-3 py-2"><dt className="mono text-slate-500">{key}</dt><dd className="mono break-all">{typeof value === 'object' ? JSON.stringify(value) : String(value)}</dd></div>)}</dl></div>
              <div className="space-y-2 text-xs"><div className="flex justify-between"><span className="text-muted-foreground">Версия записи</span><span className="mono">{displayed.version}</span></div><div className="flex justify-between"><span className="text-muted-foreground">Метамодель ID</span><span className="mono">{displayed.entity_version_id}</span></div><div><span className="text-muted-foreground">valid_from</span><div className="mono mt-1">{formatDate(displayed.valid_from)}</div></div><div><span className="text-muted-foreground">valid_to</span><div className="mono mt-1">{formatDate(displayed.valid_to)}</div></div></div>
            </div>}
          </PanelContent></Panel>
        <div className="grid grid-cols-[1fr_400px] gap-5">
          <Panel><PanelHeader><PanelTitle>Редактирование · полный снапшот</PanelTitle><PanelDescription>expected_version автоматически установлен в текущую v{current.data.version}</PanelDescription></PanelHeader><PanelContent><form onSubmit={submitUpdate} className="space-y-3">
            <div><Label htmlFor="record-attributes">Attributes JSON</Label><Textarea id="record-attributes" className="min-h-44" value={attributes} onChange={e => setAttributes(e.target.value)} /></div>
            <div className="grid grid-cols-2 gap-3"><div><Label htmlFor="edit-source">Source system</Label><Input id="edit-source" value={edit.sourceSystem} onChange={e => setEdit({ ...edit, sourceSystem: e.target.value })} /></div><div><Label htmlFor="edit-correlation">Correlation ID</Label><Input id="edit-correlation" className="mono" value={edit.correlationId} onChange={e => setEdit({ ...edit, correlationId: e.target.value })} /></div>
              <div><Label htmlFor="edit-author">Автор</Label><Input id="edit-author" value={edit.author} onChange={e => setEdit({ ...edit, author: e.target.value })} /></div><div><Label htmlFor="edit-valid-from">valid_from (необязательно)</Label><Input id="edit-valid-from" type="datetime-local" value={edit.validFrom} onChange={e => setEdit({ ...edit, validFrom: e.target.value })} /></div></div>
            <div><Label htmlFor="edit-reason">Причина изменения</Label><Input id="edit-reason" value={edit.reason} onChange={e => setEdit({ ...edit, reason: e.target.value })} placeholder="Обязательна для исправления задним числом" /></div>
            <div className="flex items-center justify-between"><span className="mono text-xs text-muted-foreground">expected_version = {current.data.version}</span><Button type="submit" disabled={update.isPending}>{update.isPending ? 'Сохранение…' : 'Сохранить новую версию'}</Button></div>
          </form></PanelContent></Panel>
          <Panel><PanelHeader><PanelTitle>Таймлайн версий</PanelTitle><PanelDescription>Current и будущие версии; история восстанавливается через as-of.</PanelDescription></PanelHeader><PanelContent>
            {timeline.isLoading ? <Loading label="Загрузка истории…" /> : timeline.error ? <ErrorAlert>{errorText(timeline.error)}</ErrorAlert> : !timeline.data?.length ? <Empty>Версии не найдены</Empty> : <div className="relative space-y-3 before:absolute before:bottom-3 before:left-[5px] before:top-3 before:w-px before:bg-slate-200">{timeline.data.map(version => <div key={version.version} className="relative pl-5"><span className="absolute left-0 top-3 h-[11px] w-[11px] rounded-full border-2 border-white bg-slate-500 ring-1 ring-slate-400" /><div className="rounded-md border bg-white p-3"><div className="flex items-center justify-between"><span className="mono font-semibold">v{version.version}</span><div className="flex gap-1">{version.version === current.data.version && <Badge variant="success">текущая</Badge>}{version.version > current.data.version && <Badge variant="warning">будущая</Badge>}</div></div><div className="mono mt-2 text-[11px] text-slate-600">{formatDate(version.valid_from)} → {formatDate(version.valid_to)}</div>{version.version > current.data.version && <Button className="mt-3 w-full" size="sm" variant="outline" onClick={() => cancel.mutate(version.version)} disabled={cancel.isPending}>Отменить будущую версию</Button>}</div></div>)}</div>}
          </PanelContent></Panel>
        </div>
      </>}
    </div></>
}
