import { useEffect, useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Layers, Plus, Type, X } from 'lucide-react'
import { api, type Attribute, type CreateResult, type EnumType, type SharedType } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input, Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { ErrorAlert, Loading } from '@/components/ui/alert'
import { cn } from '@/lib/utils'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
const resultStyles = { OK_NEW: 'success', OK_EXISTING: 'warning', REJECTED: 'destructive' } as const

const MAX_DEPTH = 8

type Mode = 'form' | 'json'

interface FieldSpec {
  code: string
  name: string
  data_type: string
  required: boolean
  multiple: boolean
  enum_options: string[]
  enum_type: string | null
  composed_type: string | null
}

function optionsOf(value: unknown): string[] {
  if (Array.isArray(value)) return value.map(String)
  if (typeof value === 'string' && value) {
    try {
      const parsed: unknown = JSON.parse(value)
      return Array.isArray(parsed) ? parsed.map(String) : []
    } catch { return [] }
  }
  return []
}

function parseFieldSpecs(value: string | null | undefined): FieldSpec[] {
  if (!value) return []
  try {
    const parsed: unknown = JSON.parse(value)
    if (!Array.isArray(parsed)) return []
    return parsed.flatMap((item): FieldSpec[] => {
      if (!item || typeof item !== 'object' || Array.isArray(item)) return []
      const raw = item as Record<string, unknown>
      const code = typeof raw.code === 'string' ? raw.code : ''
      if (!code) return []
      return [{
        code,
        name: typeof raw.name === 'string' && raw.name ? raw.name : code,
        data_type: typeof raw.data_type === 'string' && raw.data_type ? raw.data_type : 'string',
        required: raw.required === true,
        multiple: raw.multiple === true,
        enum_options: optionsOf(raw.enum_options),
        enum_type: typeof raw.enum_type === 'string' ? raw.enum_type : null,
        composed_type: typeof raw.composed_type === 'string' ? raw.composed_type : null,
      }]
    })
  } catch { return [] }
}

function toField(attribute: Attribute): FieldSpec {
  return {
    code: attribute.code,
    name: attribute.name,
    data_type: attribute.data_type,
    required: attribute.required,
    multiple: attribute.multiple,
    enum_options: optionsOf(attribute.enum_options),
    enum_type: attribute.enum_type,
    composed_type: attribute.composed_type,
  }
}

function fieldsOfSharedType(code: string | null, sharedTypes: SharedType[]): FieldSpec[] {
  if (!code) return []
  return parseFieldSpecs(sharedTypes.find(type => type.code === code)?.fields)
}

function fieldTypeLabel(field: FieldSpec) {
  return field.data_type
}

function fieldTypeTitle(field: FieldSpec) {
  if (field.data_type === 'enum') return field.enum_type ? `Перечисление: ${field.enum_type}` : 'Перечисление'
  if (field.data_type === 'composed') return field.composed_type ? `Составной тип: ${field.composed_type}` : 'Составной тип'
  return `Тип данных: ${field.data_type}`
}

function typeAccent(field: FieldSpec) {
  if (field.data_type === 'composed') return {
    card: 'border-indigo-200 border-l-4 border-l-indigo-400 bg-indigo-50/40',
    label: 'text-indigo-950',
    badge: 'border-indigo-200 bg-indigo-100 text-indigo-800',
    dot: 'bg-indigo-500',
  }
  if (field.data_type === 'enum') return {
    card: 'border-amber-200 border-l-4 border-l-amber-400 bg-amber-50/30',
    label: 'text-amber-950',
    badge: 'border-amber-200 bg-amber-100 text-amber-800',
    dot: 'bg-amber-500',
  }
  if (field.data_type === 'ref') return {
    card: 'border-sky-200 border-l-4 border-l-sky-400 bg-sky-50/30',
    label: 'text-sky-950',
    badge: 'border-sky-200 bg-sky-100 text-sky-800',
    dot: 'bg-sky-500',
  }
  return {
    card: 'border-slate-200 border-l-4 border-l-slate-400 bg-white',
    label: 'text-slate-900',
    badge: 'border-slate-300 bg-slate-100 text-slate-700',
    dot: '',
  }
}

function FieldGroupLabel({ title, count, tone, icon: Icon }: {
  title: string
  count: number
  tone: 'indigo' | 'slate'
  icon: typeof Layers
}) {
  return <div className="mb-2 flex items-center gap-2">
    <Icon className={cn('h-3.5 w-3.5', tone === 'indigo' ? 'text-indigo-500' : 'text-slate-400')} />
    <span className={cn('text-[11px] font-semibold uppercase tracking-wide', tone === 'indigo' ? 'text-indigo-700' : 'text-slate-500')}>{title}</span>
    <span className={cn('rounded-full px-1.5 text-[10px] font-semibold', tone === 'indigo' ? 'bg-indigo-100 text-indigo-700' : 'bg-slate-100 text-slate-600')}>{count}</span>
    <span className="h-px flex-1 bg-slate-200" />
  </div>
}

function emptyItem(field: FieldSpec): unknown {
  return field.data_type === 'composed' ? {} : ''
}

function convertValue(field: FieldSpec, raw: unknown, sharedTypes: SharedType[], depth = 0): unknown {
  if (depth > MAX_DEPTH || raw === undefined || raw === null) return undefined
  if (field.data_type === 'composed') {
    if (typeof raw !== 'object' || Array.isArray(raw)) return undefined
    const nested = buildAttributes(fieldsOfSharedType(field.composed_type, sharedTypes), raw as Record<string, unknown>, sharedTypes, depth + 1)
    return Object.keys(nested).length ? nested : undefined
  }
  if (typeof raw === 'string' && !raw.trim()) return undefined
  if (field.data_type === 'boolean') {
    if (raw === true || raw === 'true') return true
    if (raw === false || raw === 'false') return false
    return raw
  }
  if (field.data_type === 'integer' || field.data_type === 'decimal') {
    const source = typeof raw === 'number' ? raw : String(raw).trim()
    const number = Number(source)
    if (Number.isFinite(number) && (field.data_type !== 'integer' || Number.isInteger(number))) return number
    return source
  }
  return typeof raw === 'string' ? raw.trim() : raw
}

function buildAttributes(fields: FieldSpec[], values: Record<string, unknown>, sharedTypes: SharedType[], depth = 0): Record<string, unknown> {
  const result: Record<string, unknown> = {}
  if (depth > MAX_DEPTH) return result
  for (const field of fields) {
    const raw = values[field.code]
    if (field.multiple) {
      const items = Array.isArray(raw) ? raw : []
      const converted = items
        .map(item => convertValue({ ...field, multiple: false }, item, sharedTypes, depth + 1))
        .filter(item => item !== undefined)
      if (converted.length) result[field.code] = converted
    } else {
      const converted = convertValue(field, raw, sharedTypes, depth + 1)
      if (converted !== undefined) result[field.code] = converted
    }
  }
  return result
}

function missingRequired(fields: FieldSpec[], values: Record<string, unknown>, sharedTypes: SharedType[], prefix = '', depth = 0): string[] {
  if (depth > MAX_DEPTH) return []
  const missing: string[] = []
  for (const field of fields) {
    const label = `${prefix}${field.name} (${field.code})`
    const raw = values[field.code]
    if (field.multiple) {
      const items = Array.isArray(raw) ? raw : []
      const present = items
        .map(item => convertValue({ ...field, multiple: false }, item, sharedTypes, depth + 1))
        .filter(item => item !== undefined)
      if (field.required && !present.length) missing.push(label)
      if (field.data_type === 'composed' && present.length) {
        const nestedFields = fieldsOfSharedType(field.composed_type, sharedTypes)
        present.forEach((item, index) => {
          missing.push(...missingRequired(nestedFields, item as Record<string, unknown>, sharedTypes, `${label} #${index + 1}: `, depth + 1))
        })
      }
      continue
    }
    const converted = convertValue(field, raw, sharedTypes, depth + 1)
    if (field.required && converted === undefined) { missing.push(label); continue }
    if (field.data_type === 'composed' && converted && typeof converted === 'object' && !Array.isArray(converted)) {
      missing.push(...missingRequired(fieldsOfSharedType(field.composed_type, sharedTypes), converted as Record<string, unknown>, sharedTypes, `${label}: `, depth + 1))
    }
  }
  return missing
}

function enumOptions(field: FieldSpec, enumTypes: EnumType[]): string[] {
  if (field.enum_options.length) return field.enum_options
  if (field.enum_type) return enumTypes.find(type => type.code === field.enum_type)?.options ?? []
  return []
}

function PrimitiveEditor({ field, value, onChange, enumTypes, id }: {
  field: FieldSpec
  value: unknown
  onChange: (value: unknown) => void
  enumTypes: EnumType[]
  id: string
}) {
  const text = value === undefined || value === null ? '' : String(value)
  if (field.data_type === 'boolean') {
    return <Select id={id} value={text} onChange={event => onChange(event.target.value)}>
      <option value="">—</option>
      <option value="true">Да</option>
      <option value="false">Нет</option>
    </Select>
  }
  if (field.data_type === 'enum') {
    const options = enumOptions(field, enumTypes)
    return <Select id={id} value={text} onChange={event => onChange(event.target.value)}>
      <option value="">Выберите значение</option>
      {options.map(option => <option key={option} value={option}>{option}</option>)}
    </Select>
  }
  if (field.data_type === 'date') {
    return <Input id={id} type="date" value={text.slice(0, 10)} onChange={event => onChange(event.target.value)} />
  }
  if (field.data_type === 'timestamp') {
    return <Input id={id} type="datetime-local" value={text.slice(0, 16)} onChange={event => onChange(event.target.value)} />
  }
  if (field.data_type === 'integer' || field.data_type === 'decimal') {
    return <Input id={id} type="number" step={field.data_type === 'integer' ? '1' : 'any'} value={text}
      onChange={event => onChange(event.target.value)} />
  }
  return <Input id={id} value={text}
    placeholder={field.data_type === 'ref' ? 'Golden key, например LE-000001' : undefined}
    onChange={event => onChange(event.target.value)} />
}

function FieldEditor({ field, value, onChange, sharedTypes, enumTypes, path, depth = 0 }: {
  field: FieldSpec
  value: unknown
  onChange: (value: unknown) => void
  sharedTypes: SharedType[]
  enumTypes: EnumType[]
  path: string
  depth?: number
}) {
  if (depth > MAX_DEPTH) return <p className="text-xs text-red-700">Слишком глубокая вложенность полей</p>
  if (field.multiple) {
    const items = Array.isArray(value) ? value : []
    return <div className="space-y-2">
      {items.map((item, index) => <div key={index} className="overflow-hidden rounded-lg border bg-white shadow-sm">
        <div className="flex items-center justify-between gap-2 border-b bg-slate-50/80 px-3 py-1.5">
          <span className="text-[11px] font-medium text-slate-600">Значение {index + 1}</span>
          <Button type="button" size="sm" variant="ghost" className="h-7 w-7 p-0 text-red-600 hover:text-red-700"
            title="Удалить значение" onClick={() => onChange(items.filter((_, itemIndex) => itemIndex !== index))}>
            <X className="h-3.5 w-3.5" />
          </Button>
        </div>
        <div className="p-2.5">
          <FieldEditor field={{ ...field, multiple: false }} value={item} path={`${path}[${index}]`}
            onChange={next => onChange(items.map((current, itemIndex) => itemIndex === index ? next : current))}
            sharedTypes={sharedTypes} enumTypes={enumTypes} depth={depth + 1} />
        </div>
      </div>)}
      <Button type="button" size="sm" variant="outline" onClick={() => onChange([...items, emptyItem(field)])}>
        <Plus className="h-4 w-4" />Добавить значение
      </Button>
    </div>
  }
  if (field.data_type === 'composed') {
    if (!field.composed_type) return <p className="text-xs text-muted-foreground">Не указан составной тип</p>
    const nested = fieldsOfSharedType(field.composed_type, sharedTypes)
    if (!nested.length) return <p className="text-xs text-muted-foreground">У типа {field.composed_type} нет описанных полей</p>
    const object = value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {}
    return <div className={cn('rounded-lg border p-3', depth === 0 ? 'border-indigo-100 bg-white/90' : 'border-slate-200 bg-slate-50/70')}>
      <FormFields fields={nested} values={object} onChange={onChange} sharedTypes={sharedTypes}
        enumTypes={enumTypes} compact path={`${path}.`} depth={depth + 1} />
    </div>
  }
  return <PrimitiveEditor field={field} value={value} onChange={onChange} enumTypes={enumTypes} id={`attr-${path}`} />
}

function FieldCard({ field, value, onChange, sharedTypes, enumTypes, path, compact = false, depth = 0, className }: {
  field: FieldSpec
  value: unknown
  onChange: (value: unknown) => void
  sharedTypes: SharedType[]
  enumTypes: EnumType[]
  path: string
  compact?: boolean
  depth?: number
  className?: string
}) {
  const accent = typeAccent(field)
  return <div className={cn('rounded-lg border bg-white shadow-sm', compact ? 'p-2' : 'p-3', !compact && accent.card, className)}>
    <div className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
      {compact && accent.dot && <span className={cn('h-1.5 w-1.5 shrink-0 rounded-full', accent.dot)}
        aria-hidden="true" title={fieldTypeTitle(field)} />}
      <Label htmlFor={!field.multiple && field.data_type !== 'composed' ? `attr-${path}` : undefined}
        className={cn('mb-0', compact ? 'text-[11px] text-slate-900' : 'text-sm', !compact && accent.label)}>
        {field.name}{field.required && <span className="ml-0.5 text-red-600" aria-hidden="true" title="Обязательное поле">*</span>}
      </Label>
      {!compact && <Badge variant="outline" className={cn('mono text-[10px]', accent.badge)} title={fieldTypeTitle(field)}>{fieldTypeLabel(field)}</Badge>}
      {!compact && field.multiple && <Badge variant="secondary" className="text-[10px]">много</Badge>}
      {!compact && <span className="ml-auto mono text-[10px] text-slate-400">{field.code}</span>}
    </div>
    <div className={compact ? 'mt-1.5' : 'mt-2'}>
      <FieldEditor field={field} value={value} path={path} depth={depth}
        onChange={onChange} sharedTypes={sharedTypes} enumTypes={enumTypes} />
    </div>
  </div>
}

function FormFields({ fields, values, onChange, sharedTypes, enumTypes, compact = false, path = '', depth = 0 }: {
  fields: FieldSpec[]
  values: Record<string, unknown>
  onChange: (values: Record<string, unknown>) => void
  sharedTypes: SharedType[]
  enumTypes: EnumType[]
  compact?: boolean
  path?: string
  depth?: number
}) {
  const card = (field: FieldSpec, dense: boolean, className?: string) => <FieldCard key={field.code} field={field}
    value={values[field.code]} path={`${path}${field.code}`} compact={dense} depth={depth} className={className}
    onChange={value => onChange({ ...values, [field.code]: value })}
    sharedTypes={sharedTypes} enumTypes={enumTypes} />

  if (compact) {
    return <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
      {fields.map(field => card(field, true, field.data_type === 'composed' || field.multiple ? 'sm:col-span-2' : undefined))}
    </div>
  }

  const primitives = fields.filter(field => field.data_type !== 'composed')
  const structured = fields.filter(field => field.data_type === 'composed')

  if (!structured.length) {
    return <div>
      <FieldGroupLabel icon={Type} title="Простые атрибуты" count={primitives.length} tone="slate" />
      <div className="grid gap-2.5 md:grid-cols-2 2xl:grid-cols-3">{primitives.map(field => card(field, false))}</div>
    </div>
  }
  if (!primitives.length) {
    return <div>
      <FieldGroupLabel icon={Layers} title="Структурные атрибуты" count={structured.length} tone="indigo" />
      <div className={cn('grid gap-2.5', structured.length > 1 && 'md:grid-cols-2')}>{structured.map(field => card(field, false))}</div>
    </div>
  }
  return <div className="grid gap-3 xl:grid-cols-[minmax(0,1.2fr)_minmax(0,0.8fr)]">
    <div>
      <FieldGroupLabel icon={Layers} title="Структурные атрибуты" count={structured.length} tone="indigo" />
      <div className="space-y-2.5">{structured.map(field => card(field, false))}</div>
    </div>
    <div>
      <FieldGroupLabel icon={Type} title="Простые атрибуты" count={primitives.length} tone="slate" />
      <div className="space-y-2.5">{primitives.map(field => card(field, false))}</div>
    </div>
  </div>
}

function SectionHeading({ step, title, hint }: { step: number; title: string; hint: string }) {
  return <div className="flex items-center gap-3">
    <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-slate-800 text-xs font-semibold text-white">{step}</span>
    <div>
      <div className="text-sm font-semibold text-slate-900">{title}</div>
      <div className="text-[11px] text-muted-foreground">{hint}</div>
    </div>
  </div>
}

export function CreateRequestPage() {
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const sharedTypes = useQuery({ queryKey: ['shared-types'], queryFn: api.sharedTypes })
  const enumTypes = useQuery({ queryKey: ['enum-types'], queryFn: api.enumTypes })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const [mode, setMode] = useState<Mode>('form')
  const [form, setForm] = useState({ sourceSystem: 'ui', requestId: `ui-${Date.now()}`, entity: '' })
  const [formValues, setFormValues] = useState<Record<string, unknown>>({})
  const [attributes, setAttributes] = useState('{\n  "inn": "7707083893",\n  "name_full": "ООО Ромашка"\n}')
  const [formError, setFormError] = useState('')
  const [result, setResult] = useState<CreateResult | null>(null)
  const description = useQuery({ queryKey: ['entity', form.entity], queryFn: () => api.entity(form.entity), enabled: Boolean(form.entity) })
  const fields = (description.data?.published?.attributes ?? []).map(toField)
  useEffect(() => { if (activeEntities.length) setForm(value => activeEntities.some(item => item.code === value.entity) ? value : { ...value, entity: activeEntities[0].code }) }, [activeEntities])
  const create = useMutation({ mutationFn: api.createRequest, onSuccess: data => { setResult(data); setFormError('') }, onError: error => { setFormError(errorText(error)); setResult(null) } })

  function selectEntity(entity: string) {
    setForm(value => ({ ...value, entity }))
    setFormValues({})
    setResult(null)
    setFormError('')
  }

  function switchMode(next: Mode) {
    if (next === mode) return
    setFormError(''); setResult(null)
    if (next === 'form') {
      try {
        const parsed: unknown = JSON.parse(attributes)
        setFormValues(parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed as Record<string, unknown> : {})
      } catch {
        setFormValues({})
        setFormError('Текущий JSON некорректен — форма открыта пустой')
      }
    } else {
      setAttributes(JSON.stringify(buildAttributes(fields, formValues, sharedTypes.data ?? []), null, 2))
    }
    setMode(next)
  }

  function submit(event: FormEvent) {
    event.preventDefault(); setFormError(''); setResult(null)
    if (!form.sourceSystem.trim() || !form.requestId.trim() || !form.entity) return setFormError('Заполните source system, request ID и сущность')
    let parsed: Record<string, unknown>
    if (mode === 'form') {
      if (!fields.length) return setFormError('У сущности нет опубликованных атрибутов — используйте режим JSON или опубликуйте метамодель')
      const missing = missingRequired(fields, formValues, sharedTypes.data ?? [])
      if (missing.length) return setFormError(`Заполните обязательные поля: ${missing.join(', ')}`)
      parsed = buildAttributes(fields, formValues, sharedTypes.data ?? [])
      setAttributes(JSON.stringify(parsed, null, 2))
    } else {
      try {
        parsed = JSON.parse(attributes) as Record<string, unknown>
        if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error()
      } catch { return setFormError('Attributes должен быть корректным JSON-объектом') }
    }
    create.mutate({ source_system: form.sourceSystem, source_request_id: form.requestId, entity_code: form.entity, attributes: parsed })
  }

  return <div className="xl:flex xl:h-screen xl:min-h-[680px] xl:flex-col xl:overflow-hidden">
    <PageHeader title="Создание записи" description="Запрос на создание с идемпотентностью по source request ID" />
    <div className="grid grid-cols-1 items-start gap-5 p-6 xl:min-h-0 xl:flex-1 xl:grid-cols-[minmax(0,1fr)_360px] xl:items-stretch xl:overflow-hidden">
      <Panel className="flex flex-col overflow-hidden xl:h-full">
        <PanelContent className="min-h-0 flex-1 p-0">
          <form className="flex h-full flex-col" onSubmit={submit}>
            <div className="min-h-0 flex-1 space-y-4 p-4 xl:flex xl:flex-col xl:overflow-hidden">
              <section className="shrink-0 rounded-lg border bg-white p-4 shadow-sm">
                <SectionHeading step={1} title="Идентификация запроса" hint="Источник, сущность и ключ идемпотентности" />
                <div className="mt-3 grid gap-3 md:grid-cols-2">
                  <div><Label htmlFor="create-source">Source system</Label><Input id="create-source" value={form.sourceSystem} onChange={e => setForm({ ...form, sourceSystem: e.target.value })} /></div>
                  <div><Label htmlFor="create-entity">Сущность</Label><Select id="create-entity" value={form.entity} onChange={e => selectEntity(e.target.value)}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
                  <div className="md:col-span-2">
                    <Label htmlFor="create-request-id">Source request ID</Label>
                    <div className="flex gap-2">
                      <Input id="create-request-id" className="mono flex-1" value={form.requestId} onChange={e => setForm({ ...form, requestId: e.target.value })} />
                      <Button type="button" variant="outline" className="shrink-0" onClick={() => { setForm({ ...form, requestId: `ui-${Date.now()}` }); setResult(null) }}>Новый request ID</Button>
                    </div>
                    <p className="mt-1 text-[11px] text-muted-foreground">Повторная отправка с этим же ID не создаст дубль.</p>
                  </div>
                </div>
              </section>

              <section className="flex flex-col overflow-hidden rounded-lg border bg-white shadow-sm xl:min-h-0 xl:flex-1">
                <div className="flex shrink-0 flex-wrap items-center justify-between gap-3 border-b bg-slate-50/60 px-4 py-3">
                  <SectionHeading step={2} title="Атрибуты записи" hint={mode === 'form' ? (fields.length ? `Полей в опубликованной схеме: ${fields.length}` : 'Поля из опубликованной версии метамодели') : 'JSON-объект с атрибутами'} />
                  <div className="inline-flex rounded-md border bg-white p-0.5 shadow-sm" role="group" aria-label="Режим ввода атрибутов">
                    {([['form', 'Форма'], ['json', 'JSON']] as const).map(([value, label]) => <button key={value} type="button" aria-pressed={mode === value}
                      className={cn('rounded px-3 py-1 text-xs font-medium transition-colors',
                        mode === value ? 'bg-slate-700 text-white shadow-sm' : 'text-slate-600 hover:bg-slate-100')}
                      onClick={() => switchMode(value)}>{label}</button>)}
                  </div>
                </div>
                <div className="max-h-[60vh] min-h-[220px] overflow-y-auto bg-slate-50/40 p-4 xl:min-h-0 xl:max-h-none xl:flex-1">
                  <p className="mb-3 text-xs text-muted-foreground">
                    {mode === 'json'
                      ? 'JSON-объект с атрибутами записи; проверка выполняется на бэкенде.'
                      : 'Поля берутся из опубликованной версии метамодели. * — обязательные, цветом выделены структурные, enum и ref; множественные значения добавляются по одному.'}
                  </p>
                  {mode === 'json'
                    ? <><Label htmlFor="create-attributes" className="sr-only">Attributes JSON</Label><Textarea id="create-attributes" className="min-h-64 bg-white" value={attributes} onChange={e => setAttributes(e.target.value)} /></>
                    : description.isLoading ? <div className="rounded-lg border border-dashed bg-white p-4"><Loading label="Загрузка атрибутов…" /></div>
                      : description.error ? <ErrorAlert>{errorText(description.error)}</ErrorAlert>
                      : !fields.length ? <div className="rounded-lg border border-dashed bg-white px-4 py-8 text-center text-sm text-muted-foreground">У сущности нет опубликованных атрибутов. Опубликуйте метамодель или используйте режим JSON.</div>
                      : <FormFields fields={fields} values={formValues} onChange={setFormValues}
                        sharedTypes={sharedTypes.data ?? []} enumTypes={enumTypes.data ?? []} />}
                </div>
              </section>

              {formError && <div className="shrink-0"><ErrorAlert>{formError}</ErrorAlert></div>}
            </div>
            <div className="flex shrink-0 flex-wrap items-center justify-between gap-3 border-t bg-slate-50/60 px-4 py-3">
              <p className="max-w-[380px] text-[11px] text-muted-foreground">Проверка атрибутов и запись в MDM выполняются в одной транзакции.</p>
              <Button type="submit" className="min-w-[220px]" disabled={create.isPending || (mode === 'form' && (description.isLoading || !fields.length))}>{create.isPending ? 'Выполнение…' : 'Выполнить create-request'}</Button>
            </div>
          </form>
        </PanelContent>
      </Panel>

      <Panel className="self-start xl:sticky xl:top-5">
        <PanelHeader><PanelTitle>Результат</PanelTitle><PanelDescription>Ответ MDM без промежуточных преобразований.</PanelDescription></PanelHeader>
        <PanelContent>
          {!result
            ? <div className="rounded-lg border border-dashed bg-slate-50/60 px-4 py-10 text-center">
              <div className="text-sm font-medium text-slate-700">Запрос ещё не выполнен</div>
              <p className="mt-1 text-xs text-muted-foreground">Здесь появится результат: OK_NEW, OK_EXISTING или ошибки валидации.</p>
            </div>
            : <div className="space-y-4">
              <div className="flex items-center gap-2">
                <span className="text-xs font-medium text-slate-500">Статус</span>
                <Badge variant={resultStyles[result.result]} className="px-3 py-1.5 text-sm">{result.result}</Badge>
              </div>
              {result.golden_key && <div><div className="form-label">Golden key</div><div className="rounded-md border bg-slate-50 p-3 font-mono text-lg font-semibold">{result.golden_key}</div></div>}
              {result.errors && result.errors.length > 0 && <div><div className="form-label">Ошибки валидации</div><ul className="space-y-2 rounded-md border border-red-200 bg-red-50 p-3 text-sm text-red-800">{result.errors.map((error, index) => <li key={index}>• {error}</li>)}</ul></div>}
            </div>}
        </PanelContent>
      </Panel>
    </div>
  </div>
}
