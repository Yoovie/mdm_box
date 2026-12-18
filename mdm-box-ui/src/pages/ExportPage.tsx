import { type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Download } from 'lucide-react'
import { api } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { usePageState } from '@/lib/pageState'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

export function ExportPage() {
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const [entity, setEntity] = usePageState('export.entity', '')
  const [status, setStatus] = usePageState('export.status', '')
  const [mode, setMode] = usePageState<'current' | 'versions'>('export.mode', 'current')
  const [keys, setKeys] = usePageState('export.keys', '')
  const [formError, setFormError] = usePageState('export.formError', '')
  const [result, setResult] = usePageState('export.result', '')
  const selectedEntity = entity || activeEntities[0]?.code || ''
  const download = useMutation({
    mutationFn: () => api.exportCsv(selectedEntity, {
      status: status || undefined,
      mode,
      golden_keys: keys.split(/[\s,;]+/).map(key => key.trim()).filter(Boolean),
    }),
    onSuccess: file => {
      const url = URL.createObjectURL(file.blob)
      const link = document.createElement('a')
      link.href = url
      link.download = file.filename
      link.click()
      window.setTimeout(() => URL.revokeObjectURL(url), 1000)
      setResult(`Файл ${file.filename}: строк ${file.rows}`)
      setFormError('')
    },
    onError: error => { setFormError(errorText(error)); setResult('') },
  })
  function submit(event: FormEvent) {
    event.preventDefault(); setFormError(''); setResult('')
    if (!selectedEntity) return setFormError('Выберите сущность')
    download.mutate()
  }
  return <><PageHeader title="Экспорт" description="CSV: текущие записи или все версии строками, с фильтром по статусу" />
    <div className="space-y-5 p-6">
      <Panel><PanelHeader><PanelTitle>Параметры выгрузки</PanelTitle><PanelDescription>Маскированные атрибуты выгружаются как «***» — полные значения остаются только в БД и outbox.</PanelDescription></PanelHeader><PanelContent>
        {entities.isLoading ? <Loading label="Загрузка сущностей…" /> : <form onSubmit={submit} className="space-y-3">
          <div className="grid grid-cols-[260px_220px_260px_auto] items-end gap-3">
            <div><Label htmlFor="export-entity">Сущность</Label><Select id="export-entity" value={selectedEntity} onChange={e => setEntity(e.target.value)}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
            <div><Label htmlFor="export-status">Статус записи</Label><Select id="export-status" value={status} onChange={e => setStatus(e.target.value)}><option value="">Все статусы</option><option value="active">active</option><option value="archived">archived</option><option value="merged_away">merged_away</option></Select></div>
            <div><Label htmlFor="export-mode">Что выгружать</Label><Select id="export-mode" value={mode} onChange={e => setMode(e.target.value as 'current' | 'versions')}><option value="current">Текущие записи</option><option value="versions">Все версии строками</option></Select></div>
            <Button type="submit" disabled={download.isPending || !selectedEntity}><Download className="h-4 w-4" />{download.isPending ? 'Выгрузка…' : 'Скачать CSV'}</Button>
          </div>
          <div><Label htmlFor="export-keys">Отдельные записи по golden key (необязательно)</Label><Textarea id="export-keys" className="min-h-24 font-mono text-xs" value={keys} onChange={e => setKeys(e.target.value)} placeholder="LE-000001, LE-000002&#10;или каждый ключ с новой строки" /></div>
          <p className="text-xs text-muted-foreground">Если список заполнен, выгружаются только эти записи; фильтр статуса применяется и к ним. Версии идут строками с автором, причиной изменения и valid-time.</p>
        </form>}
        {formError && <ErrorAlert className="mt-4">{formError}</ErrorAlert>}
        {result && <SuccessAlert className="mt-4">{result}</SuccessAlert>}
      </PanelContent></Panel>
    </div></>
}
