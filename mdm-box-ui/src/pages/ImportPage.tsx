import { useEffect, useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Upload } from 'lucide-react'
import { api, type CsvReport } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Input, Label, Select } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Empty, ErrorAlert } from '@/components/ui/alert'
import { usePageState } from '@/lib/pageState'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

export function ImportPage() {
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const [mode, setMode] = usePageState<'create' | 'update' | 'deactivate'>('import.mode', 'create')
  const [entity, setEntity] = usePageState('import.entity', '')
  const [requestSourceSystem, setRequestSourceSystem] = usePageState('import.requestSourceSystem', 'legacy')
  const [author, setAuthor] = usePageState('import.author', 'steward')
  const [changeReason, setChangeReason] = usePageState('import.changeReason', '')
  const [file, setFile] = usePageState<File | null>('import.file', null)
  const [fileInputKey, setFileInputKey] = useState(0)
  const [formError, setFormError] = usePageState('import.formError', '')
  const [report, setReport] = usePageState<CsvReport | null>('import.report', null)
  function resetImportContext() {
    setFile(null)
    setFileInputKey(value => value + 1)
    setReport(null)
    setFormError('')
    setChangeReason('')
  }
  useEffect(() => {
    if (activeEntities.length) setEntity(value => activeEntities.some(item => item.code === value) ? value : activeEntities[0].code)
  }, [activeEntities, setEntity])
  const importCsv = useMutation({
    mutationFn: () => mode === 'update'
      ? api.importCsvUpdates(file!, requestSourceSystem, entity, author, changeReason)
      : mode === 'deactivate'
        ? api.importCsvDeactivations(file!, requestSourceSystem, entity, author, changeReason)
        : api.importCsv(file!, requestSourceSystem, entity),
    onSuccess: data => { setReport(data); setFormError('') },
    onError: error => { setFormError(errorText(error)); setReport(null) },
  })
  function submit(event: FormEvent) {
    event.preventDefault(); setFormError(''); setReport(null)
    if (!entity || !requestSourceSystem.trim()) return setFormError('Выберите сущность и укажите request source system')
    if (mode !== 'create' && (!author.trim() || !changeReason.trim())) return setFormError('Для этой операции заполните автора и причину изменения')
    if (!file) return setFormError('Выберите CSV-файл')
    if (!file.name.toLowerCase().endsWith('.csv')) return setFormError('Файл должен иметь расширение .csv')
    importCsv.mutate()
  }
  const created = report?.rows.filter(row => row.result === 'OK_NEW').length || 0
  const updated = report?.rows.filter(row => row.result === 'OK_UPDATED').length || 0
  const archived = report?.rows.filter(row => row.result === 'OK_ARCHIVED').length || 0
  const existing = report?.rows.filter(row => row.result === 'OK_EXISTING').length || 0
  const successCount = mode === 'update' ? updated : mode === 'deactivate' ? archived : created
  const rejectedRows = report?.rows.filter(row => row.result === 'REJECTED') || []
  const pendingRows = report?.rows.filter(row => row.result === 'PENDING') || []
  const cards: [string, number][] = mode === 'create'
    ? [['Всего строк', report?.total || 0], ['Создано', successCount], ['Уже существует', existing], ['На ревью', report?.pending || 0], ['Отклонено', report?.rejected || 0]]
    : mode === 'update'
      ? [['Всего строк', report?.total || 0], ['Обновлено', successCount], ['Повторно пропущено', existing], ['Отклонено', report?.rejected || 0]]
      : [['Всего строк', report?.total || 0], ['Архивировано', successCount], ['Повторно пропущено', existing], ['Отклонено', report?.rejected || 0]]
  const modeDescription = mode === 'create'
    ? 'Adoption-реплей через create-request с идемпотентностью «файл:строка»'
    : mode === 'update'
      ? 'Полная замена записей по golden key: нужны все published-атрибуты'
      : 'Массовая архивация записей по golden key: active → archived без новой версии'
  const panelHint = mode === 'create'
    ? 'Первая строка CSV должна содержать коды атрибутов; множественные значения передаются JSON-массивом в ячейке.'
    : mode === 'update'
      ? 'В заголовке обязательны golden_key и все атрибуты published-схемы; пустая ячейка удаляет необязательный атрибут, masked-поля задаются реальными значениями.'
      : 'Колонка golden_key обязательна; остальные колонки игнорируются. Запись active → archived, событие Deactivated.'
  const actionWord = mode === 'update' ? 'Обновить' : mode === 'deactivate' ? 'Архивировать' : 'Импортировать'
  return <><PageHeader title="Импорт CSV" description={modeDescription} />
    <div className="space-y-5 p-6">
      <Panel><PanelHeader><PanelTitle>Загрузка файла</PanelTitle><PanelDescription>{panelHint}</PanelDescription></PanelHeader><PanelContent><form onSubmit={submit} className="space-y-3">
        <div className="grid grid-cols-[180px_240px_240px_1fr_auto] items-end gap-3">
          <div><Label htmlFor="import-mode">Операция</Label><Select id="import-mode" value={mode} onChange={e => { setMode(e.target.value as 'create' | 'update' | 'deactivate'); resetImportContext() }}><option value="create">Создание</option><option value="update">Обновление</option><option value="deactivate">Архивация</option></Select></div>
          <div><Label htmlFor="import-entity">Сущность</Label><Select id="import-entity" value={entity} onChange={e => { setEntity(e.target.value); resetImportContext() }}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
          <div><Label htmlFor="import-source">Request source system</Label><Input id="import-source" value={requestSourceSystem} onChange={e => setRequestSourceSystem(e.target.value)} /></div>
          <div><Label htmlFor="csv-file">CSV-файл</Label><Input key={fileInputKey} id="csv-file" type="file" accept=".csv,text/csv" onChange={e => setFile(e.target.files?.[0] || null)} className="px-2 py-1.5" /></div>
          <Button type="submit" disabled={importCsv.isPending}><Upload className="h-4 w-4" />{importCsv.isPending ? 'Обработка…' : actionWord}</Button>
        </div>
        {mode !== 'create' && <div className="grid grid-cols-[240px_1fr] items-end gap-3">
          <div><Label htmlFor="import-author">Автор</Label><Input id="import-author" value={author} onChange={e => setAuthor(e.target.value)} /></div>
          <div><Label htmlFor="import-reason">Причина изменения</Label><Input id="import-reason" value={changeReason} onChange={e => setChangeReason(e.target.value)} placeholder="например, сверка с ЕГРЮЛ" /></div>
        </div>}
      </form>{formError && <ErrorAlert className="mt-4">{formError}</ErrorAlert>}</PanelContent></Panel>
      {report && <>
        <div className={mode === 'create' ? 'grid grid-cols-5 gap-3' : 'grid grid-cols-4 gap-3'}>{cards.map(([label, value]) => <Panel key={label}><PanelContent className="py-4"><div className="text-xs font-medium uppercase tracking-wide text-muted-foreground">{label}</div><div className="mt-1 font-mono text-2xl font-semibold">{value}</div></PanelContent></Panel>)}</div>
        {report.failed > 0 && <ErrorAlert>Ошибки обработки: {report.failed}. Подробности доступны в построчном ответе сервера.</ErrorAlert>}
        {mode === 'create' && pendingRows.length > 0 && <Panel><PanelHeader><PanelTitle>PENDING-строки</PanelTitle><PanelDescription>{report.file} · переданы data steward</PanelDescription></PanelHeader><PanelContent className="p-0">
          <Table><TableHeader><TableRow><TableHead>Строка</TableHead><TableHead>Request ID</TableHead><TableHead>Причина</TableHead></TableRow></TableHeader><TableBody>{pendingRows.map(row => <TableRow key={row.request_id}><TableCell className="mono">{row.row}</TableCell><TableCell className="mono">{row.request_id}</TableCell><TableCell>{row.errors?.join('; ')}</TableCell></TableRow>)}</TableBody></Table>
        </PanelContent></Panel>}
        <Panel><PanelHeader><PanelTitle>REJECTED-строки</PanelTitle><PanelDescription>{report.file} · причины отклонения валидации</PanelDescription></PanelHeader><PanelContent className="p-0">
          {!rejectedRows.length ? <div className="p-4"><Empty>Отклонённых строк нет</Empty></div> : <Table><TableHeader><TableRow><TableHead>Строка</TableHead><TableHead>Request ID</TableHead><TableHead>Golden key</TableHead><TableHead>Причины</TableHead></TableRow></TableHeader><TableBody>{rejectedRows.map(row => <TableRow key={row.request_id}><TableCell className="mono">{row.row}</TableCell><TableCell className="mono">{row.request_id}</TableCell><TableCell className="mono">{row.golden_key || '—'}</TableCell><TableCell className="text-red-800">{row.errors?.join('; ')}</TableCell></TableRow>)}</TableBody></Table>}
        </PanelContent></Panel>
      </>}
    </div></>
}
