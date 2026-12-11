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

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

export function ImportPage() {
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const [entity, setEntity] = useState('')
  const [sourceSystem, setSourceSystem] = useState('legacy')
  const [file, setFile] = useState<File | null>(null)
  const [formError, setFormError] = useState('')
  const [report, setReport] = useState<CsvReport | null>(null)
  useEffect(() => {
    if (activeEntities.length) setEntity(value => activeEntities.some(item => item.code === value) ? value : activeEntities[0].code)
  }, [activeEntities])
  const importCsv = useMutation({
    mutationFn: () => api.importCsv(file!, sourceSystem, entity),
    onSuccess: data => { setReport(data); setFormError('') },
    onError: error => { setFormError(errorText(error)); setReport(null) },
  })
  function submit(event: FormEvent) {
    event.preventDefault(); setFormError(''); setReport(null)
    if (!entity || !sourceSystem.trim()) return setFormError('Выберите сущность и укажите source system')
    if (!file) return setFormError('Выберите CSV-файл')
    if (!file.name.toLowerCase().endsWith('.csv')) return setFormError('Файл должен иметь расширение .csv')
    importCsv.mutate()
  }
  const created = report?.rows.filter(row => row.result === 'OK_NEW').length || 0
  const existing = report?.rows.filter(row => row.result === 'OK_EXISTING').length || 0
  const rejectedRows = report?.rows.filter(row => row.result === 'REJECTED') || []
  return <><PageHeader title="Импорт CSV" description="Adoption-реплей через create-request с идемпотентностью «файл:строка»" />
    <div className="space-y-5 p-6">
      <Panel><PanelHeader><PanelTitle>Загрузка файла</PanelTitle><PanelDescription>Первая строка CSV должна содержать коды атрибутов.</PanelDescription></PanelHeader><PanelContent><form onSubmit={submit} className="grid grid-cols-[240px_240px_1fr_auto] items-end gap-3">
        <div><Label htmlFor="import-entity">Сущность</Label><Select id="import-entity" value={entity} onChange={e => setEntity(e.target.value)}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
        <div><Label htmlFor="import-source">Source system</Label><Input id="import-source" value={sourceSystem} onChange={e => setSourceSystem(e.target.value)} /></div>
        <div><Label htmlFor="csv-file">CSV-файл</Label><Input id="csv-file" type="file" accept=".csv,text/csv" onChange={e => setFile(e.target.files?.[0] || null)} className="px-2 py-1.5" /></div>
        <Button type="submit" disabled={importCsv.isPending}><Upload className="h-4 w-4" />{importCsv.isPending ? 'Импорт…' : 'Импортировать'}</Button>
      </form>{formError && <ErrorAlert className="mt-4">{formError}</ErrorAlert>}</PanelContent></Panel>
      {report && <>
        <div className="grid grid-cols-4 gap-3">{[['Всего строк', report.total], ['Создано', created], ['Уже существует', existing], ['Отклонено', report.rejected]].map(([label, value]) => <Panel key={label}><PanelContent className="py-4"><div className="text-xs font-medium uppercase tracking-wide text-muted-foreground">{label}</div><div className="mt-1 font-mono text-2xl font-semibold">{value}</div></PanelContent></Panel>)}</div>
        {report.failed > 0 && <ErrorAlert>Ошибки обработки: {report.failed}. Подробности доступны в построчном ответе сервера.</ErrorAlert>}
        <Panel><PanelHeader><PanelTitle>REJECTED-строки</PanelTitle><PanelDescription>{report.file} · причины отклонения валидации</PanelDescription></PanelHeader><PanelContent className="p-0">
          {!rejectedRows.length ? <div className="p-4"><Empty>Отклонённых строк нет</Empty></div> : <Table><TableHeader><TableRow><TableHead>Строка</TableHead><TableHead>Source request ID</TableHead><TableHead>Причины</TableHead></TableRow></TableHeader><TableBody>{rejectedRows.map(row => <TableRow key={row.source_request_id}><TableCell className="mono">{row.row}</TableCell><TableCell className="mono">{row.source_request_id}</TableCell><TableCell className="text-red-800">{row.errors?.join('; ')}</TableCell></TableRow>)}</TableBody></Table>}
        </PanelContent></Panel>
      </>}
    </div></>
}
