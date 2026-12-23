import { Fragment, useEffect, useRef, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Check, Plus, X } from 'lucide-react'
import { api, type Attribute, type AttributeInput, type EntityVersionHistory } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Input, Label, Select } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Badge } from '@/components/ui/badge'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { cn, formatDate } from '@/lib/utils'
import { typeBadgeClassFor } from '@/lib/typeBadge'
import { usePageState } from '@/lib/pageState'

const dataTypes = ['string', 'integer', 'decimal', 'boolean', 'date', 'timestamp', 'enum', 'ref', 'composed']
const codePattern = /^[a-z][a-z0-9_]{0,49}$/
const emptyAttributeForm = () => ({
  code: '', name: '', dataType: 'string', enumType: '', enumOptions: '', refTargets: [] as string[],
  composedType: '', regex: '', required: false, matchKey: false, unique: false, multiple: false,
  personalData: false, maskingPolicy: 'none', maskingFields: [] as string[],
})
const regexDataTypes = ['string', 'date', 'timestamp', 'enum', 'ref']

function parseEnumOptions(value: string | undefined): string[] {
  return Array.from(new Set((value || '').split(/[\n,]+/).map(item => item.trim()).filter(Boolean)))
}

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
function validationRegex(value: string | null): string {
  const validation = validationObjectOf(value)
  if (typeof validation.regex === 'string' && validation.regex.trim()) return validation.regex.trim()
  const rules = Array.isArray(validation.rules) ? validation.rules : []
  for (const raw of rules) {
    if (!raw || typeof raw !== 'object' || Array.isArray(raw)) continue
    const rule = raw as Record<string, unknown>
    if (rule.type === 'regex' && typeof rule.pattern === 'string' && rule.pattern.trim()) return rule.pattern.trim()
  }
  return ''
}
function hasChecks(attribute: Attribute) { return Boolean(validationRegex(attribute.validation)) }
function typeLabel(attribute: Pick<Attribute, 'data_type' | 'enum_type' | 'enum_options' | 'composed_type' | 'ref_targets'>) {
  if (attribute.data_type === 'enum') {
    if (attribute.enum_type) return attribute.enum_type
    const options = jsonList(attribute.enum_options)
    return options.length ? `enum (${options.length})` : 'enum'
  }
  if (attribute.data_type === 'composed') return attribute.composed_type ?? '—'
  if (attribute.data_type === 'ref') {
    const targets = jsonList(attribute.ref_targets)
    if (targets.length === 1) return `${targets[0]}_ref`
    if (targets.length > 1) return `ref:${targets.join('|')}`
    return 'ref'
  }
  return attribute.data_type
}
function BoolMark({ value }: { value: boolean }) {
  return value
    ? <Check className="h-4 w-4 text-green-600" aria-label="да" />
    : <X className="h-4 w-4 text-red-600" aria-label="нет" />
}
function jsonList(value: string | null) {
  if (!value) return []
  try {
    const parsed = JSON.parse(value)
    return Array.isArray(parsed) ? parsed.map(String) : []
  } catch { return [] }
}
function composedTypeFieldList(value: string | null): { code: string; name: string }[] {
  if (!value) return []
  try {
    const parsed = JSON.parse(value)
    if (!Array.isArray(parsed)) return []
    return parsed.reduce<{ code: string; name: string }[]>((fields, item) => {
      if (!item || typeof item !== 'object' || Array.isArray(item)) return fields
      const record = item as Record<string, unknown>
      if (typeof record.code !== 'string' || !record.code) return fields
      fields.push({ code: record.code, name: typeof record.name === 'string' ? record.name : record.code })
      return fields
    }, [])
  } catch { return [] }
}
function maskingLabel(attribute: Attribute) {
  if (attribute.masking_policy === 'full') return 'Полное'
  if (attribute.masking_policy === 'partial') {
    const fields = jsonList(attribute.masking_fields)
    return fields.length ? `Частичное: ${fields.join(', ')}` : 'Частичное'
  }
  return 'Нет'
}
function validationObjectOf(value: string | null): Record<string, unknown> {
  if (!value) return {}
  try {
    const parsed: unknown = JSON.parse(value)
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed as Record<string, unknown> : {}
  } catch { return {} }
}
function validationSummary(value: string | null): string {
  const regex = validationRegex(value)
  return regex ? `Проверка формата: ${regex}` : 'Проверка формата не задана'
}
function validationOf(value: string | null): AttributeInput['validation'] {
  if (!value) return null
  const parsed: unknown = JSON.parse(value)
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) throw new Error('invalid validation')
  return parsed as AttributeInput['validation']
}

function AttributesTable({ attributes, onEdit, onDelete, deletePending = false }: {
  attributes: Attribute[]
  onEdit?: (attribute: Attribute) => void
  onDelete?: (code: string) => void
  deletePending?: boolean
}) {
  if (!attributes.length) return <Empty>Атрибуты ещё не добавлены</Empty>
  const editable = Boolean(onEdit && onDelete)
  return <Table><TableHeader><TableRow>
    <TableHead>Код</TableHead><TableHead>Тип</TableHead><TableHead>Обязательность</TableHead>
    <TableHead>Множественность</TableHead><TableHead>Маскирование</TableHead>
    <TableHead title="Правила валидации из метамодели: regex, checksum и т.п.">Валидация</TableHead>
    {editable && <TableHead>Действия</TableHead>}
  </TableRow></TableHeader><TableBody>{attributes.map(attribute => <TableRow key={attribute.code}>
    <TableCell><div className="mono font-semibold">{attribute.code}</div><div className="text-xs text-muted-foreground">{attribute.name}</div></TableCell>
    <TableCell><Badge variant="outline" className={cn('mono text-[11px]', typeBadgeClassFor(attribute.data_type))}>{typeLabel(attribute)}</Badge></TableCell>
    <TableCell><BoolMark value={attribute.required} /></TableCell>
    <TableCell><BoolMark value={attribute.multiple} /></TableCell>
    <TableCell title={maskingLabel(attribute)}><BoolMark value={['full', 'partial'].includes(attribute.masking_policy)} /></TableCell>
    <TableCell title={validationSummary(attribute.validation)}><BoolMark value={hasChecks(attribute)} /></TableCell>
    {editable && <TableCell><div className="flex gap-2"><Button size="sm" variant="outline" onClick={() => onEdit?.(attribute)}>Изменить</Button><Button size="sm" variant="outline" disabled={deletePending} onClick={() => onDelete?.(attribute.code)}>Удалить</Button></div></TableCell>}
  </TableRow>)}</TableBody></Table>
}

function attrSignature(attribute: Attribute) {
  return JSON.stringify({
    name: attribute.name, data_type: attribute.data_type, required: attribute.required,
    match_key: attribute.match_key, unique_per_entity: attribute.unique_per_entity,
    personal_data: attribute.personal_data, deprecated: attribute.deprecated,
    multiple: attribute.multiple, ref_targets: attribute.ref_targets, enum_options: attribute.enum_options,
    enum_type: attribute.enum_type, composed_type: attribute.composed_type, validation: attribute.validation,
    masking_policy: attribute.masking_policy, masking_fields: attribute.masking_fields,
  })
}

function VersionDiff({ left, right }: { left: EntityVersionHistory; right: EntityVersionHistory }) {
  const [older, newer] = left.version < right.version ? [left, right] : [right, left]
  const oldMap = new Map(older.attributes.map(a => [a.code, a]))
  const newMap = new Map(newer.attributes.map(a => [a.code, a]))
  const codes = Array.from(new Set([...oldMap.keys(), ...newMap.keys()])).sort()
  const rows = codes.flatMap(code => {
    const before = oldMap.get(code)
    const after = newMap.get(code)
    if (!before && after) return [{ code, kind: 'Добавлен', detail: `${after.name} (${typeLabel(after)})` }]
    if (before && !after) return [{ code, kind: 'Удалён', detail: `${before.name} (${typeLabel(before)})` }]
    if (before && after && attrSignature(before) !== attrSignature(after)) {
      const changes: string[] = []
      if (before.name !== after.name) changes.push(`название: «${before.name}» → «${after.name}»`)
      if (typeLabel(before) !== typeLabel(after)) changes.push(`тип: ${typeLabel(before)} → ${typeLabel(after)}`)
      for (const [label, b, a] of [['обязательность', before.required, after.required], ['множественность', before.multiple, after.multiple], ['unique', before.unique_per_entity, after.unique_per_entity]] as const) {
        if (b !== a) changes.push(`${label}: ${b ? 'да' : 'нет'} → ${a ? 'да' : 'нет'}`)
      }
      if ((before.ref_targets || '') !== (after.ref_targets || '')) changes.push(`ref_targets изменены`)
      if ((before.enum_options || '') !== (after.enum_options || '')) changes.push(`enum_options изменены`)
      if ((before.enum_type || '') !== (after.enum_type || '')) changes.push(`перечисление: ${before.enum_type || '—'} → ${after.enum_type || '—'}`)
      if ((before.composed_type || '') !== (after.composed_type || '')) changes.push(`composed_type: ${before.composed_type || '—'} → ${after.composed_type || '—'}`)
      if ((before.validation || '') !== (after.validation || '')) changes.push(`проверки изменены`)
      if (before.masking_policy !== after.masking_policy) changes.push(`маскирование: ${maskingLabel(before)} → ${maskingLabel(after)}`)
      else if ((before.masking_fields || '') !== (after.masking_fields || '')) changes.push(`поля маскирования изменены`)
      return [{ code, kind: 'Изменён', detail: changes.join('; ') || 'изменён' }]
    }
    return []
  })
  return <div className="border-t bg-slate-50 p-4">
    <div className="mb-2 text-sm font-semibold">Сравнение v{older.version} → v{newer.version}</div>
    {!rows.length ? <p className="text-sm text-muted-foreground">Различий в атрибутах нет.</p> : <Table><TableHeader><TableRow><TableHead>Атрибут</TableHead><TableHead>Изменение</TableHead><TableHead>Детали</TableHead></TableRow></TableHeader><TableBody>
      {rows.map(row => <TableRow key={`${row.code}-${row.kind}`}><TableCell className="mono font-semibold">{row.code}</TableCell><TableCell><Badge variant={row.kind === 'Добавлен' ? 'success' : row.kind === 'Удалён' ? 'destructive' : 'secondary'}>{row.kind}</Badge></TableCell><TableCell className="text-sm">{row.detail}</TableCell></TableRow>)}
    </TableBody></Table>}
  </div>
}

function HistoryPanel({ versions }: { versions: EntityVersionHistory[] }) {
  const [expanded, setExpanded] = usePageState<number | null>('metamodel.expanded', null)
  const [compare, setCompare] = usePageState<number[]>('metamodel.compare', [])
  const [showDiff, setShowDiff] = usePageState('metamodel.showDiff', false)
  useEffect(() => { setCompare([]); setExpanded(null); setShowDiff(false) }, [versions, setCompare, setExpanded, setShowDiff])
  function toggleCompare(version: number) {
    setShowDiff(false)
    setCompare(prev => prev.includes(version) ? prev.filter(v => v !== version) : prev.length >= 2 ? [prev[1], version] : [...prev, version])
  }
  const selected = versions.filter(v => compare.includes(v.version)).sort((a,b) => a.version - b.version)
  return <Panel><PanelHeader className="flex-row items-center justify-between space-y-0 gap-3"><div><PanelTitle>История версий</PanelTitle><PanelDescription>Полные снапшоты схемы. Отметьте две версии и нажмите «Сравнить».</PanelDescription></div>
    <Button size="sm" variant="outline" disabled={selected.length !== 2} onClick={() => setShowDiff(true)}>Сравнить</Button>
  </PanelHeader><PanelContent className="p-0">
    {!versions.length ? <Empty>Версии не найдены</Empty> : <>
      <Table><TableHeader><TableRow><TableHead className="w-24">Сравнить</TableHead><TableHead>Версия</TableHead><TableHead>Статус</TableHead><TableHead>Действует с</TableHead><TableHead>Действует по</TableHead><TableHead>Атрибутов</TableHead><TableHead /></TableRow></TableHeader><TableBody>
        {versions.map(version => <Fragment key={version.version}><TableRow>
          <TableCell><label className="flex items-center gap-2 text-xs text-muted-foreground"><input type="checkbox" className="h-4 w-4 accent-slate-700" checked={compare.includes(version.version)} onChange={() => toggleCompare(version.version)} />v{version.version}</label></TableCell>
          <TableCell className="mono font-semibold">v{version.version}</TableCell><TableCell><Badge variant={version.status === 'published' ? 'success' : 'secondary'}>{version.status}</Badge></TableCell>
          <TableCell className="mono text-xs">{version.published_at ? formatDate(version.published_at) : '—'}</TableCell>
          <TableCell className="mono text-xs">{version.valid_to ? formatDate(version.valid_to) : version.status === 'published' ? 'сейчас' : '—'}</TableCell>
          <TableCell>{version.attributes.length}</TableCell>
          <TableCell><Button size="sm" variant="outline" onClick={() => setExpanded(expanded === version.version ? null : version.version)}>{expanded === version.version ? 'Скрыть атрибуты' : 'Показать атрибуты'}</Button></TableCell>
        </TableRow>{expanded === version.version && <TableRow><TableCell colSpan={7} className="bg-slate-50 p-3"><AttributesTable attributes={version.attributes} /></TableCell></TableRow>}</Fragment>)}
      </TableBody></Table>
      {showDiff && selected.length === 2 && <VersionDiff left={selected[0]} right={selected[1]} />}
      {!showDiff && compare.length === 1 && <div className="border-t px-4 py-3 text-sm text-muted-foreground">Выберите ещё одну версию для сравнения.</div>}
      {!showDiff && selected.length === 2 && <div className="border-t px-4 py-3 text-sm text-muted-foreground">Две версии выбраны — нажмите «Сравнить», чтобы увидеть различия.</div>}
    </>}
  </PanelContent></Panel>
}

export function MetamodelPage() {
  const queryClient = useQueryClient()
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const composedTypes = useQuery({ queryKey: ['composed-types'], queryFn: api.composedTypes })
  const enumTypes = useQuery({ queryKey: ['enum-types'], queryFn: api.enumTypes })
  const [selected, setSelected] = usePageState('metamodel.selected', '')
  const [section, setSection] = usePageState<'current' | 'history'>('metamodel.section', 'current')
  const [showCreate, setShowCreate] = usePageState('metamodel.showCreate', false)
  const [showArchived, setShowArchived] = usePageState('metamodel.showArchived', false)
  const [entityForm, setEntityForm] = usePageState('metamodel.entityForm', { code: '', name: '', keyPrefix: '' })
  const [attributeForm, setAttributeForm] = usePageState('metamodel.attributeForm', emptyAttributeForm)
  const [editing, setEditing] = usePageState<{ code: string; validation: string | null } | null>('metamodel.editing', null)
  const [localDraft, setLocalDraft] = usePageState<{ version: number; attributes: Attribute[] } | null>('metamodel.localDraft', null)
  const [formError, setFormError] = usePageState('metamodel.formError', '')
  const [notice, setNotice] = usePageState('metamodel.notice', '')
  const packInputRef = useRef<HTMLInputElement | null>(null)
  useEffect(() => { if (!formError) return; const id = setTimeout(() => setFormError(''), 5000); return () => clearTimeout(id) }, [formError, setFormError])
  useEffect(() => { if (!notice) return; const id = setTimeout(() => setNotice(''), 4000); return () => clearTimeout(id) }, [notice, setNotice])
  const description = useQuery({ queryKey: ['entity', selected], queryFn: () => api.entity(selected), enabled: Boolean(selected) })
  const history = useQuery({
    queryKey: ['entity-versions', selected], queryFn: () => api.entityVersions(selected),
    enabled: Boolean(selected) && section === 'history',
  })

  const visibleEntities = (entities.data ?? []).filter(entity => showArchived || entity.status !== 'archived')
  const regexSupported = regexDataTypes.includes(attributeForm.dataType)

  useEffect(() => {
    if (!visibleEntities.length) { if (!entities.isFetching) setSelected(''); return }
    if (entities.isFetching) return
    if (!visibleEntities.some(entity => entity.code === selected)) setSelected(visibleEntities[0].code)
  }, [visibleEntities, selected, setSelected, entities.isFetching])

  function invalidate(code?: string) {
    void queryClient.invalidateQueries({ queryKey: ['entities'] })
    void queryClient.invalidateQueries({ queryKey: ['composed-types'] })
    if (code) {
      void queryClient.invalidateQueries({ queryKey: ['entity', code] })
      void queryClient.invalidateQueries({ queryKey: ['entity-versions', code] })
    }
  }
  function mutationError(error: unknown) { setFormError(errorText(error)); setNotice('') }
  function resetAttributeForm() { setAttributeForm(emptyAttributeForm()); setEditing(null) }
  function selectEntity(code: string) {
    setSelected(code); setFormError(''); setNotice(''); resetAttributeForm(); setLocalDraft(null)
  }

  const createEntity = useMutation({
    mutationFn: () => api.createEntity({ code: entityForm.code, name: entityForm.name, kind: 'flat', key_prefix: entityForm.keyPrefix }),
    onSuccess: result => { setSelected(result.code); setSection('current'); setEntityForm({ code: '', name: '', keyPrefix: '' }); setShowCreate(false); setNotice(`Сущность ${result.code} создана`); setFormError(''); resetAttributeForm(); invalidate(result.code) },
    onError: mutationError,
  })
  const saveDraft = useMutation({
    mutationFn: (attributes: AttributeInput[]) => api.saveDraft(selected, attributes),
    onSuccess: result => { setLocalDraft(null); setNotice(`Черновая версия v${result.version} сохранена`); setFormError(''); resetAttributeForm(); invalidate(selected) },
    onError: mutationError,
  })
  const publish = useMutation({
    mutationFn: () => api.publish(selected),
    onSuccess: result => { setNotice(`Опубликована версия ${result.published_version}`); setFormError(''); resetAttributeForm(); invalidate(selected) }, onError: mutationError,
  })
  const deleteDraft = useMutation({
    mutationFn: () => api.deleteDraft(selected),
    onSuccess: result => { setLocalDraft(null); setNotice(`Черновая версия v${result.deleted_version} удалена`); setFormError(''); resetAttributeForm(); invalidate(selected) },
    onError: mutationError,
  })
  const importPack = useMutation({
    mutationFn: (file: File) => api.importContentPack(file),
    onSuccess: report => {
      setNotice(`Контент-пак ${report.pack} загружен: сущностей ${report.entities}, составных типов ${report.composed_types}${report.warnings.length ? `, предупреждений ${report.warnings.length}` : ''}`)
      setFormError('')
      invalidate()
    },
    onError: mutationError,
  })

  function submitEntity(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!codePattern.test(entityForm.code)) return setFormError('Код сущности: строчные латинские буквы, цифры и подчёркивания')
    if (!entityForm.name.trim()) return setFormError('Укажите название сущности')
    if (!/^[A-Z]{1,6}$/.test(entityForm.keyPrefix)) return setFormError('Префикс: 1–6 латинских заглавных букв')
    createEntity.mutate()
  }
  function ensureLocalDraft() {
    if (localDraft) return localDraft
    const base = draft ?? published
    const created = { version: (base?.version ?? 0) + 1, attributes: (base?.attributes ?? []).map(attribute => ({ ...attribute })) }
    setLocalDraft(created)
    return created
  }
  function attributeInputOf(attribute: Attribute): AttributeInput {
    const inlineEnumOptions = attribute.data_type === 'enum' && !attribute.enum_type
      ? jsonList(attribute.enum_options) : []
    return {
      code: attribute.code, name: attribute.name, data_type: attribute.data_type,
      required: attribute.required, match_key: attribute.match_key, unique_per_entity: attribute.unique_per_entity,
      personal_data: attribute.personal_data, multiple: attribute.multiple,
      ref_targets: attribute.data_type === 'ref' ? jsonList(attribute.ref_targets) : null,
      enum_options: inlineEnumOptions.length ? inlineEnumOptions : null,
      enum_type: attribute.data_type === 'enum' ? attribute.enum_type || null : null,
      composed_type: attribute.composed_type,
      validation: validationOf(attribute.validation),
      masking_policy: attribute.masking_policy,
      masking_fields: attribute.data_type === 'composed' && attribute.masking_policy === 'partial'
        ? jsonList(attribute.masking_fields) : null,
    }
  }
  function submitAttribute(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!codePattern.test(attributeForm.code)) return setFormError('Некорректный код атрибута')
    if (!attributeForm.name.trim()) return setFormError('Укажите название атрибута')
    if (!editing && localDraft?.attributes.some(attribute => attribute.code === attributeForm.code)) return setFormError('Атрибут уже есть в черновой версии')
    const inlineEnumOptions = parseEnumOptions(attributeForm.enumOptions)
    if (attributeForm.dataType === 'enum' && !attributeForm.enumType && !inlineEnumOptions.length) {
      return setFormError('Выберите тип перечисления или укажите варианты enum_options')
    }
    if (attributeForm.dataType === 'enum' && attributeForm.enumType
      && !enumTypes.data?.some(type => type.code === attributeForm.enumType)) {
      return setFormError('Выберите существующий тип перечисления')
    }
    if (attributeForm.dataType === 'ref') {
      if (!attributeForm.refTargets.length) return setFormError('Выберите хотя бы одну целевую сущность')
      const known = new Set(entities.data?.map(entity => entity.code))
      if (attributeForm.refTargets.some(target => !known.has(target))) return setFormError('Ссылка содержит несуществующую сущность')
    }
    if (attributeForm.dataType === 'composed' && !composedTypes.data?.some(type => type.code === attributeForm.composedType)) return setFormError('Выберите существующий составной тип')
    if ((attributeForm.matchKey || attributeForm.unique) && (attributeForm.multiple || attributeForm.dataType === 'composed')) {
      return setFormError('match_key и unique_per_entity недоступны для multiple и composed')
    }
    if (attributeForm.maskingPolicy === 'partial' && attributeForm.dataType !== 'composed') return setFormError('Частичное маскирование доступно только для составного типа')
    if (attributeForm.maskingPolicy === 'partial' && !attributeForm.maskingFields.length) return setFormError('Выберите хотя бы одно поле для частичного маскирования')
    const regexSupported = regexDataTypes.includes(attributeForm.dataType)
    const regex = regexSupported ? (attributeForm.regex || '').trim() : ''
    if (regex) {
      try { new RegExp(regex) } catch { return setFormError('Некорректное регулярное выражение') }
    }
    const existingValidation = editing ? validationObjectOf(editing.validation) : {}
    const nextValidation: Record<string, unknown> = { ...existingValidation }
    if (regexSupported) {
      if (regex) nextValidation.regex = regex
      else delete nextValidation.regex
      if (Array.isArray(nextValidation.rules)) {
        const rules = nextValidation.rules.filter(rule => !(rule && typeof rule === 'object' && !Array.isArray(rule)
          && (rule as Record<string, unknown>).type === 'regex'))
        if (regex) rules.push({ type: 'regex', pattern: regex })
        if (rules.length) nextValidation.rules = rules
        else delete nextValidation.rules
      }
    }
    const validation = Object.keys(nextValidation).length ? nextValidation : null
    const current = ensureLocalDraft()
    const attribute: Attribute = {
      code: attributeForm.code, name: attributeForm.name, data_type: attributeForm.dataType,
      required: attributeForm.required, match_key: attributeForm.matchKey, unique_per_entity: attributeForm.unique,
      personal_data: Boolean(attributeForm.personalData), multiple: attributeForm.multiple,
      ref_targets: attributeForm.dataType === 'ref' ? JSON.stringify(attributeForm.refTargets) : null,
      enum_options: attributeForm.dataType === 'enum' && !attributeForm.enumType && inlineEnumOptions.length
        ? JSON.stringify(inlineEnumOptions) : null,
      enum_type: attributeForm.dataType === 'enum' ? attributeForm.enumType || null : null,
      composed_type: attributeForm.dataType === 'composed' ? attributeForm.composedType : null,
      validation: validation ? JSON.stringify(validation) : null,
      masking_policy: attributeForm.maskingPolicy,
      masking_fields: attributeForm.maskingPolicy === 'partial' && attributeForm.dataType === 'composed'
        ? JSON.stringify(attributeForm.maskingFields) : null,
      deprecated: false,
    }
    setLocalDraft({
      version: current.version,
      attributes: editing
        ? current.attributes.map(item => item.code === editing.code ? attribute : item)
        : [...current.attributes, attribute],
    })
    setNotice('Атрибут изменён в черновой версии. Нажмите «Сохранить», чтобы записать в БД.')
    resetAttributeForm()
  }
  function startEdit(attribute: Attribute) {
    setEditing({ code: attribute.code, validation: attribute.validation })
    setAttributeForm({
      code: attribute.code, name: attribute.name, dataType: attribute.data_type,
      enumType: attribute.enum_type || '', enumOptions: jsonList(attribute.enum_options).join(', '),
      refTargets: jsonList(attribute.ref_targets),
      composedType: attribute.composed_type || '', regex: validationRegex(attribute.validation),
      required: attribute.required,
      matchKey: attribute.multiple || attribute.data_type === 'composed' ? false : attribute.match_key,
      unique: attribute.multiple || attribute.data_type === 'composed' ? false : attribute.unique_per_entity,
      multiple: attribute.multiple, personalData: attribute.personal_data,
      maskingPolicy: attribute.masking_policy || 'none',
      maskingFields: jsonList(attribute.masking_fields),
    })
    setFormError(''); setNotice('')
  }
  function startNewVersion() {
    const base = draft ?? published
    setLocalDraft({ version: (base?.version ?? 0) + 1, attributes: (base?.attributes ?? []).map(attribute => ({ ...attribute })) })
    setSection('current'); setFormError(''); setNotice('')
  }
  function submitDraft() {
    setFormError(''); setNotice('')
    const source = localDraft?.attributes ?? draft?.attributes ?? []
    try { saveDraft.mutate(source.map(attributeInputOf)) }
    catch (error) { setFormError(errorText(error)) }
  }
  function cancelDraft() {
    setLocalDraft(null); setEditing(null); setAttributeForm(emptyAttributeForm())
    setFormError(''); setNotice(draft ? 'Несохранённые изменения черновой версии отменены' : 'Создание новой версии отменено')
  }
  function removeDraft() {
    if (localDraft && !draft) { cancelDraft(); return }
    if (!window.confirm(`Удалить черновую версию v${draft?.version}? Это действие нельзя отменить.`)) return
    deleteDraft.mutate()
  }
  function deleteLocalAttribute(code: string) {
    const current = ensureLocalDraft()
    setLocalDraft({ version: current.version, attributes: current.attributes.filter(attribute => attribute.code !== code) })
    setNotice('Атрибут удалён из черновой версии. Нажмите «Сохранить», чтобы записать в БД.')
    resetAttributeForm()
  }

  const draft = description.data?.draft ?? null
  const published = description.data?.published ?? null
  const draftView = localDraft ?? (draft ? { version: draft.version, attributes: draft.attributes } : null)
  const maskingFieldOptions = composedTypeFieldList(
    (composedTypes.data ?? []).find(type => type.code === attributeForm.composedType)?.fields ?? null,
  )
  return <><PageHeader title="Метамодель" description="Сущности, версии схемы и публикация физической модели" actions={<div className="flex items-center gap-2">
    <input ref={packInputRef} type="file" accept=".zip,application/zip" className="hidden" aria-label="ZIP-архив" onChange={event => {
      const file = event.target.files?.[0]
      event.target.value = ''
      if (file) importPack.mutate(file)
    }} />
    <Button variant="outline" onClick={() => packInputRef.current?.click()} disabled={importPack.isPending}>
      {importPack.isPending ? 'Загрузка…' : 'Загрузить контент-пак'}
    </Button>
    <Button onClick={() => { setShowCreate(!showCreate); setFormError(''); setNotice('') }}><Plus className="h-4 w-4" />Новая сущность</Button>
  </div>} />
    <div className="space-y-5 p-6">
      {(formError || notice) && <div className="fixed right-6 top-6 z-50 flex w-[420px] max-w-[calc(100vw-3rem)] flex-col gap-2">
        {formError && <ErrorAlert><div className="flex items-start justify-between gap-3"><span>{formError}</span><button type="button" className="text-red-700/70 hover:text-red-900" onClick={() => setFormError('')} aria-label="Закрыть">×</button></div></ErrorAlert>}
        {notice && <SuccessAlert><div className="flex items-start justify-between gap-3"><span>{notice}</span><button type="button" className="text-green-700/70 hover:text-green-900" onClick={() => setNotice('')} aria-label="Закрыть">×</button></div></SuccessAlert>}
      </div>}

      {showCreate && <Panel><PanelHeader><PanelTitle>Новая сущность</PanelTitle><PanelDescription>Заполните параметры и нажмите «Сохранить». Запись в БД создаётся только после сохранения.</PanelDescription></PanelHeader><PanelContent>
        <form onSubmit={submitEntity} className="grid grid-cols-[1fr_1.5fr_160px_auto] items-end gap-3">
          <div><Label htmlFor="entity-code">Код</Label><Input id="entity-code" value={entityForm.code} onChange={e => setEntityForm({ ...entityForm, code: e.target.value })} placeholder="legal_entity" /></div>
          <div><Label htmlFor="entity-name">Название</Label><Input id="entity-name" value={entityForm.name} onChange={e => setEntityForm({ ...entityForm, name: e.target.value })} placeholder="Юридическое лицо" /></div>
          <div><Label htmlFor="entity-prefix">Префикс ключа</Label><Input id="entity-prefix" value={entityForm.keyPrefix} onChange={e => setEntityForm({ ...entityForm, keyPrefix: e.target.value })} placeholder="LE" /></div>
          <div className="flex gap-2"><Button type="button" variant="outline" onClick={() => { setShowCreate(false); setEntityForm({ code: '', name: '', keyPrefix: '' }) }}>Отмена</Button><Button type="submit" disabled={createEntity.isPending}>{createEntity.isPending ? 'Сохранение…' : 'Сохранить'}</Button></div>
        </form>
      </PanelContent></Panel>}
      <div className="grid grid-cols-[minmax(220px,0.7fr)_2.3fr] gap-4 items-start">
        <Panel className="min-w-0"><PanelHeader className="flex-row items-center justify-between space-y-0 gap-3">
          <PanelTitle>Сущности</PanelTitle>
          <div className="flex rounded-md border bg-slate-50 p-0.5 text-xs">
            <button type="button" onClick={() => setShowArchived(false)} className={cn('rounded px-2 py-1', !showArchived ? 'bg-white shadow-sm text-foreground' : 'text-muted-foreground hover:text-foreground')}>Активные</button>
            <button type="button" onClick={() => setShowArchived(true)} className={cn('rounded px-2 py-1', showArchived ? 'bg-white shadow-sm text-foreground' : 'text-muted-foreground hover:text-foreground')}>Все</button>
          </div>
        </PanelHeader><PanelContent className="p-0">
          {entities.isLoading ? <div className="px-4"><Loading /></div> : entities.error ? <div className="p-4"><ErrorAlert>{errorText(entities.error)}</ErrorAlert></div> : !visibleEntities.length ? <div className="p-4"><Empty>{entities.data?.length ? 'Активных сущностей нет' : 'Создайте первую сущность или загрузите контент-пак'}</Empty></div> :
            <ul className="divide-y">{visibleEntities.map(entity => <li key={entity.code}><button type="button" title={entity.name} onClick={() => selectEntity(entity.code)} className={cn('flex w-full items-center px-4 py-2 text-left mono text-sm hover:bg-slate-50', selected === entity.code && 'bg-slate-100 font-semibold')}>{entity.code}</button></li>)}</ul>}
        </PanelContent></Panel>
        <div className="min-w-0 space-y-4">
          {selected ? (description.isLoading ? <Loading label="Загрузка версий…" /> : description.error ? <ErrorAlert>{errorText(description.error)}</ErrorAlert> : description.data && <>
            <div className="flex items-start justify-between gap-4"><div><h2 className="text-lg font-semibold">{description.data.entity.name}</h2><div className="mono text-xs text-muted-foreground">{description.data.entity.code}</div></div>
              <div className="flex items-center gap-2"><div className="flex rounded-md border bg-slate-50 p-1" role="tablist" aria-label="Разделы карточки сущности">
                <Button role="tab" aria-selected={section === 'current'} size="sm" variant={section === 'current' ? 'default' : 'ghost'} onClick={() => setSection('current')}>Текущая схема</Button>
                <Button role="tab" aria-selected={section === 'history'} size="sm" variant={section === 'history' ? 'default' : 'ghost'} onClick={() => setSection('history')}>История версий</Button>
              </div><Button variant="outline" onClick={startNewVersion} disabled={Boolean(draftView)} title={draftView ? 'Черновая версия уже открыта' : 'Создать следующую черновую версию'}>Создать новую версию</Button></div></div>
            {section === 'history' ? (history.isLoading ? <Loading label="Загрузка истории метамодели…" /> : history.error ? <ErrorAlert>{errorText(history.error)}</ErrorAlert> : history.data && <HistoryPanel versions={history.data} />) : <>
              {!published ? <Empty>Опубликованной версии нет</Empty> : <Panel><PanelContent className="p-0"><AttributesTable attributes={published.attributes} /></PanelContent></Panel>}
              {draftView && <Panel><PanelHeader className="flex-row items-center justify-between space-y-0"><PanelTitle>Черновая версия v{draftView.version}{localDraft ? ' (не сохранена)' : ''}</PanelTitle><div className="flex gap-2">
                <Button variant="outline" className="text-red-700 hover:text-red-800" onClick={removeDraft} disabled={deleteDraft.isPending} title={localDraft && !draft ? 'Отменить создание новой версии' : 'Удалить черновую версию из БД'}>{deleteDraft.isPending ? 'Удаление…' : 'Удалить черновик'}</Button>
                <Button variant="outline" onClick={cancelDraft} disabled={!localDraft} title={localDraft ? (draft ? 'Вернуть сохранённую черновую версию' : 'Отменить создание новой версии') : 'Несохранённых изменений нет'}>Отмена</Button>
                <Button onClick={submitDraft} disabled={saveDraft.isPending} title="Записать черновую версию в БД">{saveDraft.isPending ? 'Сохранение…' : 'Сохранить'}</Button>
                <Button onClick={() => publish.mutate()} disabled={Boolean(localDraft) || !draft?.attributes.length || publish.isPending} title={localDraft ? 'Сначала сохраните черновую версию' : !draft?.attributes.length ? 'Добавьте хотя бы один атрибут' : 'Опубликовать черновую версию'}>{publish.isPending ? 'Публикация…' : 'Опубликовать'}</Button>
              </div></PanelHeader><PanelContent className="p-0">
                <AttributesTable attributes={draftView.attributes} onEdit={startEdit} onDelete={deleteLocalAttribute} />
                <div className="border-t p-4"><h3 className="mb-3 text-sm font-semibold">{editing ? `Изменить атрибут ${editing.code}` : `Добавить атрибут в черновую версию`}</h3><form onSubmit={submitAttribute} className="space-y-4">
                  <div className="grid grid-cols-3 gap-3"><div><Label htmlFor="attribute-code">Код</Label><Input id="attribute-code" value={attributeForm.code} readOnly={Boolean(editing)} className={cn(editing && 'bg-slate-100 text-muted-foreground')} onChange={e => setAttributeForm({ ...attributeForm, code: e.target.value })} /></div>
                    <div><Label htmlFor="attribute-name">Название</Label><Input id="attribute-name" value={attributeForm.name} onChange={e => setAttributeForm({ ...attributeForm, name: e.target.value })} /></div>
                    <div><Label htmlFor="attribute-type">Тип</Label><Select id="attribute-type" value={attributeForm.dataType} onChange={e => {
                      const dataType = e.target.value
                      setAttributeForm({ ...attributeForm, dataType,
                        maskingPolicy: dataType === 'composed' || attributeForm.maskingPolicy !== 'partial'
                          ? attributeForm.maskingPolicy : 'none',
                        maskingFields: dataType === 'composed' ? attributeForm.maskingFields : [],
                        composedType: dataType === 'composed' ? attributeForm.composedType : '',
                        matchKey: dataType === 'composed' ? false : attributeForm.matchKey,
                        unique: dataType === 'composed' ? false : attributeForm.unique })
                    }}>{dataTypes.map(type => <option key={type}>{type}</option>)}</Select></div></div>
                  {attributeForm.dataType === 'enum' && <div className="grid gap-3 md:grid-cols-2">
                    <div>
                      <Label>Тип перечисления</Label>
                      <Select value={attributeForm.enumType} onChange={e => setAttributeForm({ ...attributeForm, enumType: e.target.value })}><option value="">Без enum-типа</option>{(enumTypes.data ?? []).filter(type => type.status !== 'archived' || type.code === attributeForm.enumType).map(type => <option key={type.code} value={type.code}>{type.code} — {type.name}{type.status === 'archived' ? ' (архив)' : ''}</option>)}</Select>
                      {!enumTypes.data?.filter(type => type.status !== 'archived').length && <p className="mt-1 text-xs text-muted-foreground">Пока нет активных enum-типов. Создайте их на странице «Типы данных».</p>}
                      {attributeForm.enumType && <p className="mt-1 text-xs text-muted-foreground">Варианты: {enumTypes.data?.find(type => type.code === attributeForm.enumType)?.options.join(', ') || '—'}</p>}
                    </div>
                    <div>
                      <Label htmlFor="attribute-enum-options">Или inline enum_options</Label>
                      <Input id="attribute-enum-options" className="mono" value={attributeForm.enumOptions}
                        disabled={Boolean(attributeForm.enumType)}
                        onChange={e => setAttributeForm({ ...attributeForm, enumOptions: e.target.value })}
                        placeholder="active, archived" />
                      <p className="mt-1 text-xs text-muted-foreground">Через запятую или с новой строки. Используется, если enum-тип не выбран.</p>
                    </div>
                  </div>}
                  {attributeForm.dataType === 'ref' && <div><Label htmlFor="attribute-ref-targets">Целевые сущности</Label><Select id="attribute-ref-targets" multiple size={4} value={attributeForm.refTargets} onChange={e => setAttributeForm({ ...attributeForm, refTargets: Array.from(e.target.selectedOptions, option => option.value) })}>{entities.data?.map(entity => <option key={entity.code} value={entity.code}>{entity.code}</option>)}</Select><p className="mt-1 text-xs text-muted-foreground">Для нескольких целей удерживайте Ctrl или Cmd. Доступны только существующие сущности.</p></div>}
                  {attributeForm.dataType === 'composed' && <div><Label htmlFor="attribute-composed-type">Составной тип</Label>{composedTypes.isLoading ? <Loading label="Загрузка составных типов…" /> : composedTypes.error ? <ErrorAlert>{errorText(composedTypes.error)}</ErrorAlert> : <><Select id="attribute-composed-type" value={attributeForm.composedType} disabled={!composedTypes.data?.length} onChange={e => setAttributeForm({ ...attributeForm, composedType: e.target.value, maskingFields: [] })}><option value="">Выберите составной тип</option>{(composedTypes.data ?? []).filter(type => type.status !== 'archived' || type.code === attributeForm.composedType).map(type => <option key={type.code} value={type.code}>{type.code} — {type.name}{type.status === 'archived' ? ' (архив)' : ''}</option>)}</Select>{!composedTypes.data?.filter(type => type.status !== 'archived').length && <p className="mt-1 text-xs text-muted-foreground">Нет активных составных типов. Создайте их на странице «Типы данных».</p>}</>}</div>}
                  <div className="space-y-4 rounded-lg border bg-slate-50/70 p-4">
                    <div className="grid items-start gap-3 md:grid-cols-[120px_140px_190px_minmax(220px,1fr)]">
                      <div>
                        <Label htmlFor="attribute-required">Обязательность</Label>
                        <div className="flex h-9 items-center">
                          <input id="attribute-required" type="checkbox" className="h-4 w-4 accent-slate-700" checked={attributeForm.required}
                            onChange={e => setAttributeForm({ ...attributeForm, required: e.target.checked })} />
                        </div>
                      </div>
                      <div>
                        <Label htmlFor="attribute-multiple">Множественность</Label>
                        <div className="flex h-9 items-center">
                          <input id="attribute-multiple" type="checkbox" className="h-4 w-4 accent-slate-700" checked={attributeForm.multiple}
                            onChange={e => setAttributeForm({ ...attributeForm, multiple: e.target.checked,
                              matchKey: e.target.checked ? false : attributeForm.matchKey,
                              unique: e.target.checked ? false : attributeForm.unique })} />
                        </div>
                      </div>
                      <div title="Скрывать значения при чтении записей через API">
                        <Label htmlFor="attribute-masking">Маскирование</Label>
                        <Select id="attribute-masking" className="bg-white" value={attributeForm.maskingPolicy}
                          onChange={e => setAttributeForm({ ...attributeForm, maskingPolicy: e.target.value,
                            maskingFields: e.target.value === 'partial' ? attributeForm.maskingFields : [] })}>
                          <option value="none">Нет</option>
                          <option value="full">Полное</option>
                          <option value="partial" disabled={attributeForm.dataType !== 'composed'}>Частичное</option>
                        </Select>
                      </div>
                      <div title={regexSupported ? 'Проверка формата значения при создании и изменении записи' : 'Доступно для типов string, date, timestamp, enum и ref'}>
                        <Label htmlFor="attribute-regex">Проверка формата (regex)</Label>
                        <Input id="attribute-regex" className="mono bg-white" value={attributeForm.regex || ''} disabled={!regexSupported}
                          onChange={e => setAttributeForm({ ...attributeForm, regex: e.target.value })}
                          placeholder={regexSupported ? 'Например: ^\\d{10}$' : 'Недоступно для этого типа'} />
                      </div>
                    </div>
                    <div className="grid gap-3 border-t pt-3 md:grid-cols-3">
                      <label className="flex items-center gap-2 text-sm text-slate-700">
                        <input id="attribute-match-key" type="checkbox" className="h-4 w-4 accent-slate-700" checked={attributeForm.matchKey}
                          disabled={attributeForm.multiple || attributeForm.dataType === 'composed'}
                          onChange={e => setAttributeForm({ ...attributeForm, matchKey: e.target.checked })} />
                        Ключ матчинга (match_key)
                      </label>
                      <label className="flex items-center gap-2 text-sm text-slate-700">
                        <input id="attribute-unique" type="checkbox" className="h-4 w-4 accent-slate-700" checked={attributeForm.unique}
                          disabled={attributeForm.multiple || attributeForm.dataType === 'composed'}
                          onChange={e => setAttributeForm({ ...attributeForm, unique: e.target.checked })} />
                        Уникальный в сущности (unique_per_entity)
                      </label>
                      <label className="flex items-center gap-2 text-sm text-slate-700">
                        <input id="attribute-personal" type="checkbox" className="h-4 w-4 accent-slate-700" checked={attributeForm.personalData}
                          onChange={e => setAttributeForm({ ...attributeForm, personalData: e.target.checked })} />
                        Персональные данные (personal_data)
                      </label>
                    </div>
                    <div className="flex justify-end gap-2 border-t pt-3">
                      <Button type="button" variant="outline" onClick={resetAttributeForm}>Отмена</Button>
                      <Button type="submit">{editing ? 'Применить изменение' : 'Добавить в черновую версию'}</Button>
                    </div>
                  </div>
                  {attributeForm.maskingPolicy === 'partial' && <div className="flex flex-wrap items-center gap-2 rounded-lg border border-dashed bg-slate-50/40 px-3 py-2">
                    <span className="text-xs font-medium text-slate-600">Скрываемые поля</span>
                    {!attributeForm.composedType ? <span className="text-xs text-muted-foreground">Сначала выберите составной тип</span>
                      : !maskingFieldOptions.length ? <span className="text-xs text-muted-foreground">У выбранного типа нет полей</span>
                      : maskingFieldOptions.map(field => {
                        const checked = attributeForm.maskingFields.includes(field.code)
                        return <label key={field.code} title={field.name} className={cn('inline-flex cursor-pointer items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs transition-colors', checked ? 'border-slate-700 bg-slate-700 text-white' : 'bg-white text-slate-600 hover:border-slate-300')}>
                          <input type="checkbox" className="sr-only" checked={checked} onChange={e => setAttributeForm({ ...attributeForm, maskingFields: e.target.checked ? [...attributeForm.maskingFields, field.code] : attributeForm.maskingFields.filter(code => code !== field.code) })} />
                          <span className="mono">{field.code}</span>
                        </label>
                      })}
                  </div>}
                </form></div>
              </PanelContent></Panel>}
            </>}
          </>) : <Panel><PanelContent><Empty>Выберите сущность</Empty></PanelContent></Panel>}
        </div>
      </div>
    </div></>
}
