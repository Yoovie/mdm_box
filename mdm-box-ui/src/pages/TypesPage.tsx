import { type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Archive, ArchiveRestore, Pencil, Plus, Trash2 } from 'lucide-react'
import { api, type EnumType, type ComposedType } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input, Label, Textarea } from '@/components/ui/input'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { Panel, PanelContent, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { usePageState } from '@/lib/pageState'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }

const primitives = [
  { code: 'string', description: 'Текстовое значение', example: '"ООО Ромашка"' },
  { code: 'integer', description: 'Целое число без дробной части', example: '42' },
  { code: 'decimal', description: 'Число с дробной частью', example: '12345.67' },
  { code: 'boolean', description: 'Логический (да/нет)', example: 'true' },
  { code: 'date', description: 'Календарная дата', example: '2026-12-10' },
  { code: 'timestamp', description: 'Дата и время ISO-8601 (локальное или с часовым поясом)', example: '2026-12-10T12:30:00+03:00' },
]

function parseFields(value: string) {
  try {
    const parsed: unknown = JSON.parse(value)
    if (!Array.isArray(parsed)) return { fields: [] as string[], error: 'Поля должны быть JSON-массивом' }
    const fields = parsed.map((field, index) => {
      if (!field || typeof field !== 'object' || Array.isArray(field)) return `поле ${index + 1}`
      const item = field as Record<string, unknown>
      const code = typeof item.code === 'string' && item.code ? item.code : `поле ${index + 1}`
      const rawType = typeof item.data_type === 'string' && item.data_type ? item.data_type : 'тип не указан'
      const enumType = typeof item.enum_type === 'string' ? item.enum_type : ''
      const composedType = typeof item.composed_type === 'string' ? item.composed_type : ''
      const dataType = rawType === 'enum' && enumType ? enumType : rawType === 'composed' && composedType ? composedType : rawType
      const multiple = item.multiple === true
      return `${code}: ${dataType}${multiple ? '[]' : ''}`
    })
    return { fields, error: null }
  } catch {
    return { fields: [] as string[], error: 'Некорректный JSON полей' }
  }
}

const defaultFields = `[
  {"code": "name", "name": "Название", "data_type": "string", "required": false, "multiple": false},
  {"code": "values", "name": "Значения", "data_type": "decimal", "required": false, "multiple": true}
]`

const fieldKeyOrder = [
  'code', 'name', 'data_type', 'required', 'multiple',
  'enum_type', 'enum_options', 'composed_type', 'validation', 'personal_data',
]

function inlineJson(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(inlineJson).join(', ')}]`
  if (value && typeof value === 'object') {
    const entries = Object.entries(value as Record<string, unknown>)
    return `{${entries.map(([key, item]) => `${JSON.stringify(key)}: ${inlineJson(item)}`).join(', ')}}`
  }
  return JSON.stringify(value)
}

/** Приводит поля типа к тому же виду, что и заготовка при создании: один объект — одна строка. */
function formatFields(value: string) {
  try {
    const parsed: unknown = JSON.parse(value)
    if (!Array.isArray(parsed)) return value
    const lines = parsed.map(item => {
      if (!item || typeof item !== 'object' || Array.isArray(item)) return inlineJson(item)
      const source = item as Record<string, unknown>
      const ordered: Record<string, unknown> = {}
      for (const key of fieldKeyOrder) if (key in source) ordered[key] = source[key]
      for (const key of Object.keys(source)) if (!(key in ordered)) ordered[key] = source[key]
      return inlineJson(ordered)
    })
    return `[\n  ${lines.join(',\n  ')}\n]`
  } catch {
    return value
  }
}

export function TypesPage() {
  const queryClient = useQueryClient()
  const types = useQuery({ queryKey: ['composed-types'], queryFn: api.composedTypes })
  const enums = useQuery({ queryKey: ['enum-types'], queryFn: api.enumTypes })
  const [showCreate, setShowCreate] = usePageState('types.showCreate', false)
  const [showEnumCreate, setShowEnumCreate] = usePageState('types.showEnumCreate', false)
  const [editingType, setEditingType] = usePageState<string | null>('types.editingType', null)
  const [editingEnum, setEditingEnum] = usePageState<string | null>('types.editingEnum', null)
  const [form, setForm] = usePageState('types.form', { code: '', name: '', fields: defaultFields })
  const [enumForm, setEnumForm] = usePageState('types.enumForm', { code: '', name: '', options: '' })
  const [error, setError] = usePageState('types.error', '')
  const [notice, setNotice] = usePageState('types.notice', '')

  const createType = useMutation({
    mutationFn: () => api.createComposedType({ code: form.code, name: form.name, fields: JSON.parse(form.fields) }),
    onSuccess: () => { setNotice(`Тип ${form.code} создан`); setError(''); setShowCreate(false); setEditingType(null); setForm({ code: '', name: '', fields: defaultFields }); void queryClient.invalidateQueries({ queryKey: ['composed-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const updateType = useMutation({
    mutationFn: () => api.updateComposedType(editingType!, { code: form.code, name: form.name, fields: JSON.parse(form.fields) }),
    onSuccess: () => { setNotice(`Тип ${form.code} сохранён`); setError(''); setShowCreate(false); setEditingType(null); setForm({ code: '', name: '', fields: defaultFields }); void queryClient.invalidateQueries({ queryKey: ['composed-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const deleteType = useMutation({
    mutationFn: (code: string) => api.deleteComposedType(code),
    onSuccess: (_, code) => { setNotice(`Тип ${code} удалён`); setError(''); void queryClient.invalidateQueries({ queryKey: ['composed-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const archiveType = useMutation({
    mutationFn: async ({ code, archived }: { code: string; archived: boolean }) => { if (archived) await api.unarchiveComposedType(code); else await api.archiveComposedType(code); return { code, archived } },
    onSuccess: (_, v) => { setNotice(`Тип ${v.code} ${v.archived ? 'восстановлен' : 'заархивирован'}`); setError(''); void queryClient.invalidateQueries({ queryKey: ['composed-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const createEnum = useMutation({
    mutationFn: () => api.createEnumType({ code: enumForm.code, name: enumForm.name, options: enumForm.options.split(/[\n,]+/).map(v => v.trim()).filter(Boolean) }),
    onSuccess: () => { setNotice(`Перечисление ${enumForm.code} создано`); setError(''); setShowEnumCreate(false); setEditingEnum(null); setEnumForm({ code: '', name: '', options: '' }); void queryClient.invalidateQueries({ queryKey: ['enum-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const updateEnum = useMutation({
    mutationFn: () => api.updateEnumType(editingEnum!, { code: enumForm.code, name: enumForm.name, options: enumForm.options.split(/[\n,]+/).map(v => v.trim()).filter(Boolean) }),
    onSuccess: () => { setNotice(`Перечисление ${enumForm.code} сохранено`); setError(''); setShowEnumCreate(false); setEditingEnum(null); setEnumForm({ code: '', name: '', options: '' }); void queryClient.invalidateQueries({ queryKey: ['enum-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const deleteEnum = useMutation({
    mutationFn: (code: string) => api.deleteEnumType(code),
    onSuccess: (_, code) => { setNotice(`Перечисление ${code} удалено`); setError(''); void queryClient.invalidateQueries({ queryKey: ['enum-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })
  const archiveEnum = useMutation({
    mutationFn: async ({ code, archived }: { code: string; archived: boolean }) => { if (archived) await api.unarchiveEnumType(code); else await api.archiveEnumType(code); return { code, archived } },
    onSuccess: (_, v) => { setNotice(`Перечисление ${v.code} ${v.archived ? 'восстановлено' : 'заархивировано'}`); setError(''); void queryClient.invalidateQueries({ queryKey: ['enum-types'] }) },
    onError: (e: unknown) => { setError(errorText(e)); setNotice('') },
  })

  function startEditEnum(type: EnumType) {
    setError(''); setNotice(''); setEditingEnum(type.code); setShowEnumCreate(true)
    setEnumForm({ code: type.code, name: type.name, options: type.options.join('\n') })
  }
  function startEditType(type: ComposedType) {
    setError(''); setNotice(''); setEditingType(type.code); setShowCreate(true)
    setForm({ code: type.code, name: type.name, fields: formatFields(type.fields) })
  }
  function cancelEnumForm() { setShowEnumCreate(false); setEditingEnum(null); setEnumForm({ code: '', name: '', options: '' }) }
  function cancelTypeForm() { setShowCreate(false); setEditingType(null); setForm({ code: '', name: '', fields: defaultFields }) }

  function submit(event: FormEvent) {
    event.preventDefault(); setError(''); setNotice('')
    if (!/^[a-z][a-z0-9_]{0,49}$/.test(form.code)) return setError('Код: строчные латинские буквы, цифры и подчёркивания')
    if (!form.name.trim()) return setError('Укажите название типа')
    try {
      const parsed = JSON.parse(form.fields)
      if (!Array.isArray(parsed) || parsed.length === 0) return setError('Поля должны быть непустым JSON-массивом')
    } catch { return setError('Поля: некорректный JSON') }
    if (editingType) updateType.mutate(); else createType.mutate()
  }
  function submitEnum(event: FormEvent) {
    event.preventDefault(); setError(''); setNotice('')
    if (!/^[a-z][a-z0-9_]{0,49}$/.test(enumForm.code)) return setError('Код перечисления: строчные латинские буквы, цифры и подчёркивания')
    if (!enumForm.name.trim()) return setError('Укажите название перечисления')
    const options = enumForm.options.split(/[\n,]+/).map(v => v.trim()).filter(Boolean)
    if (!options.length) return setError('Добавьте хотя бы один вариант')
    if (new Set(options).size !== options.length) return setError('Варианты перечисления не должны повторяться')
    if (editingEnum) updateEnum.mutate(); else createEnum.mutate()
  }

  const colCode = 'w-[260px]'
  const colDesc = 'w-[360px]'

  return <><PageHeader title="Типы данных" description="Типы данных, используемые в метамодели" />
    <div className="space-y-6 p-6">
      {error && <ErrorAlert>{error}</ErrorAlert>}{notice && <SuccessAlert>{notice}</SuccessAlert>}

      <Panel>
        <PanelHeader className="pb-3">
          <div className="flex items-center gap-3">
            <PanelTitle>Примитивные</PanelTitle>
            <Badge variant="secondary">{primitives.length}</Badge>
          </div>
        </PanelHeader>
        <PanelContent className="p-0">
          <Table className="table-fixed">
            <TableHeader><TableRow><TableHead className={colCode}>Код</TableHead><TableHead className={colDesc}>Описание</TableHead><TableHead>Пример</TableHead></TableRow></TableHeader>
            <TableBody>{primitives.map(t => <TableRow key={t.code}>
              <TableCell className="mono text-sm font-medium">{t.code}</TableCell>
              <TableCell className="text-muted-foreground">{t.description}</TableCell>
              <TableCell className="mono text-xs text-muted-foreground">{t.example}</TableCell>
            </TableRow>)}</TableBody>
          </Table>
        </PanelContent>
      </Panel>

      <Panel>
        <PanelHeader className="pb-3">
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-3"><PanelTitle>Перечисления</PanelTitle><Badge variant="secondary">{enums.data?.length ?? 0}</Badge></div>
            <Button size="sm" variant="outline" onClick={() => { if (showEnumCreate && !editingEnum) { cancelEnumForm() } else { setShowEnumCreate(!showEnumCreate); setEditingEnum(null); setEnumForm({ code: '', name: '', options: '' }); setError(''); setNotice('') } }}><Plus className="h-4 w-4" />{showEnumCreate && !editingEnum ? 'Скрыть форму' : 'Новое перечисление'}</Button>
          </div>
        </PanelHeader>
        <PanelContent className="p-0">
          {showEnumCreate && <form onSubmit={submitEnum} className="border-b bg-slate-50/50 p-4 space-y-4">
            <div className="grid gap-4 md:grid-cols-2">
              <div className="space-y-1.5"><Label htmlFor="enum-code">Код</Label><Input id="enum-code" value={enumForm.code} disabled={!!editingEnum} onChange={e => setEnumForm({ ...enumForm, code: e.target.value })} placeholder="legal_entity_status" /></div>
              <div className="space-y-1.5"><Label htmlFor="enum-name">Описание</Label><Input id="enum-name" value={enumForm.name} onChange={e => setEnumForm({ ...enumForm, name: e.target.value })} placeholder="Статус юридического лица" /></div>
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="enum-options">Варианты</Label>
              <Textarea id="enum-options" className="min-h-[100px] font-mono text-xs leading-5" value={enumForm.options} onChange={e => setEnumForm({ ...enumForm, options: e.target.value })} placeholder={"active\narchived"} />
              <p className="text-xs text-muted-foreground">Один вариант на строку или через запятую.</p>
            </div>
            <div className="flex gap-2"><Button type="button" variant="outline" onClick={cancelEnumForm}>Отмена</Button><Button type="submit" disabled={createEnum.isPending || updateEnum.isPending}>{(createEnum.isPending || updateEnum.isPending) ? 'Сохранение…' : 'Сохранить'}</Button></div>
          </form>}

          {enums.isLoading ? <div className="p-4"><Loading label="Загрузка перечислений…" /></div> : enums.error ? <div className="p-4"><ErrorAlert>{errorText(enums.error)}</ErrorAlert></div> : !enums.data?.length ? <Empty>Перечисления не найдены</Empty> :
            <Table className="table-fixed">
              <TableHeader><TableRow><TableHead className={colCode}>Код</TableHead><TableHead className={colDesc}>Описание</TableHead><TableHead>Варианты</TableHead><TableHead className="w-[150px] text-right">Действия</TableHead></TableRow></TableHeader>
              <TableBody>{enums.data.map((type: EnumType) => { const archived = type.status === 'archived'; return <TableRow key={type.code} className={archived ? 'opacity-60' : ''}>
                <TableCell className="mono text-sm font-medium"><div className="flex items-center gap-2">{type.code}{archived && <Badge variant="secondary">архив</Badge>}</div></TableCell>
                <TableCell className="text-muted-foreground">{type.name}</TableCell>
                <TableCell><div className="flex flex-wrap gap-1.5">{type.options.map((option, index) => <span key={`${index}-${option}`} className="rounded-md border bg-slate-50 px-2 py-0.5 text-xs text-slate-700">{option}</span>)}</div></TableCell>
                <TableCell className="text-right"><div className="flex justify-end gap-1">
                  <Button size="sm" variant="ghost" className="h-8 w-8 p-0" title="Редактировать" onClick={() => startEditEnum(type)}><Pencil className="h-4 w-4" /></Button>
                  <Button size="sm" variant="ghost" className="h-8 w-8 p-0" title={archived ? 'Восстановить' : 'Архивировать'} disabled={archiveEnum.isPending} onClick={() => archiveEnum.mutate({ code: type.code, archived })}>{archived ? <ArchiveRestore className="h-4 w-4" /> : <Archive className="h-4 w-4" />}</Button>
                  <Button size="sm" variant="ghost" className="h-8 w-8 p-0 text-red-600 hover:text-red-700" title="Удалить" disabled={deleteEnum.isPending} onClick={() => { if (confirm(`Удалить перечисление ${type.code}?`)) deleteEnum.mutate(type.code) }}><Trash2 className="h-4 w-4" /></Button>
                </div></TableCell>
              </TableRow> })}</TableBody>
            </Table>}
        </PanelContent>
      </Panel>

      <Panel>
        <PanelHeader className="pb-3">
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-3"><PanelTitle>Структурированные</PanelTitle><Badge variant="secondary">{types.data?.length ?? 0}</Badge></div>
            <Button size="sm" variant="outline" onClick={() => { if (showCreate && !editingType) { cancelTypeForm() } else { setShowCreate(!showCreate); setEditingType(null); setForm({ code: '', name: '', fields: defaultFields }); setError(''); setNotice('') } }}><Plus className="h-4 w-4" />{showCreate && !editingType ? 'Скрыть форму' : 'Новый тип'}</Button>
          </div>
        </PanelHeader>
        <PanelContent className="p-0">
          {showCreate && <form onSubmit={submit} className="border-b bg-slate-50/50 p-4 space-y-4">
            <div className="grid gap-4 md:grid-cols-2">
              <div className="space-y-1.5"><Label htmlFor="type-code">Код</Label><Input id="type-code" value={form.code} disabled={!!editingType} onChange={e => setForm({ ...form, code: e.target.value })} placeholder="address" /></div>
              <div className="space-y-1.5"><Label htmlFor="type-name">Описание</Label><Input id="type-name" value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} placeholder="Адрес" /></div>
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="type-fields">Поля (JSON)</Label>
              <Textarea id="type-fields" className="min-h-[140px] font-mono text-xs leading-5" value={form.fields} onChange={e => setForm({ ...form, fields: e.target.value })} />
              <p className="text-xs text-muted-foreground">Массив объектов: <span className="mono">code</span>, <span className="mono">name</span>, <span className="mono">data_type</span>, <span className="mono">required</span>, <span className="mono">multiple</span>. Для перечисления: <span className="mono">data_type: "enum"</span> и <span className="mono">enum_type: "код_перечисления"</span> (или просто <span className="mono">data_type: "код_перечисления"</span>). Для вложенного составного типа: <span className="mono">data_type: "composed"</span> и <span className="mono">composed_type: "код_типа"</span> (или просто <span className="mono">data_type: "код_типа"</span>).</p>
            </div>
            <div className="flex gap-2"><Button type="button" variant="outline" onClick={cancelTypeForm}>Отмена</Button><Button type="submit" disabled={createType.isPending || updateType.isPending}>{(createType.isPending || updateType.isPending) ? 'Сохранение…' : 'Сохранить'}</Button></div>
          </form>}

          {types.isLoading ? <div className="p-4"><Loading label="Загрузка типов данных…" /></div> : types.error ? <div className="p-4"><ErrorAlert>{errorText(types.error)}</ErrorAlert></div> : !types.data?.length ? <Empty>Структурированные типы не найдены</Empty> :
            <Table className="table-fixed">
              <TableHeader><TableRow><TableHead className={colCode}>Код</TableHead><TableHead className={colDesc}>Описание</TableHead><TableHead>Состав</TableHead><TableHead className="w-[150px] text-right">Действия</TableHead></TableRow></TableHeader>
              <TableBody>{types.data.map((type: ComposedType) => {
                const parsed = parseFields(type.fields)
                const archived = type.status === 'archived'
                return <TableRow key={type.code} className={archived ? 'opacity-60' : ''}>
                  <TableCell className="mono text-sm font-medium"><div className="flex items-center gap-2">{type.code}{archived && <Badge variant="secondary">архив</Badge>}</div></TableCell>
                  <TableCell className="text-muted-foreground">{type.name}</TableCell>
                  <TableCell>
                    {parsed.error ? <span className="text-xs text-red-700">{parsed.error}</span> : parsed.fields.length ? <div className="flex flex-wrap gap-1.5">{parsed.fields.map((field, index) => <span key={`${index}-${field}`} className="mono rounded-md border bg-slate-50 px-2 py-0.5 text-xs text-slate-700">{field}</span>)}</div> : <span className="text-xs text-muted-foreground">Поля не описаны</span>}
                  </TableCell>
                  <TableCell className="text-right"><div className="flex justify-end gap-1">
                    <Button size="sm" variant="ghost" className="h-8 w-8 p-0" title="Редактировать" onClick={() => startEditType(type)}><Pencil className="h-4 w-4" /></Button>
                    <Button size="sm" variant="ghost" className="h-8 w-8 p-0" title={archived ? 'Восстановить' : 'Архивировать'} disabled={archiveType.isPending} onClick={() => archiveType.mutate({ code: type.code, archived })}>{archived ? <ArchiveRestore className="h-4 w-4" /> : <Archive className="h-4 w-4" />}</Button>
                    <Button size="sm" variant="ghost" className="h-8 w-8 p-0 text-red-600 hover:text-red-700" title="Удалить" disabled={deleteType.isPending} onClick={() => { if (confirm(`Удалить тип ${type.code}?`)) deleteType.mutate(type.code) }}><Trash2 className="h-4 w-4" /></Button>
                  </div></TableCell>
                </TableRow>
              })}</TableBody>
            </Table>}
        </PanelContent>
      </Panel>
    </div>
  </>
}
