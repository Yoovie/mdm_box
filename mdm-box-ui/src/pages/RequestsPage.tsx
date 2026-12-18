import { useEffect, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Archive, FilePlus2, Layers, PencilLine, Plus, Type, X } from 'lucide-react'
import {
  api,
  ApiError,
  type Attribute,
  type CreateResult,
  type DeactivateResult,
  type EnumType,
  type SharedType,
  type UpdateResult,
} from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input, Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { cn, dateValue } from '@/lib/utils'
import { containsMask, maskedPaths, stripMaskedValues } from '@/lib/masking'
import { typeBadgeClassFor } from '@/lib/typeBadge'
import { UI_SOURCE_SYSTEM } from '@/lib/source'
import { usePageState } from '@/lib/pageState'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
const resultStyles = { OK_NEW: 'success', OK_EXISTING: 'warning', REJECTED: 'destructive' } as const

const MAX_DEPTH = 8
const DEFAULT_ATTRIBUTES = '{\n  "inn": "7707083893",\n  "name_full": "ООО Ромашка"\n}'

type Operation = 'create' | 'update' | 'deactivate'
type Mode = 'form' | 'json'
type Outcome =
  | { kind: 'create'; data: CreateResult }
  | { kind: 'update'; data: UpdateResult }
  | { kind: 'deactivate'; data: DeactivateResult }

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
  if (field.data_type === 'composed') return 'structured'
  return field.data_type
}

function fieldTypeTitle(field: FieldSpec) {
  if (field.data_type === 'enum') return field.enum_type ? `Перечисление: ${field.enum_type}` : 'Перечисление'
  if (field.data_type === 'composed') return field.composed_type ? `Составной тип: ${field.composed_type}` : 'Составной тип'
  return `Тип данных: ${field.data_type}`
}

function typeAccent(field: FieldSpec) {
  const badge = typeBadgeClassFor(field.data_type)
  if (field.data_type === 'composed') return {
    card: 'border-sky-200 border-l-4 border-l-sky-400 bg-sky-50/40',
    label: 'text-sky-950',
    badge,
    dot: 'bg-sky-500',
  }
  if (field.data_type === 'enum') return {
    card: 'border-emerald-200 border-l-4 border-l-emerald-400 bg-emerald-50/30',
    label: 'text-emerald-950',
    badge,
    dot: 'bg-emerald-500',
  }
  return {
    card: 'border-slate-200 border-l-4 border-l-slate-400 bg-white',
    label: 'text-slate-900',
    badge,
    dot: '',
  }
}

function FieldGroupLabel({ title, count, tone, icon: Icon }: {
  title: string
  count: number
  tone: 'sky' | 'slate'
  icon: typeof Layers
}) {
  return <div className="mb-2 flex items-center gap-2">
    <Icon className={cn('h-3.5 w-3.5', tone === 'sky' ? 'text-sky-500' : 'text-slate-400')} />
    <span className={cn('text-[11px] font-semibold uppercase tracking-wide', tone === 'sky' ? 'text-sky-700' : 'text-slate-500')}>{title}</span>
    <span className={cn('rounded-full px-1.5 text-[10px] font-semibold', tone === 'sky' ? 'bg-sky-100 text-sky-700' : 'bg-slate-100 text-slate-600')}>{count}</span>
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
    return <div className={cn('rounded-lg border p-3', depth === 0 ? 'border-sky-100 bg-white/90' : 'border-slate-200 bg-slate-50/70')}>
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
      <FieldGroupLabel icon={Layers} title="Структурные атрибуты" count={structured.length} tone="sky" />
      <div className={cn('grid gap-2.5', structured.length > 1 && 'md:grid-cols-2')}>{structured.map(field => card(field, false))}</div>
    </div>
  }
  return <div className="grid gap-3 xl:grid-cols-[minmax(0,1.2fr)_minmax(0,0.8fr)]">
    <div>
      <FieldGroupLabel icon={Layers} title="Структурные атрибуты" count={structured.length} tone="sky" />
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

function OutcomeView({ outcome }: { outcome: Outcome }) {
  if (outcome.kind === 'create') {
    const data = outcome.data
    return <div className="space-y-4">
      <div className="flex items-center gap-2">
        <span className="text-xs font-medium text-slate-500">Статус</span>
        <Badge variant={resultStyles[data.result]} className="px-3 py-1.5 text-sm">{data.result}</Badge>
      </div>
      {data.golden_key && <div><div className="form-label">Golden key</div><div className="rounded-md border bg-slate-50 p-3 font-mono text-lg font-semibold">{data.golden_key}</div></div>}
      {data.errors && data.errors.length > 0 && <div><div className="form-label">Ошибки валидации</div><ul className="space-y-2 rounded-md border border-red-200 bg-red-50 p-3 text-sm text-red-800">{data.errors.map((error, index) => <li key={index}>• {error}</li>)}</ul></div>}
    </div>
  }
  if (outcome.kind === 'update') {
    const data = outcome.data
    return <div className="space-y-4">
      <SuccessAlert>Сохранена версия {data.version}</SuccessAlert>
      <dl className="divide-y rounded-md border bg-white text-sm">
        <div className="flex justify-between gap-3 px-3 py-2"><dt className="text-muted-foreground">Golden key</dt><dd className="mono font-semibold">{data.golden_key}</dd></div>
        <div className="flex justify-between gap-3 px-3 py-2"><dt className="text-muted-foreground">Версия записи</dt><dd className="mono">{data.version}</dd></div>
        <div className="flex justify-between gap-3 px-3 py-2"><dt className="text-muted-foreground">Версия метамодели</dt><dd className="mono">{data.entity_version}</dd></div>
      </dl>
    </div>
  }
  const data = outcome.data
  return <div className="space-y-4">
    <SuccessAlert>Запись деактивирована</SuccessAlert>
    <dl className="divide-y rounded-md border bg-white text-sm">
      <div className="flex justify-between gap-3 px-3 py-2"><dt className="text-muted-foreground">Golden key</dt><dd className="mono font-semibold">{data.golden_key}</dd></div>
      <div className="flex justify-between gap-3 px-3 py-2"><dt className="text-muted-foreground">Статус</dt><dd><Badge variant={data.status === 'active' ? 'success' : 'destructive'}>{data.status}</Badge></dd></div>
      <div className="flex justify-between gap-3 px-3 py-2"><dt className="text-muted-foreground">Версия записи</dt><dd className="mono">{data.version}</dd></div>
    </dl>
  </div>
}

const operations = [
  { value: 'create', label: 'Создание', icon: FilePlus2 },
  { value: 'update', label: 'Изменение', icon: PencilLine },
  { value: 'deactivate', label: 'Деактивация', icon: Archive },
] as const

export function RequestsPage() {
  const queryClient = useQueryClient()
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const sharedTypesQuery = useQuery({ queryKey: ['shared-types'], queryFn: api.sharedTypes })
  const enumTypesQuery = useQuery({ queryKey: ['enum-types'], queryFn: api.enumTypes })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const sharedTypes = sharedTypesQuery.data ?? []
  const enumTypes = enumTypesQuery.data ?? []

  const [operation, setOperation] = usePageState<Operation>('requests.operation', 'create')
  const [mode, setMode] = usePageState<Mode>('requests.mode', 'form')
  const [entity, setEntity] = usePageState('requests.entity', '')
  const [requestId, setRequestId] = usePageState('requests.requestId', () => `ui-${Date.now()}`)
  const [formValues, setFormValues] = usePageState<Record<string, unknown>>('requests.formValues', {})
  const [attributes, setAttributes] = usePageState('requests.attributes', DEFAULT_ATTRIBUTES)
  const [keyInput, setKeyInput] = usePageState('requests.keyInput', '')
  const [target, setTarget] = usePageState<{ entity: string; key: string } | null>('requests.target', null)
  const [edit, setEdit] = usePageState('requests.edit', () => ({ author: 'steward', reason: '', validFrom: '' }))
  const [formError, setFormError] = usePageState('requests.formError', '')
  const [errorStatus, setErrorStatus] = usePageState<number | null>('requests.errorStatus', null)
  const [outcome, setOutcome] = usePageState<Outcome | null>('requests.outcome', null)
  const [initializedSnapshot, setInitializedSnapshot] = usePageState('requests.initializedSnapshot', '')

  const description = useQuery({ queryKey: ['entity', entity], queryFn: () => api.entity(entity), enabled: Boolean(entity) })
  const fields = (description.data?.published?.attributes ?? []).map(toField)
  const recordQuery = useQuery({
    queryKey: ['request-record', target?.entity, target?.key],
    queryFn: () => api.record(target!.entity, target!.key),
    enabled: Boolean(target),
  })
  const loaded = recordQuery.data
  const masked = loaded ? maskedPaths(loaded.attributes) : []

  useEffect(() => {
    if (activeEntities.length) {
      setEntity(value => activeEntities.some(item => item.code === value) ? value : activeEntities[0].code)
    }
  }, [activeEntities, setEntity])

  useEffect(() => {
    if (operation !== 'update' || !target || !loaded) return
    const signature = `${target.entity}/${target.key}/${loaded.version}`
    if (initializedSnapshot === signature) return
    setInitializedSnapshot(signature)
    const safe = stripMaskedValues(loaded.attributes)
    const values = safe && typeof safe === 'object' && !Array.isArray(safe)
      ? safe as Record<string, unknown> : {}
    setFormValues(values)
    setAttributes(JSON.stringify(values, null, 2))
  }, [operation, target, loaded, initializedSnapshot, setAttributes, setInitializedSnapshot, setFormValues])

  function clearFeedback() {
    setFormError('')
    setErrorStatus(null)
    setOutcome(null)
  }

  function resetEditor() {
    setMode('form')
    setFormValues({})
    setAttributes(DEFAULT_ATTRIBUTES)
    clearFeedback()
  }

  function showError(error: unknown) {
    setFormError(errorText(error))
    setErrorStatus(error instanceof ApiError ? error.status : null)
    setOutcome(null)
  }

  function selectEntity(next: string) {
    setEntity(next)
    setTarget(null)
    setKeyInput('')
    setInitializedSnapshot('')
    resetEditor()
  }

  function switchOperation(next: Operation) {
    if (next === operation) return
    setOperation(next)
    setTarget(null)
    setKeyInput('')
    setInitializedSnapshot('')
    resetEditor()
    setRequestId(`ui-${Date.now()}`)
    setEdit(value => ({ ...value, reason: '', validFrom: '' }))
  }

  function loadTarget() {
    clearFeedback()
    if (!entity) return showError(new Error('Выберите сущность'))
    if (!keyInput.trim()) return showError(new Error('Укажите golden key'))
    setInitializedSnapshot('')
    setRequestId(`ui-${Date.now()}`)
    setTarget({ entity, key: keyInput.trim() })
  }

  function invalidate() {
    void queryClient.invalidateQueries({ queryKey: ['records'] })
    void queryClient.invalidateQueries({ queryKey: ['record-current'] })
    void queryClient.invalidateQueries({ queryKey: ['record-timeline'] })
    void queryClient.invalidateQueries({ queryKey: ['record-as-of'] })
    void queryClient.invalidateQueries({ queryKey: ['request-record', target?.entity, target?.key] })
    void queryClient.invalidateQueries({ queryKey: ['outbox'] })
  }

  const create = useMutation({
    mutationFn: api.createRequest,
    onSuccess: data => { setOutcome({ kind: 'create', data }); setFormError(''); setErrorStatus(null) },
    onError: showError,
  })
  const update = useMutation({
    mutationFn: (body: Parameters<typeof api.updateRecord>[2]) => api.updateRecord(target!.entity, target!.key, body),
    onSuccess: data => {
      setOutcome({ kind: 'update', data }); setFormError(''); setErrorStatus(null)
      setRequestId(`ui-${Date.now()}`)
      setEdit(value => ({ ...value, reason: '', validFrom: '' }))
      invalidate()
    },
    onError: showError,
  })
  const deactivate = useMutation({
    mutationFn: (body: Parameters<typeof api.deactivateRecord>[2]) => api.deactivateRecord(target!.entity, target!.key, body),
    onSuccess: data => {
      setOutcome({ kind: 'deactivate', data }); setFormError(''); setErrorStatus(null)
      setRequestId(`ui-${Date.now()}`)
      setEdit(value => ({ ...value, reason: '' }))
      invalidate()
    },
    onError: showError,
  })

  function switchMode(next: Mode) {
    if (next === mode) return
    setFormError(''); setErrorStatus(null); setOutcome(null)
    if (next === 'form') {
      try {
        const parsed: unknown = JSON.parse(attributes)
        setFormValues(parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed as Record<string, unknown> : {})
      } catch {
        setFormValues({})
        setFormError('Текущий JSON некорректен — форма открыта пустой')
      }
    } else {
      setAttributes(JSON.stringify(buildAttributes(fields, formValues, sharedTypes), null, 2))
    }
    setMode(next)
  }

  function submitCreate() {
    clearFeedback()
    if (!requestId.trim() || !entity) return showError(new Error('Заполните request ID и сущность'))
    let parsed: Record<string, unknown>
    if (mode === 'form') {
      if (!fields.length) return showError(new Error('У сущности нет опубликованных атрибутов — используйте режим JSON или опубликуйте метамодель'))
      const missing = missingRequired(fields, formValues, sharedTypes)
      if (missing.length) return showError(new Error(`Заполните обязательные поля: ${missing.join(', ')}`))
      parsed = buildAttributes(fields, formValues, sharedTypes)
      setAttributes(JSON.stringify(parsed, null, 2))
    } else {
      try {
        parsed = JSON.parse(attributes) as Record<string, unknown>
        if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error()
      } catch { return showError(new Error('Attributes должен быть корректным JSON-объектом')) }
    }
    create.mutate({ source_system: UI_SOURCE_SYSTEM, source_request_id: requestId, entity_code: entity, attributes: parsed })
  }

  function submitUpdate() {
    clearFeedback()
    if (!target || !loaded) return showError(new Error('Загрузите запись по golden key'))
    if (loaded.record_status !== 'active') return showError(new Error(`Обновление доступно только для active; текущий статус — ${loaded.record_status}`))
    if (!requestId.trim() || !edit.author.trim()) return showError(new Error('Заполните request ID и автора'))
    let parsed: Record<string, unknown>
    if (mode === 'form') {
      if (!fields.length) return showError(new Error('У сущности нет опубликованных атрибутов — используйте режим JSON или опубликуйте метамодель'))
      const missing = missingRequired(fields, formValues, sharedTypes)
      if (missing.length) return showError(new Error(`Заполните обязательные поля: ${missing.join(', ')}`))
      parsed = buildAttributes(fields, formValues, sharedTypes)
    } else {
      try {
        parsed = JSON.parse(attributes) as Record<string, unknown>
        if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error()
      } catch { return showError(new Error('Attributes должен быть корректным JSON-объектом')) }
    }
    if (containsMask(parsed)) return showError(new Error('Значение *** — это маска чтения. Заполните скрытые поля заново, чтобы не перезаписать данные.'))
    const validFrom = edit.validFrom ? new Date(edit.validFrom).toISOString() : undefined
    if (validFrom && dateValue(validFrom) < new Date() && !edit.reason.trim()) return showError(new Error('Для исправления задним числом укажите причину изменения'))
    update.mutate({
      expected_version: loaded.version,
      source_system: UI_SOURCE_SYSTEM,
      request_id: requestId.trim(),
      author: edit.author,
      change_reason: edit.reason,
      valid_from: validFrom,
      attributes: parsed,
    })
  }

  function submitDeactivate() {
    clearFeedback()
    if (!target || !loaded) return showError(new Error('Загрузите запись по golden key'))
    if (loaded.record_status !== 'active') return showError(new Error(`Деактивация доступна только для active; текущий статус — ${loaded.record_status}`))
    if (!requestId.trim() || !edit.author.trim() || !edit.reason.trim()) {
      return showError(new Error('Заполните request ID, автора и причину деактивации'))
    }
    deactivate.mutate({
      source_system: UI_SOURCE_SYSTEM,
      request_id: requestId.trim(),
      author: edit.author,
      change_reason: edit.reason,
    })
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    if (operation === 'create') submitCreate()
    else if (operation === 'update') submitUpdate()
    else submitDeactivate()
  }

  const pending = operation === 'create' ? create.isPending : operation === 'update' ? update.isPending : deactivate.isPending
  const schemaLoading = description.isLoading
  const submitDisabled = operation === 'create'
    ? pending || !entity || (mode === 'form' && (schemaLoading || !fields.length))
    : pending || !target || recordQuery.isLoading || !loaded || loaded.record_status !== 'active'
      || (operation === 'update' && mode === 'form' && (schemaLoading || !fields.length))
  const submitLabel = operation === 'create'
    ? 'Выполнить create-request' : operation === 'update' ? 'Сохранить новую версию' : 'Деактивировать запись'
  const footerHint = operation === 'create'
    ? 'Проверка атрибутов и запись в MDM выполняются в одной транзакции.'
    : operation === 'update'
      ? `Полный снапшот атрибутов, expected_version = ${loaded?.version ?? '—'}.`
      : 'Статус изменится на archived; версии и valid-time останутся неизменными.'

  return <div className="xl:flex xl:h-screen xl:min-h-[680px] xl:flex-col xl:overflow-hidden">
    <PageHeader title="Запросы" description="API-полигон: создание, изменение и деактивация записей" />
    <div className="grid grid-cols-1 items-start gap-5 p-6 xl:min-h-0 xl:flex-1 xl:grid-cols-[minmax(0,1fr)_360px] xl:items-stretch xl:overflow-hidden">
      <Panel className="flex flex-col overflow-hidden xl:h-full">
        <PanelContent className="min-h-0 flex-1 p-0">
          <form className="flex h-full flex-col" onSubmit={submit}>
            <div className="border-b bg-slate-50/60 px-4 py-3">
              <div className="inline-flex rounded-md border bg-white p-0.5 shadow-sm" role="group" aria-label="Операция">
                {operations.map(({ value, label, icon: Icon }) => <button key={value} type="button" aria-pressed={operation === value}
                  className={cn('inline-flex items-center gap-1.5 rounded px-3 py-1.5 text-xs font-medium transition-colors',
                    operation === value ? 'bg-slate-700 text-white shadow-sm' : 'text-slate-600 hover:bg-slate-100')}
                  onClick={() => switchOperation(value)}><Icon className="h-3.5 w-3.5" />{label}</button>)}
              </div>
            </div>
            <div className="min-h-0 flex-1 space-y-4 p-4 xl:flex xl:flex-col xl:overflow-hidden">
              <section className="shrink-0 rounded-lg border bg-white p-4 shadow-sm">
                <SectionHeading step={1}
                  title={operation === 'create' ? 'Идентификация запроса' : 'Запись и параметры операции'}
                  hint={operation === 'create' ? 'Сущность и ключ идемпотентности' : 'Загрузите запись по golden key и заполните параметры операции'} />
                <div className="mt-3 space-y-3">
                  {operation === 'create'
                    ? <div className="grid gap-3 md:grid-cols-2">
                      <div><Label htmlFor="create-entity">Сущность</Label><Select id="create-entity" value={entity} onChange={e => selectEntity(e.target.value)}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
                      <div>
                        <Label htmlFor="request-id">Request ID</Label>
                        <div className="flex gap-2">
                          <Input id="request-id" className="mono flex-1" value={requestId} onChange={e => setRequestId(e.target.value)} />
                          <Button type="button" variant="outline" className="shrink-0" onClick={() => { setRequestId(`ui-${Date.now()}`); setOutcome(null) }}>Новый request ID</Button>
                        </div>
                        <p className="mt-1 text-[11px] text-muted-foreground">Повторная отправка с этим же ID не создаст дубль.</p>
                      </div>
                    </div>
                    : <>
                      <div className="grid gap-3 md:grid-cols-2">
                        <div><Label htmlFor="request-entity">Сущность</Label><Select id="request-entity" value={entity} onChange={e => selectEntity(e.target.value)}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
                        <div>
                          <Label htmlFor="request-key">Golden key</Label>
                          <div className="flex gap-2">
                            <Input id="request-key" className="mono flex-1" value={keyInput} onChange={e => setKeyInput(e.target.value)} placeholder={activeEntities.find(item => item.code === entity) ? `${activeEntities.find(item => item.code === entity)!.key_prefix}-000001` : 'PREFIX-000001'} />
                            <Button type="button" variant="outline" className="shrink-0" onClick={loadTarget} disabled={recordQuery.isFetching}>Загрузить</Button>
                          </div>
                        </div>
                      </div>
                      <div>
                        <Label htmlFor="request-id">Request ID</Label>
                        <div className="flex gap-2">
                          <Input id="request-id" className="mono flex-1" value={requestId} onChange={e => setRequestId(e.target.value)} />
                          <Button type="button" variant="outline" className="shrink-0" onClick={() => setRequestId(`ui-${Date.now()}`)}>Новый request ID</Button>
                        </div>
                        <p className="mt-1 text-[11px] text-muted-foreground">Идентификатор операции для аудита и трассировки.</p>
                      </div>
                      {target && recordQuery.isLoading && <Loading label="Загрузка записи…" />}
                      {target && recordQuery.error && !recordQuery.isLoading && <ErrorAlert>{errorText(recordQuery.error)}</ErrorAlert>}
                      {target && loaded && !recordQuery.error && <div className="flex flex-wrap items-center gap-2 rounded-md border bg-slate-50 px-3 py-2 text-xs">
                        <span className="mono font-semibold">{loaded.golden_key}</span>
                        <Badge variant={loaded.record_status === 'active' ? 'success' : 'destructive'}>{loaded.record_status}</Badge>
                        <Badge variant="outline">текущая v{loaded.version}</Badge>
                        {loaded.record_status !== 'active' && <span className="text-red-700">Операция недоступна для неактивной записи</span>}
                      </div>}
                      <div className="grid gap-3 md:grid-cols-2">
                        <div><Label htmlFor="request-author">Автор</Label><Input id="request-author" value={edit.author} onChange={e => setEdit({ ...edit, author: e.target.value })} /></div>
                        {operation === 'update'
                          ? <div><Label htmlFor="request-valid-from">valid_from (необязательно)</Label><Input id="request-valid-from" type="datetime-local" value={edit.validFrom} onChange={e => setEdit({ ...edit, validFrom: e.target.value })} /></div>
                          : <div><Label htmlFor="request-reason">Причина деактивации</Label><Input id="request-reason" value={edit.reason} onChange={e => setEdit({ ...edit, reason: e.target.value })} placeholder="Например: дубль контрагента" /></div>}
                        {operation === 'update' && <div className="md:col-span-2">
                          <Label htmlFor="request-reason">Причина изменения</Label>
                          <Input id="request-reason" value={edit.reason} onChange={e => setEdit({ ...edit, reason: e.target.value })} placeholder="Обязательна для исправления задним числом" />
                        </div>}
                      </div>
                    </>}
                </div>
              </section>

              {operation === 'deactivate'
                ? <section className="shrink-0 rounded-lg border bg-white p-4 shadow-sm">
                  <SectionHeading step={2} title="Что произойдёт" hint="Статусная модель записи, ADR-006" />
                  <ul className="mt-3 space-y-1.5 text-sm text-slate-700">
                    <li>• Статус записи изменится с active на archived; версии и valid-time не пересоздаются.</li>
                    <li>• В outbox будет записано событие Deactivated с полным снапшотом текущей версии (ADR-007).</li>
                    <li>• Архивная запись остаётся доступной для чтения и может быть целью ref.</li>
                  </ul>
                </section>
                : <section className="flex flex-col overflow-hidden rounded-lg border bg-white shadow-sm xl:min-h-0 xl:flex-1">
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
                    {operation === 'update' && masked.length > 0 && <div className="mb-3 rounded-md border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900">
                      <strong>Скрыто политикой маскирования:</strong> {masked.join(', ')}. Эти значения не загружены из API — заполните их заново, иначе они не попадут в новую версию.
                    </div>}
                    <p className="mb-3 text-xs text-muted-foreground">
                      {mode === 'json'
                        ? 'JSON-объект с атрибутами записи; проверка выполняется на бэкенде.'
                        : 'Поля берутся из опубликованной версии метамодели. * — обязательные, цветом выделены структурные, enum и ref; множественные значения добавляются по одному.'}
                    </p>
                    {mode === 'json'
                      ? <><Label htmlFor="request-attributes" className="sr-only">Attributes JSON</Label><Textarea id="request-attributes" className="min-h-64 bg-white" value={attributes} onChange={e => setAttributes(e.target.value)} /></>
                      : schemaLoading ? <div className="rounded-lg border border-dashed bg-white p-4"><Loading label="Загрузка атрибутов…" /></div>
                        : description.error ? <ErrorAlert>{errorText(description.error)}</ErrorAlert>
                        : !fields.length ? <div className="rounded-lg border border-dashed bg-white px-4 py-8 text-center text-sm text-muted-foreground">У сущности нет опубликованных атрибутов. Опубликуйте метамодель или используйте режим JSON.</div>
                        : <FormFields fields={fields} values={formValues} onChange={setFormValues}
                          sharedTypes={sharedTypes} enumTypes={enumTypes} />}
                  </div>
                </section>}

              {formError && <div className="shrink-0"><ErrorAlert>{errorStatus === 409 ? <><strong>Конфликт состояния (409).</strong><br /></> : null}{formError}</ErrorAlert></div>}
            </div>
            <div className="flex shrink-0 flex-wrap items-center justify-between gap-3 border-t bg-slate-50/60 px-4 py-3">
              <p className="max-w-[380px] text-[11px] text-muted-foreground">{footerHint}</p>
              <Button type="submit" variant={operation === 'deactivate' ? 'destructive' : 'default'} className="min-w-[220px]" disabled={submitDisabled}>
                {pending ? 'Выполнение…' : submitLabel}
              </Button>
            </div>
          </form>
        </PanelContent>
      </Panel>

      <Panel className="self-start xl:sticky xl:top-5">
        <PanelHeader><PanelTitle>Результат</PanelTitle><PanelDescription>Ответ MDM без промежуточных преобразований.</PanelDescription></PanelHeader>
        <PanelContent>
          {!outcome
            ? <div className="rounded-lg border border-dashed bg-slate-50/60 px-4 py-10 text-center">
              <div className="text-sm font-medium text-slate-700">Запрос ещё не выполнен</div>
              <p className="mt-1 text-xs text-muted-foreground">
                {operation === 'create'
                  ? 'Здесь появится результат: OK_NEW, OK_EXISTING или ошибки валидации.'
                  : operation === 'update'
                    ? 'Здесь появится номер созданной версии и версия метамодели.'
                    : 'Здесь появится новый статус записи и текущая версия.'}
              </p>
            </div>
            : <OutcomeView outcome={outcome} />}
        </PanelContent>
      </Panel>
    </div>
  </div>
}
