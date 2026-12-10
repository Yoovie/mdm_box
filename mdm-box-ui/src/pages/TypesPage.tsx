import { useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Plus } from 'lucide-react'
import { api, type EnumType, type SharedType } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input, Label, Textarea } from '@/components/ui/input'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { Panel, PanelContent, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

const primitives = [
  { code: 'string', name: 'Строка', description: 'Текстовое значение', example: '"ООО Ромашка"' },
  { code: 'integer', name: 'Целое число', description: 'Целое число без дробной части', example: '42' },
  { code: 'decimal', name: 'Число', description: 'Число с дробной частью', example: '12345.67' },
  { code: 'boolean', name: 'Логический', description: 'Да/нет', example: 'true' },
  { code: 'date', name: 'Дата', description: 'Календарная дата', example: '2026-12-10' },
  { code: 'timestamp', name: 'Дата и время', description: 'Дата и время с часовым поясом', example: '2026-12-10T12:30:00+03:00' },
]

function parseFields(value: string) {
  try {
    const parsed: unknown = JSON.parse(value)
    if (!Array.isArray(parsed)) return { count: null, fields: [] as string[], error: 'Поля должны быть JSON-массивом' }
    const fields = parsed.map((field, index) => {
      if (!field || typeof field !== 'object' || Array.isArray(field)) return `поле ${index + 1}`
      const item = field as Record<string, unknown>
      const code = typeof item.code === 'string' && item.code ? item.code : `поле ${index + 1}`
      const dataType = typeof item.data_type === 'string' && item.data_type ? item.data_type : 'тип не указан'
      return `${code}: ${dataType}`
    })
    return { count: parsed.length, fields, error: null }
  } catch {
    return { count: null, fields: [] as string[], error: 'Некорректный JSON полей' }
  }
}

export function TypesPage() {
  const queryClient = useQueryClient()
  const types = useQuery({ queryKey: ['shared-types'], queryFn: api.sharedTypes })
  const enums = useQuery({ queryKey: ['enum-types'], queryFn: api.enumTypes })
  const [showCreate, setShowCreate] = useState(false)
  const [showEnumCreate, setShowEnumCreate] = useState(false)
  const [form, setForm] = useState({ code: '', name: '', fields: '[\n  {"code": "field", "name": "Поле", "data_type": "string", "required": false}\n]' })
  const [enumForm, setEnumForm] = useState({ code: '', name: '', options: '' })
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')

  const createType = useMutation({
    mutationFn: () => api.createSharedType({ code: form.code, name: form.name, fields: JSON.parse(form.fields) }),
    onSuccess: () => { setNotice(`Тип ${form.code} создан`); setError(''); setShowCreate(false); setForm({ code: '', name: '', fields: '[\n  {"code": "field", "name": "Поле", "data_type": "string", "required": false}\n]' }); void queryClient.invalidateQueries({ queryKey: ['shared-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const createEnum = useMutation({
    mutationFn: () => api.createEnumType({ code: enumForm.code, name: enumForm.name, options: enumForm.options.split(/[\n,]+/).map(v => v.trim()).filter(Boolean) }),
    onSuccess: () => { setNotice(`Перечисление ${enumForm.code} создано`); setError(''); setShowEnumCreate(false); setEnumForm({ code: '', name: '', options: '' }); void queryClient.invalidateQueries({ queryKey: ['enum-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })

  function submit(event: FormEvent) {
    event.preventDefault(); setError(''); setNotice('')
    if (!/^[a-z][a-z0-9_]{0,49}$/.test(form.code)) return setError('Код: строчные латинские буквы, цифры и подчёркивания')
    if (!form.name.trim()) return setError('Укажите название типа')
    try {
      const parsed = JSON.parse(form.fields)
      if (!Array.isArray(parsed) || parsed.length === 0) return setError('Поля должны быть непустым JSON-массивом')
    } catch { return setError('Поля: некорректный JSON') }
    createType.mutate()
  }
  function submitEnum(event: FormEvent) {
    event.preventDefault(); setError(''); setNotice('')
    if (!/^[a-z][a-z0-9_]{0,49}$/.test(enumForm.code)) return setError('Код перечисления: строчные латинские буквы, цифры и подчёркивания')
    if (!enumForm.name.trim()) return setError('Укажите название перечисления')
    const options = enumForm.options.split(/[\n,]+/).map(v => v.trim()).filter(Boolean)
    if (!options.length) return setError('Добавьте хотя бы один вариант')
    if (new Set(options).size !== options.length) return setError('Варианты перечисления не должны повторяться')
    createEnum.mutate()
  }

  return <><PageHeader title="Типы данных" description="Типы данных, используемые в метамодели" />
    <div className="space-y-6 p-6">
      {error && <ErrorAlert>{error}</ErrorAlert>}{notice && <SuccessAlert>{notice}</SuccessAlert>}

      <Panel>
        <PanelHeader className="pb-3">
          <div className="flex items-center justify-between gap-3">
            <PanelTitle>Примитивные</PanelTitle>
            <Badge variant="secondary">{primitives.length}</Badge>
          </div>
        </PanelHeader>
        <PanelContent className="p-0">
          <Table>
            <TableHeader><TableRow><TableHead>Код</TableHead><TableHead>Название</TableHead><TableHead>Описание</TableHead><TableHead>Пример</TableHead></TableRow></TableHeader>
            <TableBody>{primitives.map(t => <TableRow key={t.code}>
              <TableCell className="mono text-sm font-medium">{t.code}</TableCell>
              <TableCell>{t.name}</TableCell>
              <TableCell className="text-muted-foreground">{t.description}</TableCell>
              <TableCell className="mono text-xs text-muted-foreground">{t.example}</TableCell>
            </TableRow>)}</TableBody>
          </Table>
        </PanelContent>
      </Panel>

      <Panel>
        <PanelHeader className="pb-3">
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-3"><PanelTitle>Перечисления (enum)</PanelTitle><Badge variant="secondary">{enums.data?.length ?? 0}</Badge></div>
            <Button size="sm" variant="outline" onClick={() => { setShowEnumCreate(!showEnumCreate); setError(''); setNotice('') }}><Plus className="h-4 w-4" />{showEnumCreate ? 'Скрыть форму' : 'Новое перечисление'}</Button>
          </div>
        </PanelHeader>
        <PanelContent className="space-y-4">
          {showEnumCreate && <form onSubmit={submitEnum} className="rounded-lg border bg-slate-50/70 p-4 space-y-4">
            <div className="grid gap-4 md:grid-cols-2">
              <div className="space-y-1.5"><Label htmlFor="enum-code">Код</Label><Input id="enum-code" value={enumForm.code} onChange={e => setEnumForm({ ...enumForm, code: e.target.value })} placeholder="legal_entity_status" /></div>
              <div className="space-y-1.5"><Label htmlFor="enum-name">Название</Label><Input id="enum-name" value={enumForm.name} onChange={e => setEnumForm({ ...enumForm, name: e.target.value })} placeholder="Статус юридического лица" /></div>
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="enum-options">Варианты</Label>
              <Textarea id="enum-options" className="min-h-[100px] font-mono text-xs leading-5" value={enumForm.options} onChange={e => setEnumForm({ ...enumForm, options: e.target.value })} placeholder={"active\narchived"} />
              <p className="text-xs text-muted-foreground">Один вариант на строку или через запятую.</p>
            </div>
            <div className="flex gap-2"><Button type="button" variant="outline" onClick={() => setShowEnumCreate(false)}>Отмена</Button><Button type="submit" disabled={createEnum.isPending}>{createEnum.isPending ? 'Сохранение…' : 'Сохранить'}</Button></div>
          </form>}

          {enums.isLoading ? <Loading label="Загрузка перечислений…" /> : enums.error ? <ErrorAlert>{errorText(enums.error)}</ErrorAlert> : !enums.data?.length ? <Empty>Перечисления не найдены</Empty> :
            <div className="overflow-hidden rounded-md border">
              <Table>
                <TableHeader><TableRow><TableHead className="w-[260px]">Код</TableHead><TableHead className="w-[260px]">Название</TableHead><TableHead>Варианты</TableHead></TableRow></TableHeader>
                <TableBody>{enums.data.map((type: EnumType) => <TableRow key={type.code}>
                  <TableCell className="mono text-sm font-medium">{type.code}</TableCell>
                  <TableCell>{type.name}</TableCell>
                  <TableCell><div className="flex flex-wrap gap-1.5">{type.options.map((option, index) => <span key={`${index}-${option}`} className="rounded-md border bg-slate-50 px-2 py-0.5 text-xs text-slate-700">{option}</span>)}</div></TableCell>
                </TableRow>)}</TableBody>
              </Table>
            </div>}
        </PanelContent>
      </Panel>

      <Panel>
        <PanelHeader className="pb-3">
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-3"><PanelTitle>Структурированные</PanelTitle><Badge variant="secondary">{types.data?.length ?? 0}</Badge></div>
            <Button size="sm" variant="outline" onClick={() => { setShowCreate(!showCreate); setError(''); setNotice('') }}><Plus className="h-4 w-4" />{showCreate ? 'Скрыть форму' : 'Новый тип'}</Button>
          </div>
        </PanelHeader>
        <PanelContent className="space-y-4">
          {showCreate && <form onSubmit={submit} className="rounded-lg border bg-slate-50/70 p-4 space-y-4">
            <div className="grid gap-4 md:grid-cols-2">
              <div className="space-y-1.5"><Label htmlFor="type-code">Код</Label><Input id="type-code" value={form.code} onChange={e => setForm({ ...form, code: e.target.value })} placeholder="address" /></div>
              <div className="space-y-1.5"><Label htmlFor="type-name">Название</Label><Input id="type-name" value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} placeholder="Адрес" /></div>
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="type-fields">Поля (JSON)</Label>
              <Textarea id="type-fields" className="min-h-[140px] font-mono text-xs leading-5" value={form.fields} onChange={e => setForm({ ...form, fields: e.target.value })} />
              <p className="text-xs text-muted-foreground">Массив объектов: <span className="mono">code</span>, <span className="mono">name</span>, <span className="mono">data_type</span>, <span className="mono">required</span>. Для перечисления: <span className="mono">data_type: "enum"</span> и <span className="mono">enum_type: "код_перечисления"</span> (или просто <span className="mono">data_type: "код_перечисления"</span>).</p>
            </div>
            <div className="flex gap-2"><Button type="button" variant="outline" onClick={() => setShowCreate(false)}>Отмена</Button><Button type="submit" disabled={createType.isPending}>{createType.isPending ? 'Сохранение…' : 'Сохранить'}</Button></div>
          </form>}

          {types.isLoading ? <Loading label="Загрузка типов данных…" /> : types.error ? <ErrorAlert>{errorText(types.error)}</ErrorAlert> : !types.data?.length ? <Empty>Структурированные типы не найдены</Empty> :
            <div className="overflow-hidden rounded-md border">
              <Table>
                <TableHeader><TableRow><TableHead className="w-[220px]">Код</TableHead><TableHead className="w-[220px]">Название</TableHead><TableHead className="w-[90px]">Поля</TableHead><TableHead>Состав</TableHead></TableRow></TableHeader>
                <TableBody>{types.data.map((type: SharedType) => {
                  const parsed = parseFields(type.fields)
                  return <TableRow key={type.code}>
                    <TableCell className="mono text-sm font-medium">{type.code}</TableCell>
                    <TableCell>{type.name}</TableCell>
                    <TableCell className="text-muted-foreground">{parsed.count ?? '—'}</TableCell>
                    <TableCell>
                      {parsed.error ? <span className="text-xs text-red-700">{parsed.error}</span> : parsed.fields.length ? <div className="flex flex-wrap gap-1.5">{parsed.fields.map((field, index) => <span key={`${index}-${field}`} className="mono rounded-md border bg-slate-50 px-2 py-0.5 text-xs text-slate-700">{field}</span>)}</div> : <span className="text-xs text-muted-foreground">Поля не описаны</span>}
                    </TableCell>
                  </TableRow>
                })}</TableBody>
              </Table>
            </div>}
        </PanelContent>
      </Panel>
    </div>
  </>
}
