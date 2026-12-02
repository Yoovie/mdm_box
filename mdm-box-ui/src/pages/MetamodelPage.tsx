import { useEffect, useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Plus } from 'lucide-react'
import { api, type Attribute, type EntityVersion } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Button } from '@/components/ui/button'
import { Input, Label, Select } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Badge } from '@/components/ui/badge'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { cn } from '@/lib/utils'

const dataTypes = ['string', 'integer', 'decimal', 'boolean', 'date', 'timestamp', 'enum', 'ref', 'composed']
const codePattern = /^[a-z][a-z0-9_]{0,49}$/

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
function regexOf(attribute: Attribute) {
  if (!attribute.validation) return '—'
  try { return JSON.parse(attribute.validation).regex || '—' } catch { return attribute.validation }
}

function AttributesTable({ attributes }: { attributes: Attribute[] }) {
  if (!attributes.length) return <Empty>Атрибуты ещё не добавлены</Empty>
  return <Table><TableHeader><TableRow>
    <TableHead>Код</TableHead><TableHead>Тип</TableHead><TableHead>Required</TableHead>
    <TableHead>Match key</TableHead><TableHead>Unique</TableHead><TableHead>Regex</TableHead>
  </TableRow></TableHeader><TableBody>{attributes.map(attribute => <TableRow key={attribute.code}>
    <TableCell><div className="mono font-semibold">{attribute.code}</div><div className="text-xs text-muted-foreground">{attribute.name}</div></TableCell>
    <TableCell><Badge variant="outline">{attribute.dataType}</Badge></TableCell>
    <TableCell>{attribute.required ? 'да' : 'нет'}</TableCell><TableCell>{attribute.matchKey ? 'да' : 'нет'}</TableCell>
    <TableCell>{attribute.uniquePerEntity ? 'да' : 'нет'}</TableCell><TableCell className="mono max-w-48 break-all">{regexOf(attribute)}</TableCell>
  </TableRow>)}</TableBody></Table>
}

function VersionPanel({ title, version }: { title: string; version: EntityVersion | null }) {
  return <Panel className="min-w-0"><PanelHeader><div className="flex items-center justify-between">
    <PanelTitle>{title}</PanelTitle><Badge variant={version ? 'secondary' : 'outline'}>{version ? `v${version.version}` : 'нет'}</Badge>
  </div></PanelHeader><PanelContent className="p-0"><AttributesTable attributes={version?.attributes || []} /></PanelContent></Panel>
}

export function MetamodelPage() {
  const queryClient = useQueryClient()
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const [selected, setSelected] = useState('')
  const [showCreate, setShowCreate] = useState(false)
  const [entityForm, setEntityForm] = useState({ code: '', name: '', keyPrefix: '' })
  const [attributeForm, setAttributeForm] = useState({ code: '', name: '', dataType: 'string', regex: '', required: false, matchKey: false, unique: false })
  const [formError, setFormError] = useState('')
  const [notice, setNotice] = useState('')
  const description = useQuery({ queryKey: ['entity', selected], queryFn: () => api.entity(selected), enabled: Boolean(selected) })

  useEffect(() => {
    if (entities.data?.length) setSelected(value => value || entities.data[0].code)
  }, [entities.data])

  function invalidate(code: string) {
    void queryClient.invalidateQueries({ queryKey: ['entities'] })
    void queryClient.invalidateQueries({ queryKey: ['entity', code] })
  }
  function mutationError(error: unknown) { setFormError(errorText(error)); setNotice('') }

  const createEntity = useMutation({
    mutationFn: () => api.createEntity({ code: entityForm.code, name: entityForm.name, kind: 'flat', key_prefix: entityForm.keyPrefix }),
    onSuccess: result => { setSelected(result.code); setEntityForm({ code: '', name: '', keyPrefix: '' }); setShowCreate(false); setNotice(`Сущность ${result.code} создана`); setFormError(''); invalidate(result.code) },
    onError: mutationError,
  })
  const createDraft = useMutation({
    mutationFn: () => api.createDraft(selected),
    onSuccess: result => { setNotice(`Создан draft v${result.version}`); setFormError(''); invalidate(selected) }, onError: mutationError,
  })
  const addAttribute = useMutation({
    mutationFn: () => api.addAttribute(selected, {
      code: attributeForm.code, name: attributeForm.name, data_type: attributeForm.dataType,
      required: attributeForm.required, match_key: attributeForm.matchKey, unique_per_entity: attributeForm.unique,
      personal_data: false, ref_targets: null, enum_options: null, composed_type: null,
      validation: attributeForm.regex ? { regex: attributeForm.regex } : null,
    }),
    onSuccess: () => { setAttributeForm({ code: '', name: '', dataType: 'string', regex: '', required: false, matchKey: false, unique: false }); setNotice('Атрибут добавлен в draft'); setFormError(''); invalidate(selected) }, onError: mutationError,
  })
  const publish = useMutation({
    mutationFn: () => api.publish(selected),
    onSuccess: result => { setNotice(`Опубликована версия ${result.published_version}`); setFormError(''); invalidate(selected) }, onError: mutationError,
  })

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
    addAttribute.mutate()
  }

  const draft = description.data?.draft ?? null
  return <><PageHeader title="Метамодель" description="Сущности, версии схемы и публикация физической модели" actions={<Button onClick={() => { setShowCreate(!showCreate); setFormError(''); setNotice('') }}><Plus className="h-4 w-4" />Новая сущность</Button>} />
    <div className="space-y-5 p-6">
      {formError && <ErrorAlert>{formError}</ErrorAlert>}{notice && <SuccessAlert>{notice}</SuccessAlert>}
      {showCreate && <Panel><PanelHeader><PanelTitle>Новая сущность</PanelTitle><PanelDescription>После создания автоматически формируется первая draft-версия.</PanelDescription></PanelHeader><PanelContent>
        <form onSubmit={submitEntity} className="grid grid-cols-[1fr_1.5fr_160px_auto] items-end gap-3">
          <div><Label htmlFor="entity-code">Код</Label><Input id="entity-code" value={entityForm.code} onChange={e => setEntityForm({ ...entityForm, code: e.target.value })} placeholder="legal_entity" /></div>
          <div><Label htmlFor="entity-name">Название</Label><Input id="entity-name" value={entityForm.name} onChange={e => setEntityForm({ ...entityForm, name: e.target.value })} placeholder="Юридическое лицо" /></div>
          <div><Label htmlFor="entity-prefix">Префикс ключа</Label><Input id="entity-prefix" value={entityForm.keyPrefix} onChange={e => setEntityForm({ ...entityForm, keyPrefix: e.target.value })} placeholder="LE" /></div>
          <Button type="submit" disabled={createEntity.isPending}>{createEntity.isPending ? 'Создание…' : 'Создать'}</Button>
        </form>
      </PanelContent></Panel>}
      <Panel><PanelHeader><PanelTitle>Сущности</PanelTitle><PanelDescription>{entities.data?.length || 0} объектов метамодели</PanelDescription></PanelHeader><PanelContent className="p-0">
        {entities.isLoading ? <div className="px-4"><Loading /></div> : entities.error ? <div className="p-4"><ErrorAlert>{errorText(entities.error)}</ErrorAlert></div> : !entities.data?.length ? <div className="p-4"><Empty>Создайте первую сущность</Empty></div> :
          <Table><TableHeader><TableRow><TableHead>Код</TableHead><TableHead>Название</TableHead><TableHead>Тип</TableHead><TableHead>Префикс</TableHead><TableHead>Статус</TableHead></TableRow></TableHeader><TableBody>
            {entities.data.map(entity => <TableRow key={entity.code} onClick={() => { setSelected(entity.code); setFormError(''); setNotice('') }} className={cn('cursor-pointer', selected === entity.code && 'bg-slate-100 hover:bg-slate-100')}>
              <TableCell className="mono font-semibold">{entity.code}</TableCell><TableCell>{entity.name}</TableCell><TableCell>{entity.kind}</TableCell><TableCell className="mono">{entity.keyPrefix}</TableCell><TableCell><Badge variant="secondary">{entity.status}</Badge></TableCell>
            </TableRow>)}
          </TableBody></Table>}
      </PanelContent></Panel>
      {selected && (description.isLoading ? <Loading label="Загрузка версий…" /> : description.error ? <ErrorAlert>{errorText(description.error)}</ErrorAlert> : description.data && <>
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
          <div className="flex items-center justify-between"><div className="flex gap-5">{([['required', 'Required'], ['matchKey', 'Match key'], ['unique', 'Unique per entity']] as const).map(([field, label]) => <label key={field} className="flex items-center gap-2 text-sm"><input type="checkbox" className="h-4 w-4 accent-slate-700" checked={attributeForm[field]} onChange={e => setAttributeForm({ ...attributeForm, [field]: e.target.checked })} />{label}</label>)}</div>
            <Button type="submit" disabled={addAttribute.isPending}>{addAttribute.isPending ? 'Добавление…' : 'Добавить атрибут'}</Button></div>
        </form></PanelContent></Panel>}
      </>)}
    </div></>
}
