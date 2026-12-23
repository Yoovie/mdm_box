const API_BASE = import.meta.env.DEV ? 'http://localhost:8080' : ''

export class ApiError extends Error {
  public status: number
  constructor(message: string, status: number) {
    super(message)
    this.name = 'ApiError'
    this.status = status
  }
}

function friendlyApiMessage(message: string, status: number, path: string): string {
  if (status === 404 && /no static resource/i.test(message)) {
    const endpoint = path.split('?')[0]
    return `API-метод ${endpoint} не найден на сервере. Возможно, бэкенд запущен в старой версии — перезапустите его и повторите действие.`
  }
  return message
}

async function request<T>(path: string, init?: RequestInit, acceptedErrorStatuses: number[] = []): Promise<T> {
  const response = await fetch(`${API_BASE}${path}`, init)
  if (!response.ok && !acceptedErrorStatuses.includes(response.status)) {
    const text = await response.text()
    let message = text
    try {
      const body = JSON.parse(text) as { message?: string; error?: string; detail?: string }
      message = body.message || body.detail || body.error || text
    } catch { /* текст ошибки уже получен */ }
    throw new ApiError(friendlyApiMessage(message, response.status, path) || `HTTP ${response.status}`, response.status)
  }
  if (response.status === 204) return undefined as T
  return response.json() as Promise<T>
}

async function requestBlob(path: string, init?: RequestInit): Promise<{ blob: Blob; filename: string; rows: number }> {
  const response = await fetch(`${API_BASE}${path}`, init)
  if (!response.ok) {
    const text = await response.text()
    let message = text
    try {
      const body = JSON.parse(text) as { message?: string; error?: string; detail?: string }
      message = body.message || body.detail || body.error || text
    } catch { /* текст ошибки уже получен */ }
    throw new ApiError(friendlyApiMessage(message, response.status, path) || `HTTP ${response.status}`, response.status)
  }
  const disposition = response.headers.get('Content-Disposition') || ''
  const match = /filename="?([^";]+)"?/.exec(disposition)
  return {
    blob: await response.blob(),
    filename: match ? decodeURIComponent(match[1]) : 'export.csv',
    rows: Number(response.headers.get('X-Export-Rows') || 0),
  }
}

function json(method: string, body: unknown): RequestInit {
  return { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }
}

export interface Entity {
  code: string
  name: string
  kind: string
  key_prefix: string
  status: string
}
export interface Attribute {
  code: string
  name: string
  data_type: string
  required: boolean
  match_key: boolean
  unique_per_entity: boolean
  personal_data: boolean
  multiple: boolean
  ref_targets: string | null
  enum_options: string | null
  enum_type: string | null
  composed_type: string | null
  validation: string | null
  masking_policy: string
  masking_fields: string | null
  deprecated: boolean
}
export interface ComposedType {
  code: string
  name: string
  fields: string
  status?: string
}
export interface EnumType {
  code: string
  name: string
  options: string[]
  status?: string
}
export interface ContentPackReport {
  pack: string
  version: string
  composed_types: number
  entities: number
  warnings: string[]
}
export interface EntityVersion {
  version: number
  attributes: Attribute[]
}
export interface EntityVersionHistory extends EntityVersion {
  status: string
  published_at: string | null
  valid_to: string | null
}
export interface EntityDescription {
  entity: Entity
  published: EntityVersion | null
  draft: EntityVersion | null
}
export interface RecordData {
  golden_key: string
  record_status: string
  record_version: number
  workflow_status: string
  status: string
  entity_version: number
  valid_from: string
  valid_to: string | null
  attributes: Record<string, unknown>
}
export interface RecordListItem {
  golden_key: string
  status: string
  record_version: number
  valid_from: string
  attributes: Record<string, unknown>
}
export interface RecordListPage {
  items: RecordListItem[]
  next_cursor: number | null
}
export interface RecordListParams {
  limit: number
  cursor?: string | null
  status?: string
  filters?: Record<string, string>
}
export interface RecordVersionData {
  record_version: number
  valid_from: string
  valid_to: string | null
  workflow_status: string
  status: string
  entity_version: number
  author: string | null
  change_reason: string | null
  attributes: Record<string, unknown>
}
export interface CreateResult {
  result: 'OK_NEW' | 'OK_EXISTING' | 'PENDING' | 'REJECTED'
  golden_key: string | null
  errors: string[] | null
}
export interface UpdateResult { golden_key: string; record_version: number; entity_version: number }
export interface PendingRequest {
  id: string
  request_source_system: string
  request_id: string
  entity_code: string
  attributes: string
  matched_golden_key: string
  matched_attribute_code: string
  conflict_type: 'archived_key' | 'planned_key'
  status: 'pending' | 'resolved' | 'rejected'
  resolution: string | null
  result_golden_key: string | null
  author: string | null
  reason: string | null
  created_at: string
  resolved_at: string | null
}
export interface DeactivateInput {
  request_source_system: string
  request_id?: string
  author: string
  change_reason: string
}
export interface DeactivateResult { golden_key: string; status: string; record_version: number }
export interface CsvRow {
  row: number
  request_id: string
  result: 'OK_NEW' | 'OK_UPDATED' | 'OK_ARCHIVED' | 'OK_EXISTING' | 'PENDING' | 'REJECTED' | 'ERROR'
  golden_key: string | null
  record_version?: number | null
  errors: string[] | null
}
export interface CsvReport {
  file: string
  total: number
  succeeded: number
  pending: number
  rejected: number
  failed: number
  rows: CsvRow[]
}
export interface DqRule {
  code: string
  name: string
  entity_code: string
  attribute_code: string | null
  rule_type: string
  severity: string
  params: Record<string, unknown>
  description: string | null
  status: string
  created_at: string
  updated_at: string
}
export interface DqRuleInput {
  code?: string
  name: string
  entity_code: string
  attribute_code?: string | null
  rule_type: string
  severity: string
  params: Record<string, unknown>
  description?: string | null
  status?: string
}
export interface DqFinding {
  rule_code: string
  rule_name: string
  severity: string
  entity_code: string
  golden_key: string | null
  attribute_code: string | null
  message: string
}
export interface DqRunSummary {
  id: string
  entity_code: string | null
  status: string
  started_at: string
  finished_at: string | null
  records_checked: number
  rules_checked: number
  findings: number
  errors: number
  error_message: string | null
}
export interface DqFindingPage {
  items: DqFinding[]
  next_cursor: number | null
}
export interface StewardTask {
  id: string
  task_type: string
  entity_code: string
  attribute_code: string | null
  rule_code: string | null
  details: Record<string, unknown>
  status: string
  author: string | null
  resolution: string | null
  reason: string | null
  created_at: string
  resolved_at: string | null
}
export interface OutboxEvent {
  message_id: string
  event_type: string
  entity_type: string
  entity_key: string
  record_version: number | null
  entity_version: number
  source_system: string | null
  schema_version: number
  payload: Record<string, unknown>
  occurred_at: string
  published_at: string | null
}
export interface AttributeInput {
  code: string
  name: string
  data_type: string
  required: boolean
  match_key: boolean
  unique_per_entity: boolean
  personal_data: boolean
  multiple: boolean
  ref_targets: string[] | null
  enum_options: string[] | null
  enum_type: string | null
  composed_type: string | null
  validation: { regex: string } | null
  masking_policy: string
  masking_fields: string[] | null
}
export interface UpdateInput {
  expected_version: number
  request_source_system: string
  request_id?: string
  author: string
  change_reason: string
  valid_from?: string
  attributes: Record<string, unknown>
}

export const api = {
  entities: () => request<Entity[]>('/api/metamodel/entities'),
  composedTypes: () => request<ComposedType[]>('/api/metamodel/composed-types'),
  createComposedType: (body: { code: string; name: string; fields: unknown[] }) =>
    request<{ code: string }>('/api/metamodel/composed-types', json('POST', body)),
  updateComposedType: (code: string, body: { code?: string; name: string; fields: unknown[] }) =>
    request<{ code: string }>(`/api/metamodel/composed-types/${encodeURIComponent(code)}`, json('PUT', body)),
  deleteComposedType: (code: string) =>
    request<{ deleted: string }>(`/api/metamodel/composed-types/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  archiveComposedType: (code: string) =>
    request<{ archived: string }>(`/api/metamodel/composed-types/${encodeURIComponent(code)}/archive`, json('POST', {})),
  unarchiveComposedType: (code: string) =>
    request<{ unarchived: string }>(`/api/metamodel/composed-types/${encodeURIComponent(code)}/unarchive`, json('POST', {})),
  enumTypes: () => request<EnumType[]>('/api/metamodel/enum-types'),
  createEnumType: (body: { code: string; name: string; options: string[] }) =>
    request<{ code: string }>('/api/metamodel/enum-types', json('POST', body)),
  updateEnumType: (code: string, body: { code?: string; name: string; options: string[] }) =>
    request<{ code: string }>(`/api/metamodel/enum-types/${encodeURIComponent(code)}`, json('PUT', body)),
  deleteEnumType: (code: string) =>
    request<{ deleted: string }>(`/api/metamodel/enum-types/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  archiveEnumType: (code: string) =>
    request<{ archived: string }>(`/api/metamodel/enum-types/${encodeURIComponent(code)}/archive`, json('POST', {})),
  unarchiveEnumType: (code: string) =>
    request<{ unarchived: string }>(`/api/metamodel/enum-types/${encodeURIComponent(code)}/unarchive`, json('POST', {})),
  importContentPack: (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return request<ContentPackReport>('/api/metamodel/content-pack', { method: 'POST', body: form })
  },
  entity: (code: string) => request<EntityDescription>(`/api/metamodel/entities/${encodeURIComponent(code)}`),
  entityVersions: (code: string) => request<EntityVersionHistory[]>(
    `/api/metamodel/entities/${encodeURIComponent(code)}/versions`),
  createEntity: (body: { code: string; name: string; kind: string; key_prefix: string }) =>
    request<{ code: string }>('/api/metamodel/entities', json('POST', body)),
  createDraft: (code: string) => request<{ version: number }>(`/api/metamodel/entities/${code}/draft`, json('POST', {})),
  saveDraft: (code: string, attributes: AttributeInput[]) =>
    request<{ version: number }>(`/api/metamodel/entities/${encodeURIComponent(code)}/draft`, json('PUT', { attributes })),
  deleteDraft: (code: string) => request<{ deleted_version: number }>(`/api/metamodel/entities/${encodeURIComponent(code)}/draft`, { method: 'DELETE' }),
  addAttribute: (code: string, body: AttributeInput) =>
    request<{ added: string }>(`/api/metamodel/entities/${code}/attributes`, json('POST', body)),
  updateAttribute: (code: string, attrCode: string, body: AttributeInput) =>
    request<{ updated: string }>(`/api/metamodel/entities/${encodeURIComponent(code)}/draft/attributes/${encodeURIComponent(attrCode)}`, json('PUT', body)),
  deleteAttribute: (code: string, attrCode: string) =>
    request<{ deleted: string }>(`/api/metamodel/entities/${encodeURIComponent(code)}/draft/attributes/${encodeURIComponent(attrCode)}`, { method: 'DELETE' }),
  publish: (code: string) => request<{ published_version: number; dq_tasks_created: number }>(`/api/metamodel/entities/${code}/publish`, json('POST', {})),
  records: (entity: string, params: RecordListParams) => {
    const query = new URLSearchParams({ limit: String(params.limit) })
    if (params.cursor) query.set('cursor', params.cursor)
    if (params.status) query.set('status', params.status)
    for (const [code, value] of Object.entries(params.filters || {})) query.set(code, value)
    return request<RecordListPage>(`/api/records/${encodeURIComponent(entity)}?${query}`)
  },
  record: (entity: string, key: string, asOf?: string) => request<RecordData>(
    `/api/records/${encodeURIComponent(entity)}/${encodeURIComponent(key)}${asOf ? `?asOf=${encodeURIComponent(asOf)}` : ''}`),
  recordVersions: (entity: string, key: string) => request<RecordVersionData[]>(
    `/api/records/${encodeURIComponent(entity)}/${encodeURIComponent(key)}/versions`),
  createRequest: (body: { request_source_system: string; request_id: string; entity_code: string; attributes: Record<string, unknown> }) =>
    request<CreateResult>('/api/records/create-request', json('POST', body), [422]),
  pendingRequests: (status = 'pending') =>
    request<PendingRequest[]>(`/api/steward/pending-requests?status=${encodeURIComponent(status)}`),
  reactivatePending: (id: string, body: { author: string; reason: string }) =>
    request<PendingRequest>(`/api/steward/pending-requests/${encodeURIComponent(id)}/reactivate`, json('POST', body)),
  replacePendingKey: (id: string, body: { author: string; reason: string; new_value: unknown }) =>
    request<PendingRequest>(`/api/steward/pending-requests/${encodeURIComponent(id)}/replace-key`, json('POST', body)),
  cancelPlannedAcceptCreate: (id: string, body: { author: string; reason: string }) =>
    request<PendingRequest>(`/api/steward/pending-requests/${encodeURIComponent(id)}/cancel-planned-accept-create`, json('POST', body)),
  rejectPending: (id: string, body: { author: string; reason: string }) =>
    request<PendingRequest>(`/api/steward/pending-requests/${encodeURIComponent(id)}/reject`, json('POST', body)),
  updateRecord: (entity: string, key: string, body: UpdateInput) =>
    request<UpdateResult>(`/api/records/${encodeURIComponent(entity)}/${encodeURIComponent(key)}`, json('PUT', body)),
  patchRecord: (entity: string, key: string, body: UpdateInput) =>
    request<UpdateResult>(`/api/records/${encodeURIComponent(entity)}/${encodeURIComponent(key)}`, json('PATCH', body)),
  deactivateRecord: (entity: string, key: string, body: DeactivateInput) =>
    request<DeactivateResult>(`/api/records/${encodeURIComponent(entity)}/${encodeURIComponent(key)}/deactivate`, json('POST', body)),
  cancelVersion: (entity: string, key: string, version: number) => request<void>(
    `/api/records/${encodeURIComponent(entity)}/${encodeURIComponent(key)}/versions/${version}`, { method: 'DELETE' }),
  importCsv: (file: File, requestSourceSystem: string, entityCode: string) => {
    const form = new FormData()
    form.append('file', file)
    form.append('request_source_system', requestSourceSystem)
    form.append('entity_code', entityCode)
    return request<CsvReport>('/api/records/import/csv', { method: 'POST', body: form })
  },
  importCsvUpdates: (file: File, requestSourceSystem: string, entityCode: string, author: string, changeReason: string) => {
    const form = new FormData()
    form.append('file', file)
    form.append('request_source_system', requestSourceSystem)
    form.append('entity_code', entityCode)
    form.append('author', author)
    form.append('change_reason', changeReason)
    return request<CsvReport>('/api/records/import/csv/updates', { method: 'POST', body: form })
  },
  importCsvDeactivations: (file: File, requestSourceSystem: string, entityCode: string, author: string, changeReason: string) => {
    const form = new FormData()
    form.append('file', file)
    form.append('request_source_system', requestSourceSystem)
    form.append('entity_code', entityCode)
    form.append('author', author)
    form.append('change_reason', changeReason)
    return request<CsvReport>('/api/records/import/csv/deactivations', { method: 'POST', body: form })
  },
  exportCsv: (entity: string, body: { status?: string; golden_keys?: string[]; mode: 'current' | 'versions' }) =>
    requestBlob(`/api/records/export/${encodeURIComponent(entity)}`, json('POST', body)),
  dqRules: (entity?: string, status?: string) => request<DqRule[]>(
    `/api/checks/rules?entity_code=${encodeURIComponent(entity || '')}${status ? `&status=${status}` : ''}`),
  createDqRule: (body: DqRuleInput) => request<DqRule>('/api/checks/rules', json('POST', body)),
  updateDqRule: (code: string, body: DqRuleInput) =>
    request<DqRule>(`/api/checks/rules/${encodeURIComponent(code)}`, json('PUT', body)),
  archiveDqRule: (code: string) =>
    request<void>(`/api/checks/rules/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  runChecks: (body: { entity_code?: string; include_archived?: boolean }) =>
    request<DqRunSummary>('/api/checks/runs', json('POST', body)),
  checkRuns: (entity?: string, limit = 20) => request<DqRunSummary[]>(
    `/api/checks/runs?entity_code=${encodeURIComponent(entity || '')}&limit=${limit}`),
  checkRun: (id: string) => request<DqRunSummary>(`/api/checks/runs/${encodeURIComponent(id)}`),
  checkRunFindings: (id: string, limit = 100, cursor?: number | null) =>
    request<DqFindingPage>(`/api/checks/runs/${encodeURIComponent(id)}/findings?limit=${limit}`
      + (cursor !== undefined && cursor !== null ? `&cursor=${cursor}` : '')),
  stewardTasks: (status = 'open', taskType = '') =>
    request<StewardTask[]>(`/api/steward/tasks?status=${encodeURIComponent(status)}`
      + (taskType ? `&task_type=${encodeURIComponent(taskType)}` : '')),
  resolveStewardTask: (id: string, body: { author: string; reason: string }) =>
    request<StewardTask>(`/api/steward/tasks/${encodeURIComponent(id)}/resolve`, json('POST', body)),
  rejectStewardTask: (id: string, body: { author: string; reason: string }) =>
    request<StewardTask>(`/api/steward/tasks/${encodeURIComponent(id)}/reject`, json('POST', body)),
  outbox: (entity: string, limit: number) => request<OutboxEvent[]>(
    `/api/outbox?limit=${limit}${entity ? `&entity=${encodeURIComponent(entity)}` : ''}`),
}
