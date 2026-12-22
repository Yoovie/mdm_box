import { type FormEvent } from 'react'
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Archive, PencilLine, Play, Plus, X } from 'lucide-react'
import { api, type Attribute, type DqFinding, type DqRule, type DqRuleInput, type DqRunSummary } from '@/lib/api'
import { PageHeader } from '@/components/Layout'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input, Label, Select, Textarea } from '@/components/ui/input'
import { Panel, PanelContent, PanelDescription, PanelHeader, PanelTitle } from '@/components/ui/panel'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Empty, ErrorAlert, Loading, SuccessAlert } from '@/components/ui/alert'
import { usePageState } from '@/lib/pageState'

function errorText(error: unknown) { return error instanceof Error ? error.message : 'Неизвестная ошибка' }
function dateTime(value: string | null) { return value ? new Date(value).toLocaleString('ru-RU') : '—' }

const RULE_TYPES: { code: string; label: string; hint: string }[] = [
  { code: 'required', label: 'Обязательность', hint: '{}' },
  { code: 'regex', label: 'Регулярное выражение', hint: '{"pattern": "^\\\\d{10}$"}' },
  { code: 'length', label: 'Длина значения', hint: '{"min": 2, "max": 120}' },
  { code: 'range', label: 'Числовой диапазон', hint: '{"min": 0, "max": 100}' },
  { code: 'unique', label: 'Уникальность', hint: '{}' },
  { code: 'ref_exists', label: 'Ссылка существует', hint: '{}' },
  { code: 'freshness', label: 'Свежесть записи', hint: '{"max_days": 30}' },
]

interface RuleForm {
  name: string
  attribute: string
  ruleType: string
  severity: string
  params: string
  description: string
  status: string
}

const emptyForm: RuleForm = {
  name: '', attribute: '', ruleType: 'required', severity: 'error',
  params: '{}', description: '', status: 'active',
}

function nextRuleCode(prefix: string, attribute: string | null, existing: DqRule[]): string {
  const base = `${prefix}_${attribute || 'freshness'}_`
  let max = 0
  for (const rule of existing) {
    if (!rule.code.startsWith(base)) continue
    const suffix = rule.code.slice(base.length)
    if (/^\d+$/.test(suffix)) max = Math.max(max, Number(suffix))
  }
  return `${base}${max + 1}`
}

export function ChecksPage() {
  const queryClient = useQueryClient()
  const entities = useQuery({ queryKey: ['entities'], queryFn: api.entities })
  const activeEntities = (entities.data ?? []).filter(item => item.status !== 'archived')
  const [rulesEntity, setRulesEntity] = usePageState('checks.rulesEntity', '')
  const selectedEntity = rulesEntity || activeEntities[0]?.code || ''

  const [formOpen, setFormOpen] = usePageState('checks.formOpen.v2', false)
  const [editingCode, setEditingCode] = usePageState<string | null>('checks.editingCode.v2', null)
  const [form, setForm] = usePageState<RuleForm>('checks.form.v2', emptyForm)
  const [ruleError, setRuleError] = usePageState('checks.ruleError.v2', '')
  const [ruleNotice, setRuleNotice] = usePageState('checks.ruleNotice.v2', '')

  const [runEntity, setRunEntity] = usePageState('checks.runEntity', '')
  const [includeArchived, setIncludeArchived] = usePageState('checks.includeArchived', false)
  const [runResult, setRunResult] = usePageState<DqRunSummary | null>('checks.runResult.v2', null)
  const [viewedRun, setViewedRun] = usePageState<DqRunSummary | null>('checks.viewedRun.v2', null)
  const [runError, setRunError] = usePageState('checks.runError', '')

  const description = useQuery({
    queryKey: ['entity', selectedEntity],
    queryFn: () => api.entity(selectedEntity),
    enabled: Boolean(selectedEntity),
  })
  const attributes: Attribute[] = description.data?.published?.attributes || []
  const rules = useQuery({
    queryKey: ['dq-rules', selectedEntity],
    queryFn: () => api.dqRules(selectedEntity),
    enabled: Boolean(selectedEntity),
  })
  const history = useQuery({
    queryKey: ['dq-runs', runEntity],
    queryFn: () => api.checkRuns(runEntity || undefined, 20),
  })
  const entityPrefix = entities.data?.find(item => item.code === selectedEntity)?.key_prefix
    ?? selectedEntity.toUpperCase()
  const generatedCode = editingCode ?? nextRuleCode(entityPrefix, form.ruleType === 'freshness' ? null : form.attribute, rules.data ?? [])

  const shownRun = viewedRun || runResult
  const findings = useInfiniteQuery({
    queryKey: ['dq-findings', shownRun?.id],
    queryFn: ({ pageParam }) => api.checkRunFindings(shownRun!.id, 100, pageParam),
    initialPageParam: null as number | null,
    getNextPageParam: last => last.next_cursor === null ? undefined : last.next_cursor,
    enabled: Boolean(shownRun) && shownRun?.status === 'completed',
  })
  const findingItems = findings.data?.pages.flatMap(page => page.items) || []

  const saveRule = useMutation({
    mutationFn: (payload: DqRuleInput) => editingCode
      ? api.updateDqRule(editingCode, payload)
      : api.createDqRule(payload),
    onSuccess: result => {
      setFormOpen(false); setEditingCode(null); setForm(emptyForm); setRuleError('')
      setRuleNotice(`Правило ${result.code} сохранено`)
      void queryClient.invalidateQueries({ queryKey: ['dq-rules', selectedEntity] })
    },
    onError: error => { setRuleError(errorText(error)); setRuleNotice('') },
  })
  const archiveRule = useMutation({
    mutationFn: (code: string) => api.archiveDqRule(code),
    onSuccess: (_, code) => {
      setRuleError(''); setRuleNotice(`Правило ${code} архивировано`)
      void queryClient.invalidateQueries({ queryKey: ['dq-rules', selectedEntity] })
    },
    onError: error => { setRuleError(errorText(error)); setRuleNotice('') },
  })
  const runChecks = useMutation({
    mutationFn: () => api.runChecks({ entity_code: runEntity || undefined, include_archived: includeArchived }),
    onSuccess: data => {
      const maybeLegacy = data as DqRunSummary & { run?: DqRunSummary }
      setRunResult(maybeLegacy.run && !maybeLegacy.id ? maybeLegacy.run : data)
      setViewedRun(null); setRunError('')
      void queryClient.invalidateQueries({ queryKey: ['dq-runs', runEntity] })
    },
    onError: error => { setRunError(errorText(error)); setRunResult(null); setViewedRun(null) },
  })

  function openCreate() {
    setEditingCode(null); setForm(emptyForm); setRuleError(''); setRuleNotice(''); setFormOpen(true)
  }
  function openEdit(rule: DqRule) {
    setEditingCode(rule.code)
    setForm({
      name: rule.name, attribute: rule.attribute_code || '', ruleType: rule.rule_type,
      severity: rule.severity, params: JSON.stringify(rule.params ?? {}, null, 2),
      description: rule.description || '', status: rule.status,
    })
    setRuleError(''); setRuleNotice(''); setFormOpen(true)
  }
  function submitRule(event: FormEvent) {
    event.preventDefault(); setRuleError(''); setRuleNotice('')
    let params: unknown
    try { params = JSON.parse(form.params || '{}') } catch { return setRuleError('Параметры должны быть JSON-объектом') }
    if (!params || typeof params !== 'object' || Array.isArray(params)) return setRuleError('Параметры должны быть JSON-объектом')
    if (!form.name.trim()) return setRuleError('Укажите название правила')
    if (form.ruleType !== 'freshness' && !form.attribute) return setRuleError('Выберите атрибут')
    saveRule.mutate({
      code: generatedCode,
      name: form.name.trim(),
      entity_code: selectedEntity,
      attribute_code: form.ruleType === 'freshness' ? null : form.attribute,
      rule_type: form.ruleType,
      severity: form.severity,
      params: params as Record<string, unknown>,
      description: form.description.trim() || null,
      status: form.status,
    })
  }
  function changeRunEntity(value: string) {
    setRunEntity(value); setRunResult(null); setViewedRun(null); setRunError('')
  }
  const hint = RULE_TYPES.find(type => type.code === form.ruleType)?.hint || '{}'

  return <><PageHeader title="Проверки" description="DQ-правила и контроль качества данных по текущим версиям записей" />
    <div className="space-y-5 p-6">
      <Panel><PanelHeader><div className="flex items-center justify-between gap-3"><div>
        <PanelTitle>Правила</PanelTitle>
        <PanelDescription>Правила проверяют записи, не меняют данные и не пишут в outbox.</PanelDescription>
      </div><Button size="sm" onClick={openCreate} disabled={!selectedEntity}><Plus className="h-4 w-4" />Новое правило</Button></div></PanelHeader>
      <PanelContent>
        <div className="mb-4 max-w-xs"><Label htmlFor="dq-entity">Сущность</Label><Select id="dq-entity" value={selectedEntity} onChange={e => { setRulesEntity(e.target.value); setFormOpen(false); setRuleError(''); setRuleNotice('') }}><option value="">Выберите сущность</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
        {ruleError && <ErrorAlert className="mb-4">{ruleError}</ErrorAlert>}
        {ruleNotice && <SuccessAlert className="mb-4">{ruleNotice}</SuccessAlert>}
        {formOpen && <form onSubmit={submitRule} className="mb-5 space-y-3 rounded-md border bg-slate-50/60 p-4">
          <div className="flex items-center justify-between"><div className="text-sm font-semibold">{editingCode ? `Правило ${editingCode}` : 'Новое правило'} · код <span className="mono">{generatedCode}</span></div><Button type="button" size="sm" variant="ghost" onClick={() => setFormOpen(false)}><X className="h-4 w-4" /></Button></div>
          {description.isLoading ? <Loading label="Загрузка атрибутов…" />
            : description.error ? <ErrorAlert>{errorText(description.error)}</ErrorAlert>
              : <div className="grid grid-cols-2 gap-3">
                <div><Label htmlFor="rule-name">Название</Label><Input id="rule-name" value={form.name} onChange={e => setForm(f => ({ ...f, name: e.target.value }))} placeholder="Например: ИНН из 10 цифр" /></div>
                <div><Label htmlFor="rule-attribute">Атрибут</Label><Select id="rule-attribute" value={form.attribute} disabled={form.ruleType === 'freshness'} onChange={e => setForm(f => ({ ...f, attribute: e.target.value }))}><option value="">{form.ruleType === 'freshness' ? 'не требуется' : 'Выберите атрибут'}</option>{attributes.map(attribute => <option key={attribute.code} value={attribute.code}>{attribute.code} · {attribute.data_type}</option>)}</Select></div>
                <div><Label htmlFor="rule-type">Тип проверки</Label><Select id="rule-type" value={form.ruleType} onChange={e => setForm(f => ({ ...f, ruleType: e.target.value, attribute: e.target.value === 'freshness' ? '' : f.attribute }))}>{RULE_TYPES.map(type => <option key={type.code} value={type.code}>{type.label}</option>)}</Select></div>
                <div className="grid grid-cols-2 gap-3">
                  <div><Label htmlFor="rule-severity">Важность</Label><Select id="rule-severity" value={form.severity} onChange={e => setForm(f => ({ ...f, severity: e.target.value }))}><option value="error">error</option><option value="warning">warning</option></Select></div>
                  <div><Label htmlFor="rule-status">Статус</Label><Select id="rule-status" value={form.status} disabled={!editingCode} onChange={e => setForm(f => ({ ...f, status: e.target.value }))}><option value="active">active</option><option value="archived">archived</option></Select></div>
                </div>
              </div>}
          <div><Label htmlFor="rule-params">Параметры JSON</Label><Textarea id="rule-params" className="min-h-24 font-mono text-xs" value={form.params} onChange={e => setForm(f => ({ ...f, params: e.target.value }))} placeholder={hint} /></div>
          <div><Label htmlFor="rule-description">Описание</Label><Input id="rule-description" value={form.description} onChange={e => setForm(f => ({ ...f, description: e.target.value }))} /></div>
          <div className="flex gap-2"><Button type="submit" disabled={saveRule.isPending || description.isLoading || Boolean(description.error)}>{saveRule.isPending ? 'Сохранение…' : 'Сохранить правило'}</Button><Button type="button" variant="ghost" onClick={() => setFormOpen(false)}>Отмена</Button></div>
        </form>}
        {rules.isLoading ? <Loading label="Загрузка правил…" /> : rules.error ? <ErrorAlert>{errorText(rules.error)}</ErrorAlert> : !rules.data?.length ? <Empty>Для этой сущности правил пока нет</Empty> : <Table>
          <TableHeader><TableRow><TableHead>Код</TableHead><TableHead>Название</TableHead><TableHead>Тип</TableHead><TableHead>Атрибут</TableHead><TableHead>Важность</TableHead><TableHead>Статус</TableHead><TableHead>Параметры</TableHead><TableHead className="w-24" /></TableRow></TableHeader>
          <TableBody>{rules.data.map(rule => <TableRow key={rule.code}>
            <TableCell className="mono text-xs">{rule.code}</TableCell>
            <TableCell>{rule.name}</TableCell>
            <TableCell><Badge variant="secondary">{rule.rule_type}</Badge></TableCell>
            <TableCell className="mono text-xs">{rule.attribute_code || '—'}</TableCell>
            <TableCell><Badge variant={rule.severity === 'error' ? 'destructive' : 'warning'}>{rule.severity}</Badge></TableCell>
            <TableCell><Badge variant={rule.status === 'active' ? 'success' : 'secondary'}>{rule.status}</Badge></TableCell>
            <TableCell className="mono max-w-56 break-all text-xs">{JSON.stringify(rule.params)}</TableCell>
            <TableCell><div className="flex gap-1"><Button size="sm" variant="ghost" className="h-8 w-8 p-0" title="Изменить" onClick={() => openEdit(rule)}><PencilLine className="h-4 w-4" /></Button>{rule.status === 'active' && <Button size="sm" variant="ghost" className="h-8 w-8 p-0 text-red-600" title="Архивировать" disabled={archiveRule.isPending} onClick={() => { if (confirm(`Архивировать правило ${rule.code}?`)) archiveRule.mutate(rule.code) }}><Archive className="h-4 w-4" /></Button>}</div></TableCell>
          </TableRow>)}</TableBody></Table>}
      </PanelContent></Panel>

      <Panel><PanelHeader><PanelTitle>Запуск проверки</PanelTitle><PanelDescription>Проверяются текущие версии записей по активным правилам сущности.</PanelDescription></PanelHeader><PanelContent>
        <div className="grid grid-cols-[280px_auto_auto] items-end gap-3">
          <div><Label htmlFor="dq-run-entity">Сущность</Label><Select id="dq-run-entity" value={runEntity} onChange={e => changeRunEntity(e.target.value)}><option value="">Все сущности с правилами</option>{activeEntities.map(item => <option key={item.code} value={item.code}>{item.code}</option>)}</Select></div>
          <label className="flex h-9 items-center gap-2 text-sm"><input type="checkbox" checked={includeArchived} onChange={e => setIncludeArchived(e.target.checked)} />включая архивные</label>
          <Button onClick={() => runChecks.mutate()} disabled={runChecks.isPending}><Play className="h-4 w-4" />{runChecks.isPending ? 'Проверка…' : 'Запустить'}</Button>
        </div>
        {runError && <ErrorAlert className="mt-4">{runError}</ErrorAlert>}
        {shownRun && <>
          <div className="mt-4 grid grid-cols-4 gap-3">{[['Записей', shownRun.records_checked], ['Правил', shownRun.rules_checked], ['Нарушений', shownRun.findings], ['Ошибок', shownRun.errors]].map(([label, value]) => <div key={label} className="rounded-md border px-3 py-2"><div className="text-[11px] uppercase tracking-wide text-muted-foreground">{label}</div><div className="font-mono text-xl font-semibold">{value}</div></div>)}</div>
          <div className="mt-2 text-xs text-muted-foreground">Запуск {dateTime(shownRun.started_at)} · {shownRun.entity_code || 'все сущности'} · {shownRun.status}</div>
          {shownRun.status === 'failed'
            ? <ErrorAlert className="mt-3">Проверка завершилась ошибкой: {shownRun.error_message || 'нет описания'}</ErrorAlert>
            : findings.isLoading ? <div className="mt-3"><Loading label="Загрузка нарушений…" /></div>
              : findings.error ? <ErrorAlert className="mt-3">{errorText(findings.error)}</ErrorAlert>
                : findingItems.length ? <div className="mt-3"><FindingsTable findings={findingItems} />{findings.hasNextPage && <div className="mt-3 flex justify-center"><Button variant="outline" onClick={() => void findings.fetchNextPage()} disabled={findings.isFetchingNextPage}>{findings.isFetchingNextPage ? 'Загрузка…' : 'Показать ещё'}</Button></div>}</div>
                  : <SuccessAlert className="mt-3">Нарушений не найдено</SuccessAlert>}
        </>}
      </PanelContent></Panel>

      <Panel><PanelHeader><PanelTitle>История запусков</PanelTitle><PanelDescription>Последние 20 запусков; откройте строку, чтобы посмотреть findings.</PanelDescription></PanelHeader><PanelContent className="p-0">
        {history.isLoading ? <div className="p-4"><Loading label="Загрузка истории…" /></div> : history.error ? <div className="p-4"><ErrorAlert>{errorText(history.error)}</ErrorAlert></div> : !history.data?.length ? <div className="p-4"><Empty>Запусков ещё не было</Empty></div> : <Table>
          <TableHeader><TableRow><TableHead>Начало</TableHead><TableHead>Сущность</TableHead><TableHead>Статус</TableHead><TableHead>Записей</TableHead><TableHead>Нарушений</TableHead><TableHead className="w-24" /></TableRow></TableHeader>
          <TableBody>{history.data.map(run => <TableRow key={run.id}>
            <TableCell className="text-xs">{dateTime(run.started_at)}</TableCell>
            <TableCell className="mono text-xs">{run.entity_code || 'все'}</TableCell>
            <TableCell><Badge variant={run.status === 'completed' ? 'success' : run.status === 'failed' ? 'destructive' : 'secondary'}>{run.status}</Badge></TableCell>
            <TableCell className="mono text-xs">{run.records_checked}</TableCell>
            <TableCell className="mono text-xs">{run.findings}</TableCell>
            <TableCell><Button size="sm" variant="ghost" onClick={() => { setViewedRun(run); setRunError('') }}>Открыть</Button></TableCell>
          </TableRow>)}</TableBody></Table>}
      </PanelContent></Panel>
    </div></>
}

function FindingsTable({ findings }: { findings: DqFinding[] }) {
  return <Table><TableHeader><TableRow><TableHead>Важность</TableHead><TableHead>Правило</TableHead><TableHead>Сущность</TableHead><TableHead>Golden key</TableHead><TableHead>Атрибут</TableHead><TableHead>Сообщение</TableHead></TableRow></TableHeader><TableBody>{findings.map((finding, index) => <TableRow key={`${finding.rule_code}-${finding.golden_key || ''}-${index}`}><TableCell><Badge variant={finding.severity === 'error' ? 'destructive' : 'warning'}>{finding.severity}</Badge></TableCell><TableCell className="mono text-xs">{finding.rule_code}</TableCell><TableCell className="mono text-xs">{finding.entity_code}</TableCell><TableCell className="mono text-xs">{finding.golden_key || '—'}</TableCell><TableCell className="mono text-xs">{finding.attribute_code || '—'}</TableCell><TableCell className="text-red-800">{finding.message}</TableCell></TableRow>)}</TableBody></Table>
}
