import { useEffect, type FormEvent } from 'react'
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Search } from 'lucide-react'
import { api, ApiError, type RecordData, type RecordVersionData } from '@/lib/api'
import { dateValue, formatDate } from '@/lib/utils'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Input, Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Badge } from '@/components/ui/badge'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { cn } from '@/lib/utils'
import { containsMask, maskedPaths, stripMaskedValues } from '@/lib/masking'
import { buildPatch } from '@/lib/patch'
import { UI_SOURCE_SYSTEM } from '@/lib/source'
import { newRequestCode } from '@/lib/requestCode'
import { usePageState } from '@/lib/pageState'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
function valueText(value: unknown) { return typeof value === 'object' ? JSON.stringify(value) : String(value ?? '—') }
const VERSION_STATUS_LABELS: Record<string, string> = {
  new: 'новая',
  planned: 'плановая',
  current: 'текущая',
  expired: 'истёкшая',
  cancelled: 'отменена',
}
const WORKFLOW_STATUS_LABELS: Record<string, string> = {
  draft: 'черновик',
  on_approval: 'на согласовании',
  approved: 'утверждена',
  rejected: 'отклонена',
}
function versionStatusLabel(status: string) { return VERSION_STATUS_LABELS[status] || status }
function workflowStatusLabel(status: string) { return WORKFLOW_STATUS_LABELS[status] || status }

export function RecordsPage() {
  const queryClient = useQueryClient()
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const [entity, setEntity] = usePageState('records.entity', '')
  const [goldenKey, setGoldenKey] = usePageState('records.goldenKey', '')
  const [search, setSearch] = usePageState<{ entity: string; key: string } | null>('records.search', null)
  const [status, setStatus] = usePageState('records.status', '')
  const [pageSize, setPageSize] = usePageState('records.pageSize', 50)
  const [filterInputs, setFilterInputs] = usePageState<Record<string, string>>('records.filterInputs', {})
  const [filters, setFilters] = usePageState<Record<string, string>>('records.filters', {})
  const [columnSelection, setColumnSelection] = usePageState<{ entity: string; codes: string[] } | null>('records.columnSelection', null)
  const [selectedTimelineVersion, setSelectedTimelineVersion] = usePageState<number | null>('records.selectedTimelineVersion', null)
  const [mode, setMode] = usePageState<'current' | 'asOf'>('records.mode', 'current')
  const [asOf, setAsOf] = usePageState('records.asOf', '')
  const [attributes, setAttributes] = usePageState('records.attributes', '{}')
  const [attributesSignature, setAttributesSignature] = usePageState('records.attributesSignature', '')
  const [edit, setEdit] = usePageState('records.edit', () => ({ author: 'steward', reason: '', validFrom: '' }))
  const [requestCode, setRequestCode] = usePageState('records.requestCode', () => newRequestCode())
  const [formError, setFormError] = usePageState('records.formError', '')
  const [notice, setNotice] = usePageState('records.notice', '')

  useEffect(() => {
    if (activeEntities.length) setEntity(value => activeEntities.some(item => item.code === value) ? value : activeEntities[0].code)
  }, [activeEntities, setEntity])

  const description = useQuery({ queryKey: ['entity', entity], queryFn: () => api.entity(entity), enabled: Boolean(entity) })
  const schemaAttributes = description.data?.published?.attributes || []
  const indexedAttributes = schemaAttributes.filter(attribute => attribute.match_key || attribute.unique_per_entity)
  const visibleAttributes = columnSelection?.entity === entity
    ? schemaAttributes.filter(attribute => columnSelection.codes.includes(attribute.code))
    : schemaAttributes.slice(0, 6)
  const selectedEntity = entities.data?.find(item => item.code === entity)
  const list = useInfiniteQuery({
    queryKey: ['records', entity, status, pageSize, filters],
    queryFn: ({ pageParam }) => api.records(entity, { limit: pageSize, cursor: pageParam, status, filters }),
    initialPageParam: null as string | null,
    getNextPageParam: lastPage => lastPage.next_cursor === null ? undefined : String(lastPage.next_cursor),
    enabled: Boolean(entity),
  })
  const rows = list.data?.pages.flatMap(page => page.items) || []

  const current = useQuery({ queryKey: ['record-current', search?.entity, search?.key], queryFn: () => api.record(search!.entity, search!.key), enabled: Boolean(search) })
  const timeline = useQuery({ queryKey: ['record-timeline', search?.entity, search?.key], queryFn: () => api.recordVersions(search!.entity, search!.key), enabled: Boolean(search) })
  const asOfQuery = useQuery({
    queryKey: ['record-as-of', search?.entity, search?.key, asOf],
    queryFn: () => api.record(search!.entity, search!.key, new Date(asOf).toISOString()),
    enabled: Boolean(search) && mode === 'asOf' && Boolean(asOf),
  })
  const masked = current.data ? maskedPaths(current.data.attributes) : []
  useEffect(() => {
    if (!current.data) return
    const signature = `${search?.entity}/${search?.key}/${current.data.record_version}`
    if (attributesSignature === signature) return
    setAttributesSignature(signature)
    const safe = stripMaskedValues(current.data.attributes)
    setAttributes(JSON.stringify(safe && typeof safe === 'object' && !Array.isArray(safe) ? safe : {}, null, 2))
  }, [current.data, search?.entity, search?.key, attributesSignature, setAttributes, setAttributesSignature])

  function invalidate() {
    void queryClient.invalidateQueries({ queryKey: ['records'] })
    void queryClient.invalidateQueries({ queryKey: ['record-current', search?.entity, search?.key] })
    void queryClient.invalidateQueries({ queryKey: ['record-timeline', search?.entity, search?.key] })
    void queryClient.invalidateQueries({ queryKey: ['record-as-of'] })
    void queryClient.invalidateQueries({ queryKey: ['outbox'] })
  }
  const update = useMutation({
    mutationFn: (body: Parameters<typeof api.patchRecord>[2]) => api.patchRecord(search!.entity, search!.key, body),
    onSuccess: result => { setNotice(`Сохранена версия ${result.record_version}`); setFormError(''); setRequestCode(newRequestCode()); setEdit(value => ({ ...value, reason: '', validFrom: '' })); invalidate() },
    onError: error => { setFormError(errorText(error)); setNotice('') },
  })
  const cancel = useMutation({
    mutationFn: (version: number) => api.cancelVersion(search!.entity, search!.key, version),
    onSuccess: (_, version) => { setNotice(`Запланированная версия ${version} отменена`); setFormError(''); setSelectedTimelineVersion(value => value === version ? null : value); invalidate() },
    onError: error => { setFormError(errorText(error)); setNotice('') },
  })

  function resetRecordEdit() {
    setEdit(value => ({ ...value, reason: '', validFrom: '' }))
    setRequestCode(newRequestCode())
  }
  function selectEntity(value: string) {
    setEntity(value); setSearch(null); setGoldenKey(''); setFilters({}); setFilterInputs({})
    setStatus(''); setFormError(''); setNotice(''); setMode('current'); setSelectedTimelineVersion(null)
    resetRecordEdit()
  }
  function openRecord(key: string) {
    setGoldenKey(key); setSearch({ entity, key }); setMode('current'); setFormError(''); setNotice('')
    setSelectedTimelineVersion(null)
    resetRecordEdit()
  }
  function toggleColumn(code: string) {
    const currentCodes = visibleAttributes.map(attribute => attribute.code)
    const codes = currentCodes.includes(code) ? currentCodes.filter(value => value !== code) : [...currentCodes, code]
    setColumnSelection({ entity, codes })
  }
  function submitFilters(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice(''); setSearch(null)
    setFilters(Object.fromEntries(Object.entries(filterInputs).map(([code, value]) => [code, value.trim()]).filter(([, value]) => value)))
  }
  function submitSearch(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!entity) return setFormError('Выберите сущность')
    if (!goldenKey.trim()) return setFormError('Укажите golden key')
    setMode('current'); setSelectedTimelineVersion(null); setSearch({ entity, key: goldenKey.trim() })
    resetRecordEdit()
  }
  function submitUpdate(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!current.data) return
    let parsed: Record<string, unknown>
    try {
      parsed = JSON.parse(attributes) as Record<string, unknown>
      if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error()
    } catch { return setFormError('Attributes должен быть JSON-объектом') }
    if (containsMask(parsed)) return setFormError('Значение *** — это маска чтения. Введите новое значение или не указывайте это поле.')
    if (!edit.author.trim()) return setFormError('Заполните автора')
    const safe = stripMaskedValues(current.data.attributes)
    const baseline = safe && typeof safe === 'object' && !Array.isArray(safe)
      ? safe as Record<string, unknown> : {}
    const patch = buildPatch(baseline, parsed)
    if (!Object.keys(patch).length) return setFormError('Нет изменений для сохранения')
    const validFrom = edit.validFrom ? new Date(edit.validFrom).toISOString() : undefined
    if (validFrom && dateValue(validFrom) < new Date() && !edit.reason.trim()) return setFormError('Для исправления задним числом укажите причину изменения')
    update.mutate({ expected_version: current.data.record_version, request_source_system: UI_SOURCE_SYSTEM, request_id: requestCode, author: edit.author, change_reason: edit.reason, valid_from: validFrom, attributes: patch })
  }

  const displayed = mode === 'current' ? current.data : asOfQuery.data
  const displayedError = mode === 'current' ? current.error : asOfQuery.error
  const timelineSelection = timeline.data?.find(version => version.record_version === selectedTimelineVersion) || null
  return <><PageHeader title="Записи" description="Список записей, valid-time история и карточное редактирование" />
    <div className="space-y-5 p-6">
      {entities.error && <ErrorAlert>{errorText(entities.error)}</ErrorAlert>}
      <Panel><PanelContent className="grid grid-cols-[280px_1fr] items-end gap-4">
        <div><Label htmlFor="record-entity">Сущность</Label><Select id="record-entity" value={entity} disabled={entities.isLoading} onChange={event => selectEntity(event.target.value)}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
        <form onSubmit={submitSearch} className="grid grid-cols-[1fr_auto] items-end gap-3"><div><Label htmlFor="golden-key">Golden key</Label><Input id="golden-key" className="mono" value={goldenKey} onChange={event => setGoldenKey(event.target.value)} placeholder={selectedEntity ? `${selectedEntity.key_prefix}-000001` : 'PREFIX-000001'} /></div><Button type="submit"><Search className="h-4 w-4" />Найти</Button></form>
      </PanelContent></Panel>

      {entity && <Panel><PanelHeader><PanelTitle>Фильтры списка</PanelTitle><PanelDescription>Равенство по атрибутам с match key или unique; фильтр по golden key находится выше.</PanelDescription></PanelHeader><PanelContent>
        {description.isLoading ? <Loading label="Загрузка схемы…" /> : description.error ? <ErrorAlert>{errorText(description.error)}</ErrorAlert> : <form onSubmit={submitFilters} className="space-y-4">
          <div className="grid grid-cols-4 gap-3"><div><Label htmlFor="record-status">Статус</Label><Select id="record-status" value={status} onChange={event => { setStatus(event.target.value); setSearch(null) }}><option value="">Все статусы</option><option value="active">active</option><option value="archived">archived</option><option value="merged_away">merged_away</option></Select></div>
            <div><Label htmlFor="record-page-size">Размер страницы</Label><Select id="record-page-size" value={pageSize} onChange={event => { setPageSize(Number(event.target.value)); setSearch(null) }}><option value={25}>25</option><option value={50}>50</option><option value={100}>100</option></Select></div>
            {indexedAttributes.map(attribute => <div key={attribute.code}><Label htmlFor={`filter-${attribute.code}`}>{attribute.name} ({attribute.code})</Label><Input id={`filter-${attribute.code}`} className="mono" value={filterInputs[attribute.code] || ''} onChange={event => setFilterInputs({ ...filterInputs, [attribute.code]: event.target.value })} /></div>)}</div>
          {!description.data?.published && <Empty>Сущность ещё не опубликована; атрибутные фильтры недоступны</Empty>}
          {description.data?.published && !indexedAttributes.length && <p className="text-xs text-muted-foreground">В published-схеме нет индексированных атрибутов.</p>}
          {schemaAttributes.length > 0 && <details className="rounded-md border p-3"><summary className="cursor-pointer text-sm font-medium">Колонки таблицы ({visibleAttributes.length} из {schemaAttributes.length})</summary><div className="mt-3 grid grid-cols-3 gap-2">{schemaAttributes.map(attribute => <label key={attribute.code} className="flex items-center gap-2 text-sm"><input type="checkbox" className="h-4 w-4 accent-slate-700" checked={visibleAttributes.some(column => column.code === attribute.code)} onChange={() => toggleColumn(attribute.code)} />{attribute.name}<span className="mono text-xs text-muted-foreground">{attribute.code}</span></label>)}</div></details>}
          <Button type="submit">Применить фильтры</Button>
        </form>}
      </PanelContent></Panel>}

      {formError && <ErrorAlert>{update.error instanceof ApiError && update.error.status === 409 ? <><strong>Конфликт версии (409).</strong><br /></> : null}{formError}</ErrorAlert>}
      {notice && <SuccessAlert>{notice}</SuccessAlert>}

      {entity && <Panel><PanelHeader><div className="flex items-center justify-between"><div><PanelTitle>Записи сущности</PanelTitle><PanelDescription>Сортировка по числовому ID; выберите строку для редактирования.</PanelDescription></div><span className="text-xs text-muted-foreground">Показано: {rows.length}</span></div></PanelHeader><PanelContent className="p-0">
        {list.isLoading ? <div className="p-4"><Loading label="Загрузка записей…" /></div> : list.error ? <div className="p-4"><ErrorAlert>{errorText(list.error)}</ErrorAlert></div> : !rows.length ? <Empty>Записи не найдены</Empty> : <>
          <Table><TableHeader><TableRow><TableHead>Golden key</TableHead><TableHead>Версия</TableHead><TableHead>valid_from</TableHead>{visibleAttributes.map(attribute => <TableHead key={attribute.code}>{attribute.code}</TableHead>)}</TableRow></TableHeader><TableBody>
            {rows.map(row => <TableRow key={row.golden_key} onClick={() => openRecord(row.golden_key)} className={cn('cursor-pointer', search?.key === row.golden_key && 'bg-slate-100 hover:bg-slate-100')}>
              <TableCell><div className="flex items-center gap-2"><Badge className="min-w-7 justify-center px-1.5" variant={row.status === 'active' ? 'success' : row.status === 'archived' ? 'destructive' : row.status === 'merged_away' ? 'warning' : 'secondary'} title={row.status}>{row.status === 'active' ? 'A' : row.status === 'archived' ? 'AR' : row.status === 'merged_away' ? 'M' : row.status}</Badge><span className="mono font-semibold">{row.golden_key}</span></div></TableCell>
              <TableCell className="mono">v{row.record_version}</TableCell><TableCell className="mono text-xs">{formatDate(row.valid_from)}</TableCell>{visibleAttributes.map(attribute => <TableCell key={attribute.code} className="mono max-w-56 break-all text-xs">{valueText(row.attributes[attribute.code])}</TableCell>)}
            </TableRow>)}
          </TableBody></Table>
          <div className="flex items-center justify-between border-t px-4 py-3"><span className="text-xs text-muted-foreground">Показано {rows.length} записей</span>{list.hasNextPage && <Button variant="outline" onClick={() => void list.fetchNextPage()} disabled={list.isFetchingNextPage}>{list.isFetchingNextPage ? 'Загрузка…' : 'Загрузить ещё'}</Button>}</div>
        </>}
      </PanelContent></Panel>}

      {search && (current.isLoading ? <Loading label="Поиск записи…" /> : current.error ? <ErrorAlert>{errorText(current.error)}</ErrorAlert> : current.data && <>
        <Panel><PanelHeader className="flex-row items-center justify-between space-y-0"><div><PanelTitle className="mono text-base">{current.data.golden_key}</PanelTitle><PanelDescription>{search.entity}</PanelDescription></div><div className="flex items-center gap-2"><Badge variant={current.data.record_status === 'active' ? 'success' : 'secondary'}>{current.data.record_status}</Badge><Badge variant="outline">текущая v{current.data.record_version}</Badge></div></PanelHeader>
          <PanelContent className="space-y-4">
            <div className="flex items-end gap-3 border-b pb-4"><div className="flex rounded-md border bg-slate-50 p-1"><Button size="sm" variant={mode === 'current' ? 'default' : 'ghost'} onClick={() => setMode('current')}>Текущая</Button><Button size="sm" variant={mode === 'asOf' ? 'default' : 'ghost'} onClick={() => setMode('asOf')}>На момент</Button></div>
              {mode === 'asOf' && <div><Label htmlFor="as-of">Дата и время</Label><Input id="as-of" type="datetime-local" value={asOf} onChange={event => setAsOf(event.target.value)} /></div>}</div>
            {mode === 'asOf' && !asOf ? <Empty>Выберите дату и время для чтения записи</Empty> : mode === 'asOf' && asOfQuery.isLoading ? <Loading label="Чтение valid-time…" /> : displayedError ? <ErrorAlert>{errorText(displayedError)}</ErrorAlert> : displayed && <RecordAttributes record={displayed} />}
          </PanelContent></Panel>
        <div className="grid grid-cols-[1fr_400px] gap-5">
          <Panel><PanelHeader><PanelTitle>Редактирование · частичное обновление (PATCH)</PanelTitle><PanelDescription>Карточное редактирование JSON; форма по метамодели и деактивация — в разделе «Запросы». Отправляются только изменённые атрибуты, expected_version = текущая v{current.data.record_version}</PanelDescription></PanelHeader><PanelContent><form onSubmit={submitUpdate} className="space-y-3">
            {masked.length > 0 && <div className="rounded-md border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900">
              <strong>Скрыто политикой маскирования:</strong> {masked.join(', ')}. Значения сохранятся в новой версии, если вы не введёте новые.
            </div>}
            <div><Label htmlFor="record-attributes">Attributes JSON</Label><Textarea id="record-attributes" className="min-h-44" value={attributes} onChange={event => setAttributes(event.target.value)} /></div>
            <div className="grid grid-cols-2 gap-3">
              <div><Label htmlFor="edit-author">Автор</Label><Input id="edit-author" value={edit.author} onChange={event => setEdit({ ...edit, author: event.target.value })} /></div><div><Label htmlFor="edit-valid-from">valid_from (необязательно)</Label><Input id="edit-valid-from" type="datetime-local" value={edit.validFrom} onChange={event => setEdit({ ...edit, validFrom: event.target.value })} /></div></div>
            <div><Label htmlFor="edit-reason">Причина изменения</Label><Input id="edit-reason" value={edit.reason} onChange={event => setEdit({ ...edit, reason: event.target.value })} placeholder="Обязательна для исправления задним числом" /></div>
            <div className="flex items-center justify-between"><span className="mono text-xs text-muted-foreground">expected_version = {current.data.record_version}</span><Button type="submit" disabled={update.isPending}>{update.isPending ? 'Сохранение…' : 'Сохранить новую версию'}</Button></div>
          </form></PanelContent></Panel>
          <Panel><PanelHeader><PanelTitle>Таймлайн версий</PanelTitle><PanelDescription>Current, история и будущие версии.</PanelDescription></PanelHeader><PanelContent>
            {timeline.isLoading ? <Loading label="Загрузка истории…" /> : timeline.error ? <ErrorAlert>{errorText(timeline.error)}</ErrorAlert> : !timeline.data?.length ? <Empty>Версии не найдены</Empty> : <div className="relative space-y-3 before:absolute before:bottom-3 before:left-[5px] before:top-3 before:w-px before:bg-slate-200">{timeline.data.map(version => <div key={version.record_version} className="relative pl-5"><span className="absolute left-0 top-3 h-[11px] w-[11px] rounded-full border-2 border-white bg-slate-500 ring-1 ring-slate-400" />
              <div className="cursor-pointer rounded-md border bg-white p-3 transition-colors hover:bg-slate-50" role="button" tabIndex={0} aria-label={`Показать версию ${version.record_version}`} onClick={() => setSelectedTimelineVersion(version.record_version)} onKeyDown={event => { if (event.target === event.currentTarget && (event.key === 'Enter' || event.key === ' ')) { event.preventDefault(); setSelectedTimelineVersion(version.record_version) } }}>
                <div className="flex items-center justify-between"><span className="mono font-semibold">v{version.record_version}</span><div className="flex flex-wrap gap-1">{version.status === 'current' && <Badge variant="success">текущая</Badge>}{version.status === 'planned' && <Badge variant="warning">плановая</Badge>}{version.status === 'cancelled' && <Badge variant="secondary">отменена</Badge>}{version.status === 'expired' && <Badge variant="outline">истёкшая</Badge>}{version.status === 'new' && <Badge variant="secondary">новая</Badge>}{!['current', 'planned', 'cancelled', 'expired', 'new'].includes(version.status) && <Badge variant="secondary">{versionStatusLabel(version.status)}</Badge>}{version.workflow_status !== 'approved' && <Badge variant="outline">{workflowStatusLabel(version.workflow_status)}</Badge>}</div></div>
                <div className="mono mt-2 text-[11px] text-slate-600">{formatDate(version.valid_from)} → {version.valid_to ? formatDate(version.valid_to) : '∞'}</div>{version.author && <div className="mt-2 text-xs text-muted-foreground">{version.author}{version.change_reason ? ` · ${version.change_reason}` : ''}</div>}
                {version.status === 'planned' && <Button className="mt-3 w-full" size="sm" variant="outline" onClick={event => { event.stopPropagation(); cancel.mutate(version.record_version) }} disabled={cancel.isPending}>Отменить будущую версию</Button>}
              </div>
            </div>)}</div>}
          </PanelContent></Panel>
        </div>
        {timelineSelection && <VersionComparison selected={timelineSelection} current={current.data} onReset={() => setSelectedTimelineVersion(null)} />}
      </>)}
    </div></>
}

function VersionComparison({ selected, current, onReset }: {
  selected: RecordVersionData
  current: RecordData
  onReset: () => void
}) {
  const keys = Array.from(new Set([...Object.keys(selected.attributes), ...Object.keys(current.attributes)])).sort()
  const changes = keys.flatMap(key => {
    const inSelected = Object.prototype.hasOwnProperty.call(selected.attributes, key)
    const inCurrent = Object.prototype.hasOwnProperty.call(current.attributes, key)
    if (inSelected && inCurrent && JSON.stringify(selected.attributes[key]) === JSON.stringify(current.attributes[key])) return []
    const kind = !inSelected ? 'added' : !inCurrent ? 'removed' : 'changed'
    return [{ key, kind, before: selected.attributes[key], after: current.attributes[key] }]
  })
  return <Panel><PanelHeader className="flex-row items-center justify-between space-y-0"><div><PanelTitle>Просмотр v{selected.record_version} и diff</PanelTitle><PanelDescription>Сравнение: выбранная v{selected.record_version} → текущая v{current.record_version}.</PanelDescription></div><Button variant="outline" onClick={onReset}>Сбросить к текущей</Button></PanelHeader><PanelContent className="space-y-5">
    <div><h3 className="mb-2 text-xs font-semibold uppercase tracking-wide text-slate-500">Атрибуты выбранной версии</h3>{!Object.keys(selected.attributes).length ? <Empty>У версии нет атрибутов</Empty> : <dl className="grid grid-cols-2 divide-x rounded-md border bg-white">{Object.entries(selected.attributes).map(([key, value]) => <div key={key} className="grid grid-cols-[160px_1fr] border-b px-3 py-2"><dt className="mono text-slate-500">{key}</dt><dd className="mono break-all">{valueText(value)}</dd></div>)}</dl>}</div>
    <div><h3 className="mb-2 text-xs font-semibold uppercase tracking-wide text-slate-500">Изменения относительно текущей</h3>{!changes.length ? <Empty>Атрибуты совпадают с текущей версией</Empty> : <Table><TableHeader><TableRow><TableHead>Атрибут</TableHead><TableHead>Выбранная v{selected.record_version}</TableHead><TableHead>Текущая v{current.record_version}</TableHead><TableHead>Изменение</TableHead></TableRow></TableHeader><TableBody>{changes.map(change => <TableRow key={change.key} className={cn(change.kind === 'added' && 'bg-green-50 hover:bg-green-50', change.kind === 'removed' && 'bg-red-50 hover:bg-red-50', change.kind === 'changed' && 'bg-yellow-50 hover:bg-yellow-50')}><TableCell className="mono font-semibold">{change.key}</TableCell><TableCell className="mono break-all text-xs">{change.kind === 'added' ? '—' : valueText(change.before)}</TableCell><TableCell className="mono break-all text-xs">{change.kind === 'removed' ? '—' : valueText(change.after)}</TableCell><TableCell className="text-xs">{change.kind === 'added' ? 'добавлено' : change.kind === 'removed' ? 'удалено' : 'было → стало'}</TableCell></TableRow>)}</TableBody></Table>}</div>
  </PanelContent></Panel>
}

function RecordAttributes({ record }: { record: RecordData }) {
  return <div className="grid grid-cols-[1fr_320px] gap-5">
    <div><h3 className="mb-2 text-xs font-semibold uppercase tracking-wide text-slate-500">Атрибуты · v{record.record_version}</h3><dl className="divide-y rounded-md border bg-white">{Object.entries(record.attributes).map(([key, value]) => <div key={key} className="grid grid-cols-[180px_1fr] px-3 py-2"><dt className="mono text-slate-500">{key}</dt><dd className="mono break-all">{valueText(value)}</dd></div>)}</dl></div>
    <div className="space-y-2 text-xs"><div className="flex justify-between"><span className="text-muted-foreground">Версия записи</span><span className="mono">{record.record_version}</span></div><div className="flex justify-between"><span className="text-muted-foreground">Статус версии</span><span className="mono">{versionStatusLabel(record.status)}</span></div><div className="flex justify-between"><span className="text-muted-foreground">Workflow</span><span className="mono">{workflowStatusLabel(record.workflow_status)}</span></div><div className="flex justify-between"><span className="text-muted-foreground">Версия метамодели</span><span className="mono">{record.entity_version}</span></div><div><span className="text-muted-foreground">valid_from</span><div className="mono mt-1">{formatDate(record.valid_from)}</div></div><div><span className="text-muted-foreground">valid_to</span><div className="mono mt-1">{record.valid_to ? formatDate(record.valid_to) : '∞'}</div></div></div>
  </div>
}
