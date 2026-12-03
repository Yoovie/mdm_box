import { Fragment, useEffect, useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Plus, Upload } from 'lucide-react'
import { api, type Attribute, type ContentPackReport, type EntityVersion, type EntityVersionHistory } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Input, Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Badge } from '@/components/ui/badge'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { cn, formatDate } from '@/lib/utils'

const dataTypes = ['string', 'integer', 'decimal', 'boolean', 'date', 'timestamp', 'enum', 'ref', 'composed']
const codePattern = /^[a-z][a-z0-9_]{0,49}$/
const emptyAttributeForm = () => ({
  code: '', name: '', dataType: 'string', regex: '', enumOptions: '', refTargets: [] as string[],
  composedType: '', required: false, matchKey: false, unique: false, multiple: false,
})

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
function regexOf(attribute: Attribute) {
  if (!attribute.validation) return '—'
  try { return JSON.parse(attribute.validation).regex || '—' } catch { return attribute.validation }
}
function jsonList(value: string | null) {
  if (!value) return []
  try {
    const parsed = JSON.parse(value)
    return Array.isArray(parsed) ? parsed.map(String) : []
  } catch { return [] }
}
function typeDetails(attribute: Attribute) {
  if (attribute.data_type === 'enum') return jsonList(attribute.enum_options).join(', ') || '—'
  if (attribute.data_type === 'ref') return jsonList(attribute.ref_targets).join(', ') || '—'
  if (attribute.data_type === 'composed') return attribute.composed_type || '—'
  return '—'
}

function AttributesTable({ attributes }: { attributes: Attribute[] }) {
  if (!attributes.length) return <Empty>Атрибуты ещё не добавлены</Empty>
  return <Table><TableHeader><TableRow>
    <TableHead>Код</TableHead><TableHead>Тип</TableHead><TableHead>Параметры типа</TableHead><TableHead>Required</TableHead>
    <TableHead>Match key</TableHead><TableHead>Unique</TableHead><TableHead>Multiple</TableHead><TableHead>Regex</TableHead>
  </TableRow></TableHeader><TableBody>{attributes.map(attribute => <TableRow key={attribute.code}>
    <TableCell><div className="mono font-semibold">{attribute.code}</div><div className="text-xs text-muted-foreground">{attribute.name}</div></TableCell>
    <TableCell><Badge variant="outline">{attribute.data_type}</Badge></TableCell>
    <TableCell className="mono max-w-56 break-all text-xs">{typeDetails(attribute)}</TableCell>
    <TableCell>{attribute.required ? 'да' : 'нет'}</TableCell><TableCell>{attribute.match_key ? 'да' : 'нет'}</TableCell>
    <TableCell>{attribute.unique_per_entity ? 'да' : 'нет'}</TableCell><TableCell>{attribute.multiple ? 'да' : 'нет'}</TableCell><TableCell className="mono max-w-48 break-all">{regexOf(attribute)}</TableCell>
  </TableRow>)}</TableBody></Table>
}

function VersionPanel({ title, version }: { title: string; version: EntityVersion | null }) {
  return <Panel className="min-w-0"><PanelHeader><div className="flex items-center justify-between">
    <PanelTitle>{title}</PanelTitle><Badge variant={version ? 'secondary' : 'outline'}>{version ? `v${version.version}` : 'нет'}</Badge>
  </div></PanelHeader><PanelContent className="p-0"><AttributesTable attributes={version?.attributes || []} /></PanelContent></Panel>
}

function HistoryPanel({ versions }: { versions: EntityVersionHistory[] }) {
  const [expanded, setExpanded] = useState<number | null>(null)
  return <Panel><PanelHeader><PanelTitle>История версий</PanelTitle><PanelDescription>Полные снапшоты схемы, включая draft и superseded.</PanelDescription></PanelHeader><PanelContent className="p-0">
    {!versions.length ? <Empty>Версии не найдены</Empty> : <Table><TableHeader><TableRow><TableHead>Версия</TableHead><TableHead>Статус</TableHead><TableHead>Опубликована</TableHead><TableHead>Атрибутов</TableHead><TableHead /></TableRow></TableHeader><TableBody>
      {versions.map(version => <Fragment key={version.version}><TableRow>
        <TableCell className="mono font-semibold">v{version.version}</TableCell><TableCell><Badge variant={version.status === 'published' ? 'success' : 'secondary'}>{version.status}</Badge></TableCell>
        <TableCell className="mono text-xs">{version.published_at ? formatDate(version.published_at) : '—'}</TableCell><TableCell>{version.attributes.length}</TableCell>
        <TableCell><Button size="sm" variant="outline" onClick={() => setExpanded(expanded === version.version ? null : version.version)}>{expanded === version.version ? 'Скрыть атрибуты' : 'Показать атрибуты'}</Button></TableCell>
      </TableRow>{expanded === version.version && <TableRow><TableCell colSpan={5} className="bg-slate-50 p-3"><AttributesTable attributes={version.attributes} /></TableCell></TableRow>}</Fragment>)}
    </TableBody></Table>}
  </PanelContent></Panel>
}

function PackReport({ report }: { report: ContentPackReport }) {
  return <div className="space-y-3 border-t pt-4">
    <div className="flex flex-wrap gap-2"><Badge variant="secondary">{report.pack} {report.version}</Badge><Badge variant="outline">Shared types: {report.shared_types}</Badge><Badge variant="outline">Сущности: {report.entities}</Badge></div>
    {report.warnings.length > 0 && <details className="text-xs"><summary className="cursor-pointer font-medium">Предупреждения нормализации ({report.warnings.length})</summary><ul className="mt-2 list-disc space-y-1 pl-5 text-muted-foreground">{report.warnings.map((warning, index) => <li key={`${index}-${warning}`}>{warning}</li>)}</ul></details>}
  </div>
}

export function MetamodelPage() {
  const queryClient = useQueryClient()
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const sharedTypes = useQuery({ queryKey: ['shared-types'], queryFn: api.sharedTypes })
  const [selected, setSelected] = useState('')
  const [section, setSection] = useState<'current' | 'history'>('current')
  const [showCreate, setShowCreate] = useState(false)
  const [showPackImport, setShowPackImport] = useState(false)
  const [packFile, setPackFile] = useState<File | null>(null)
  const [packReport, setPackReport] = useState<ContentPackReport | null>(null)
  const [entityForm, setEntityForm] = useState({ code: '', name: '', keyPrefix: '' })
  const [attributeForm, setAttributeForm] = useState(emptyAttributeForm)
  const [formError, setFormError] = useState('')
  const [notice, setNotice] = useState('')
  const description = useQuery({ queryKey: ['entity', selected], queryFn: () => api.entity(selected), enabled: Boolean(selected) })
  const history = useQuery({
    queryKey: ['entity-versions', selected], queryFn: () => api.entityVersions(selected),
    enabled: Boolean(selected) && section === 'history',
  })

  useEffect(() => {
    if (entities.data?.length) setSelected(value => value || entities.data[0].code)
  }, [entities.data])

  function invalidate(code?: string) {
    void queryClient.invalidateQueries({ queryKey: ['entities'] })
    void queryClient.invalidateQueries({ queryKey: ['shared-types'] })
    if (code) {
      void queryClient.invalidateQueries({ queryKey: ['entity', code] })
      void queryClient.invalidateQueries({ queryKey: ['entity-versions', code] })
    }
  }
  function mutationError(error: unknown) { setFormError(errorText(error)); setNotice('') }

  const importPack = useMutation({
    mutationFn: () => api.importContentPack(packFile!),
    onSuccess: report => {
      setPackReport(report); setPackFile(null); setNotice(`Контент-пак ${report.pack} загружен`)
      setFormError(''); invalidate()
    },
    onError: mutationError,
  })
  const createEntity = useMutation({
    mutationFn: () => api.createEntity({ code: entityForm.code, name: entityForm.name, kind: 'flat', key_prefix: entityForm.keyPrefix }),
    onSuccess: result => { setSelected(result.code); setSection('current'); setEntityForm({ code: '', name: '', keyPrefix: '' }); setShowCreate(false); setNotice(`Сущность ${result.code} создана`); setFormError(''); invalidate(result.code) },
    onError: mutationError,
  })
  const createDraft = useMutation({
    mutationFn: () => api.createDraft(selected),
    onSuccess: result => { setNotice(`Создан draft v${result.version}`); setFormError(''); invalidate(selected) }, onError: mutationError,
  })
  const addAttribute = useMutation({
    mutationFn: () => {
      const enumOptions = attributeForm.enumOptions.split(/[\n,]+/).map(value => value.trim()).filter(Boolean)
      return api.addAttribute(selected, {
        code: attributeForm.code, name: attributeForm.name, data_type: attributeForm.dataType,
        required: attributeForm.required, match_key: attributeForm.matchKey, unique_per_entity: attributeForm.unique,
        personal_data: false, multiple: attributeForm.multiple,
        ref_targets: attributeForm.dataType === 'ref' ? attributeForm.refTargets : null,
        enum_options: attributeForm.dataType === 'enum' ? enumOptions : null,
        composed_type: attributeForm.dataType === 'composed' ? attributeForm.composedType : null,
        validation: attributeForm.regex ? { regex: attributeForm.regex } : null,
      })
    },
    onSuccess: () => { setAttributeForm(emptyAttributeForm()); setNotice('Атрибут добавлен в draft'); setFormError(''); invalidate(selected) }, onError: mutationError,
  })
  const publish = useMutation({
    mutationFn: () => api.publish(selected),
    onSuccess: result => { setNotice(`Опубликована версия ${result.published_version}`); setFormError(''); invalidate(selected) }, onError: mutationError,
  })

  function submitPack(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice(''); setPackReport(null)
    if (!packFile) return setFormError('Выберите ZIP-архив контент-пака')
    if (!packFile.name.toLowerCase().endsWith('.zip')) return setFormError('Контент-пак должен быть ZIP-архивом')
    importPack.mutate()
  }
  function submitEntity(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!codePattern.test(entityForm.code)) return setFormError('Код сущности: строчные латинские буквы, цифры и подчёркивания')
    if (!entityForm.name.trim()) return setFormError('Укажите название сущности')
    if (!/^[A-Z]{1,6}$/.test(entityForm.keyPrefix)) return setFormError('Префикс: 1–6 латинских заглавных букв')
    createEntity.mutate()
  }
  function submitAttribute(event: FormEvent) {
    event.preventDefault(); setFormError(''); setNotice('')
    if (!codePattern.test(attributeForm.code)) return setFormError('Некорректный код атрибута')
    if (!attributeForm.name.trim()) return setFormError('Укажите название атрибута')
    if (attributeForm.regex) { try { new RegExp(attributeForm.regex) } catch { return setFormError('Некорректное регулярное выражение') } }
    if (attributeForm.dataType === 'enum' && !attributeForm.enumOptions.split(/[\n,]+/).some(value => value.trim())) return setFormError('Добавьте хотя бы один вариант enum')
    if (attributeForm.dataType === 'ref') {
      if (!attributeForm.refTargets.length) return setFormError('Выберите хотя бы одну целевую сущность')
      const known = new Set(entities.data?.map(entity => entity.code))
      if (attributeForm.refTargets.some(target => !known.has(target))) return setFormError('Ссылка содержит несуществующую сущность')
    }
    if (attributeForm.dataType === 'composed' && !sharedTypes.data?.some(type => type.code === attributeForm.composedType)) return setFormError('Выберите существующий составной тип')
    addAttribute.mutate()
  }

  const draft = description.data?.draft ?? null
  return <><PageHeader title="Метамодель" description="Сущности, версии схемы и публикация физической модели" actions={<>
    <Button variant="outline" onClick={() => { setShowPackImport(!showPackImport); setFormError(''); setNotice('') }}><Upload className="h-4 w-4" />Загрузить контент-пак</Button>
    <Button onClick={() => { setShowCreate(!showCreate); setFormError(''); setNotice('') }}><Plus className="h-4 w-4" />Новая сущность</Button>
  </>} />
    <div className="space-y-5 p-6">
      {formError && <ErrorAlert>{formError}</ErrorAlert>}{notice && <SuccessAlert>{notice}</SuccessAlert>}
      {showPackImport && <Panel><PanelHeader><PanelTitle>Импорт контент-пака</PanelTitle><PanelDescription>ZIP с manifest.yaml и YAML-файлами. Сущности и shared types публикуются атомарно.</PanelDescription></PanelHeader><PanelContent className="space-y-4">
        <form onSubmit={submitPack} className="flex items-end gap-3"><div className="max-w-xl flex-1"><Label htmlFor="content-pack-file">ZIP-архив</Label><Input id="content-pack-file" type="file" accept=".zip,application/zip" onChange={event => { setPackFile(event.target.files?.[0] || null); setPackReport(null); setFormError('') }} /></div><Button type="submit" disabled={importPack.isPending}>{importPack.isPending ? 'Загрузка…' : 'Импортировать пакет'}</Button></form>
        {packReport && <PackReport report={packReport} />}
      </PanelContent></Panel>}
      {showCreate && <Panel><PanelHeader><PanelTitle>Новая сущность</PanelTitle><PanelDescription>После создания автоматически формируется первая draft-версия.</PanelDescription></PanelHeader><PanelContent>
        <form onSubmit={submitEntity} className="grid grid-cols-[1fr_1.5fr_160px_auto] items-end gap-3">
          <div><Label htmlFor="entity-code">Код</Label><Input id="entity-code" value={entityForm.code} onChange={e => setEntityForm({ ...entityForm, code: e.target.value })} placeholder="legal_entity" /></div>
          <div><Label htmlFor="entity-name">Название</Label><Input id="entity-name" value={entityForm.name} onChange={e => setEntityForm({ ...entityForm, name: e.target.value })} placeholder="Юридическое лицо" /></div>
          <div><Label htmlFor="entity-prefix">Префикс ключа</Label><Input id="entity-prefix" value={entityForm.keyPrefix} onChange={e => setEntityForm({ ...entityForm, keyPrefix: e.target.value })} placeholder="LE" /></div>
          <Button type="submit" disabled={createEntity.isPending}>{createEntity.isPending ? 'Создание…' : 'Создать'}</Button>
        </form>
      </PanelContent></Panel>}
      <Panel><PanelHeader><PanelTitle>Сущности</PanelTitle><PanelDescription>{entities.data?.length || 0} объектов метамодели</PanelDescription></PanelHeader><PanelContent className="p-0">
        {entities.isLoading ? <div className="px-4"><Loading /></div> : entities.error ? <div className="p-4"><ErrorAlert>{errorText(entities.error)}</ErrorAlert></div> : !entities.data?.length ? <div className="p-4"><Empty>Создайте первую сущность или загрузите контент-пак</Empty></div> :
          <Table><TableHeader><TableRow><TableHead>Код</TableHead><TableHead>Название</TableHead><TableHead>Тип</TableHead><TableHead>Префикс</TableHead><TableHead>Статус</TableHead></TableRow></TableHeader><TableBody>
            {entities.data.map(entity => <TableRow key={entity.code} onClick={() => { setSelected(entity.code); setFormError(''); setNotice('') }} className={cn('cursor-pointer', selected === entity.code && 'bg-slate-100 hover:bg-slate-100')}>
              <TableCell className="mono font-semibold">{entity.code}</TableCell><TableCell>{entity.name}</TableCell><TableCell>{entity.kind}</TableCell><TableCell className="mono">{entity.key_prefix}</TableCell><TableCell><Badge variant="secondary">{entity.status}</Badge></TableCell>
            </TableRow>)}
          </TableBody></Table>}
      </PanelContent></Panel>
      {selected && (description.isLoading ? <Loading label="Загрузка версий…" /> : description.error ? <ErrorAlert>{errorText(description.error)}</ErrorAlert> : description.data && <>
        <div className="flex w-fit rounded-md border bg-slate-50 p-1" role="tablist" aria-label="Разделы карточки сущности">
          <Button role="tab" aria-selected={section === 'current'} size="sm" variant={section === 'current' ? 'default' : 'ghost'} onClick={() => setSection('current')}>Текущая схема</Button>
          <Button role="tab" aria-selected={section === 'history'} size="sm" variant={section === 'history' ? 'default' : 'ghost'} onClick={() => setSection('history')}>История версий</Button>
        </div>
        {section === 'history' ? (history.isLoading ? <Loading label="Загрузка истории метамодели…" /> : history.error ? <ErrorAlert>{errorText(history.error)}</ErrorAlert> : history.data && <HistoryPanel versions={history.data} />) : <>
        <div className="flex items-center justify-between"><div><h2 className="text-lg font-semibold">{description.data.entity.name}</h2><div className="mono text-xs text-muted-foreground">{description.data.entity.code}</div></div>
          <div className="flex gap-2"><Button variant="outline" onClick={() => createDraft.mutate()} disabled={Boolean(draft) || createDraft.isPending} title={draft ? 'Draft уже существует' : 'Создать следующую версию'}>Создать draft</Button>
            <Button onClick={() => publish.mutate()} disabled={!draft || !draft.attributes.length || publish.isPending} title={!draft ? 'Сначала создайте draft' : !draft.attributes.length ? 'Добавьте хотя бы один атрибут' : 'Опубликовать draft'}>{publish.isPending ? 'Публикация…' : 'Опубликовать'}</Button></div></div>
        {!draft && <p className="-mt-3 text-xs text-muted-foreground">Публикация недоступна: нет draft-версии.</p>}
        <div className="grid grid-cols-2 gap-4"><VersionPanel title="Published" version={description.data.published} /><VersionPanel title="Draft" version={draft} /></div>
        {draft && <Panel><PanelHeader><PanelTitle>Добавить атрибут в draft v{draft.version}</PanelTitle></PanelHeader><PanelContent><form onSubmit={submitAttribute} className="space-y-4">
          <div className="grid grid-cols-4 gap-3"><div><Label htmlFor="attribute-code">Код</Label><Input id="attribute-code" value={attributeForm.code} onChange={e => setAttributeForm({ ...attributeForm, code: e.target.value })} /></div>
            <div><Label htmlFor="attribute-name">Название</Label><Input id="attribute-name" value={attributeForm.name} onChange={e => setAttributeForm({ ...attributeForm, name: e.target.value })} /></div>
            <div><Label htmlFor="attribute-type">Тип</Label><Select id="attribute-type" value={attributeForm.dataType} onChange={e => setAttributeForm({ ...attributeForm, dataType: e.target.value })}>{dataTypes.map(type => <option key={type}>{type}</option>)}</Select></div>
            <div><Label htmlFor="attribute-regex">Regex (необязательно)</Label><Input id="attribute-regex" className="mono" value={attributeForm.regex} onChange={e => setAttributeForm({ ...attributeForm, regex: e.target.value })} placeholder="^\d{10}$" /></div></div>
          {attributeForm.dataType === 'enum' && <div><Label htmlFor="attribute-enum-options">Варианты enum</Label><Textarea id="attribute-enum-options" value={attributeForm.enumOptions} onChange={e => setAttributeForm({ ...attributeForm, enumOptions: e.target.value })} placeholder="active, archived" /><p className="mt-1 text-xs text-muted-foreground">Разделяйте значения запятой или переводом строки.</p></div>}
          {attributeForm.dataType === 'ref' && <div><Label htmlFor="attribute-ref-targets">Целевые сущности</Label><Select id="attribute-ref-targets" multiple size={4} value={attributeForm.refTargets} onChange={e => setAttributeForm({ ...attributeForm, refTargets: Array.from(e.target.selectedOptions, option => option.value) })}>{entities.data?.map(entity => <option key={entity.code} value={entity.code}>{entity.code}</option>)}</Select><p className="mt-1 text-xs text-muted-foreground">Для нескольких целей удерживайте Ctrl или Cmd. Доступны только существующие сущности.</p></div>}
          {attributeForm.dataType === 'composed' && <div><Label htmlFor="attribute-composed-type">Составной тип</Label>{sharedTypes.isLoading ? <Loading label="Загрузка составных типов…" /> : sharedTypes.error ? <ErrorAlert>{errorText(sharedTypes.error)}</ErrorAlert> : <><Select id="attribute-composed-type" value={attributeForm.composedType} disabled={!sharedTypes.data?.length} onChange={e => setAttributeForm({ ...attributeForm, composedType: e.target.value })}><option value="">Выберите shared type</option>{sharedTypes.data?.map(type => <option key={type.code} value={type.code}>{type.code} — {type.name}</option>)}</Select>{!sharedTypes.data?.length && <p className="mt-1 text-xs text-muted-foreground">Нет shared types. Сначала загрузите контент-пак с их описанием.</p>}</>}</div>}
          <div className="flex items-center justify-between"><div className="flex gap-5">{([['required', 'Required'], ['matchKey', 'Match key'], ['unique', 'Unique per entity'], ['multiple', 'Множественное значение']] as const).map(([field, label]) => <label key={field} className="flex items-center gap-2 text-sm"><input type="checkbox" className="h-4 w-4 accent-slate-700" checked={attributeForm[field]} onChange={e => setAttributeForm({ ...attributeForm, [field]: e.target.checked })} />{label}</label>)}</div>
            <Button type="submit" disabled={addAttribute.isPending}>{addAttribute.isPending ? 'Добавление…' : 'Добавить атрибут'}</Button></div>
        </form></PanelContent></Panel>}
        </>}
      </>)}
    </div></>
}
