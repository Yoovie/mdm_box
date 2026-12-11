import { useEffect, useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { api, type CreateResult } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Input, Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Badge } from '@/components/ui/badge'
import { ErrorAlert } from '@/components/ui/alert'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
const resultStyles = { OK_NEW: 'success', OK_EXISTING: 'warning', REJECTED: 'destructive' } as const

export function CreateRequestPage() {
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const [form, setForm] = useState({ sourceSystem: 'ui', requestId: `ui-${Date.now()}`, entity: '' })
  const [attributes, setAttributes] = useState('{\n  "inn": "7707083893",\n  "name_full": "ООО Ромашка"\n}')
  const [formError, setFormError] = useState('')
  const [result, setResult] = useState<CreateResult | null>(null)
  useEffect(() => { if (activeEntities.length) setForm(value => activeEntities.some(item => item.code === value.entity) ? value : { ...value, entity: activeEntities[0].code }) }, [activeEntities])
  const create = useMutation({ mutationFn: api.createRequest, onSuccess: data => { setResult(data); setFormError('') }, onError: error => { setFormError(errorText(error)); setResult(null) } })

  function submit(event: FormEvent) {
    event.preventDefault(); setFormError(''); setResult(null)
    if (!form.sourceSystem.trim() || !form.requestId.trim() || !form.entity) return setFormError('Заполните source system, request ID и сущность')
    let parsed: Record<string, unknown>
    try {
      parsed = JSON.parse(attributes) as Record<string, unknown>
      if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error()
    } catch { return setFormError('Attributes должен быть корректным JSON-объектом') }
    create.mutate({ source_system: form.sourceSystem, source_request_id: form.requestId, entity_code: form.entity, attributes: parsed })
  }

  return <><PageHeader title="Create-request" description="Search-before-create с идемпотентностью по source_request_id" />
    <div className="grid grid-cols-[minmax(0,1fr)_380px] gap-5 p-6">
      <Panel><PanelHeader><PanelTitle>Параметры запроса</PanelTitle><PanelDescription>Повтор с тем же request ID вернёт сохранённый результат.</PanelDescription></PanelHeader><PanelContent><form onSubmit={submit} className="space-y-4">
        <div className="grid grid-cols-2 gap-3"><div><Label htmlFor="create-source">Source system</Label><Input id="create-source" value={form.sourceSystem} onChange={e => setForm({ ...form, sourceSystem: e.target.value })} /></div><div><Label htmlFor="create-entity">Сущность</Label><Select id="create-entity" value={form.entity} onChange={e => setForm({ ...form, entity: e.target.value })}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div></div>
        <div><Label htmlFor="create-request-id">Source request ID</Label><Input id="create-request-id" className="mono" value={form.requestId} onChange={e => setForm({ ...form, requestId: e.target.value })} /></div>
        <div><Label htmlFor="create-attributes">Attributes JSON</Label><Textarea id="create-attributes" className="min-h-64" value={attributes} onChange={e => setAttributes(e.target.value)} /></div>
        {formError && <ErrorAlert>{formError}</ErrorAlert>}
        <div className="flex justify-between"><Button type="button" variant="outline" onClick={() => { setForm({ ...form, requestId: `ui-${Date.now()}` }); setResult(null) }}>Новый request ID</Button><Button type="submit" disabled={create.isPending}>{create.isPending ? 'Выполнение…' : 'Выполнить create-request'}</Button></div>
      </form></PanelContent></Panel>
      <Panel><PanelHeader><PanelTitle>Результат</PanelTitle><PanelDescription>Ответ MDM без промежуточных преобразований.</PanelDescription></PanelHeader><PanelContent>
        {!result ? <div className="rounded-md border border-dashed px-4 py-10 text-center text-sm text-muted-foreground">Запрос ещё не выполнен</div> : <div className="space-y-4"><Badge variant={resultStyles[result.result]} className="px-3 py-1.5 text-sm">{result.result}</Badge>
          {result.golden_key && <div><div className="form-label">Golden key</div><div className="rounded-md border bg-slate-50 p-3 font-mono text-lg font-semibold">{result.golden_key}</div></div>}
          {result.errors && result.errors.length > 0 && <div><div className="form-label">Ошибки валидации</div><ul className="space-y-2 rounded-md border border-red-200 bg-red-50 p-3 text-sm text-red-800">{result.errors.map((error, index) => <li key={index}>• {error}</li>)}</ul></div>}
        </div>}
      </PanelContent></Panel>
    </div></>
}
