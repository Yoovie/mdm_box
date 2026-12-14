import { expect, test } from '@playwright/test'
import { createZip } from './support/zip'

const localDateTime = (date: Date) => {
  const local = new Date(date.getTime() - date.getTimezoneOffset() * 60_000)
  return local.toISOString().slice(0, 16)
}
const prefixFor = (lead: string, runId: string) => {
  let value = Number(runId)
  let suffix = ''
  for (let index = 0; index < 5; index++) {
    suffix = String.fromCharCode(65 + value % 26) + suffix
    value = Math.floor(value / 26)
  }
  return lead + suffix
}

test('полный сценарий MDM на живом бэкенде', async ({ page }, testInfo) => {
  const consoleErrors: string[] = []
  const pageErrors: string[] = []
  const notFound: string[] = []
  const failedRequests: string[] = []
  const httpErrors: string[] = []
  page.on('console', message => {
    if (message.type() === 'error') consoleErrors.push(`${message.text()} @ ${message.location().url}`)
  })
  page.on('pageerror', error => pageErrors.push(error.message))
  page.on('response', response => {
    if (response.status() === 404) notFound.push(response.url())
    if (response.status() >= 400) httpErrors.push(`${response.status()} ${response.request().method()} ${response.url()}`)
  })
  page.on('requestfailed', request => failedRequests.push(`${request.method()} ${request.url()}: ${request.failure()?.errorText}`))

  const runId = Date.now().toString()
  const entityCode = `ui_vendor_${runId}`
  const targetEntity = `ui_target_${runId}`
  const sharedType = `ui_address_${runId}`
  const phoneType = `ui_phone_${runId}`
  const entityPrefix = prefixFor('U', runId)
  const targetPrefix = prefixFor('T', runId)
  const sourceSystem = 'e2e-ui'
  const requestId = `e2e-create-${runId}`
  const attributes = {
    external_id: 'E2E001', display_name: 'Исходное наименование',
    phones: [{ kind: 'work', number: '+74951234567' }],
  }

  await page.goto('/metamodel')
  await expect(page.getByRole('heading', { name: 'Метамодель', exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Загрузить контент-пак' }).click()
  await page.getByLabel('ZIP-архив').setInputFiles({
    name: 'content-pack.zip',
    mimeType: 'application/zip',
    buffer: createZip({
      'manifest.yaml': `pack: ui-e2e-${runId}\nversion: 1\ncontents: [shared.yaml, target.yaml]\n`,
      'shared.yaml': `shared_types:\n  - code: ${sharedType}\n    name: Адрес E2E\n    fields:\n      - {code: city, name: Город, data_type: string, required: true}\n  - code: ${phoneType}\n    name: Телефон E2E\n    fields:\n      - {code: kind, name: Тип, data_type: enum, required: true, enum_options: [work, home, mobile]}\n      - {code: number, name: Номер, data_type: string, required: true, validation: [{type: regex, pattern: '^[\\d+]+$'}]}\n`,
      'target.yaml': `entity:\n  code: ${targetEntity}\n  name: Цель ссылки E2E ${runId}\n  kind: flat\n  key_prefix: ${targetPrefix}\n  match_keys: [code]\n  attributes:\n    - {code: code, name: Код, data_type: string, required: true, unique_per_entity: true}\n`,
    }),
  })
  await page.getByRole('button', { name: 'Импортировать пакет' }).click()
  await expect(page.getByText(`Контент-пак ui-e2e-${runId} загружен`)).toBeVisible()
  await expect(page.getByText(targetEntity, { exact: true }).first()).toBeVisible()

  await page.getByRole('button', { name: 'Новая сущность' }).click()
  await page.getByLabel('Код', { exact: true }).fill(entityCode)
  await page.getByLabel('Название', { exact: true }).fill(`Поставщик E2E ${runId}`)
  await page.getByLabel('Префикс ключа').fill(entityPrefix)
  await page.getByRole('button', { name: 'Создать', exact: true }).click()
  await expect(page.getByText(`Сущность ${entityCode} создана`)).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Добавить атрибут в draft v1' })).toBeVisible()
  await expect(page.getByLabel('Regex (необязательно)')).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Создать новую версию', exact: true })).toHaveAttribute('title', 'Черновая версия уже существует')
  const entityTable = page.getByRole('table').filter({ has: page.getByRole('cell', { name: entityCode, exact: true }) })
  await expect(entityTable.getByRole('columnheader', { name: 'Тип', exact: true })).toHaveCount(0)
  const layout = await page.getByRole('heading', { name: 'Сущности', exact: true }).evaluate(element => {
    const panel = element.parentElement?.parentElement
    const details = panel?.nextElementSibling
    const panelBox = panel?.getBoundingClientRect()
    const detailsBox = details?.getBoundingClientRect()
    return {
      sideBySide: Boolean(panelBox && detailsBox && Math.abs(panelBox.top - detailsBox.top) < 2),
      detailsWider: Boolean(panelBox && detailsBox && detailsBox.width > panelBox.width),
    }
  })
  expect(layout).toEqual({ sideBySide: true, detailsWider: true })

  await page.getByLabel('Код', { exact: true }).fill('external_id')
  await page.getByLabel('Название', { exact: true }).fill('Внешний идентификатор')
  await page.getByLabel('Required', { exact: true }).check()
  await page.getByLabel('Match key', { exact: true }).check()
  await page.getByLabel('Unique per entity', { exact: true }).check()
  await page.getByRole('button', { name: 'Добавить атрибут', exact: true }).click()
  await expect(page.getByText('Атрибут добавлен в черновую версию')).toBeVisible()
  await expect(page.getByText('external_id', { exact: true }).first()).toBeVisible()
  const attributesTable = page.getByRole('table').filter({ has: page.getByText('external_id', { exact: true }) })
  await expect(attributesTable.getByRole('columnheader', { name: 'Проверки', exact: true })).toBeVisible()
  await expect(attributesTable.getByRole('columnheader', { name: 'Regex', exact: true })).toHaveCount(0)
  await expect(attributesTable.getByRole('cell', { name: 'нет', exact: true }).last()).toBeVisible()

  await page.getByLabel('Код', { exact: true }).fill('display_name')
  await page.getByLabel('Название', { exact: true }).fill('Наименование')
  await page.getByLabel('Required', { exact: true }).check()
  await page.getByRole('button', { name: 'Добавить атрибут', exact: true }).click()
  await expect(page.getByText('display_name', { exact: true }).first()).toBeVisible()

  await page.getByLabel('Код', { exact: true }).fill('vendor_status')
  await page.getByLabel('Название', { exact: true }).fill('Статус поставщика')
  await page.getByLabel('Тип', { exact: true }).selectOption('enum')
  await page.getByLabel('Варианты enum').fill('active, archived')
  await page.getByRole('button', { name: 'Добавить атрибут', exact: true }).click()
  await expect(page.getByText('vendor_status', { exact: true }).first()).toBeVisible()

  await page.getByLabel('Код', { exact: true }).fill('target_ref')
  await page.getByLabel('Название', { exact: true }).fill('Связанная сущность')
  await page.getByLabel('Тип', { exact: true }).selectOption('ref')
  await page.getByLabel('Целевые сущности').selectOption([targetEntity])
  await page.getByRole('button', { name: 'Добавить атрибут', exact: true }).click()
  await expect(page.getByText('target_ref', { exact: true }).first()).toBeVisible()

  await page.getByLabel('Код', { exact: true }).fill('address')
  await page.getByLabel('Название', { exact: true }).fill('Адрес')
  await page.getByLabel('Тип', { exact: true }).selectOption('composed')
  await page.getByLabel('Составной тип').selectOption(sharedType)
  await page.getByRole('button', { name: 'Добавить атрибут', exact: true }).click()
  await expect(page.getByText('address', { exact: true }).first()).toBeVisible()

  await page.getByLabel('Код', { exact: true }).fill('phones')
  await page.getByLabel('Название', { exact: true }).fill('Телефоны')
  await page.getByLabel('Тип', { exact: true }).selectOption('composed')
  await page.getByLabel('Составной тип').selectOption(phoneType)
  await page.getByLabel('Множественное значение', { exact: true }).check()
  await page.getByRole('button', { name: 'Добавить атрибут', exact: true }).click()
  await expect(page.getByText('phones', { exact: true }).first()).toBeVisible()
  await page.screenshot({ path: testInfo.outputPath('metamodel-draft.png'), fullPage: true })

  await page.getByRole('button', { name: 'Опубликовать', exact: true }).click()
  await expect(page.getByText('Опубликована версия 1')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Опубликовать', exact: true })).toHaveCount(0)
  await expect(page.getByText('Публикация недоступна: нет draft-версии.')).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Создать новую версию', exact: true })).toBeEnabled()
  await expect(page.getByRole('button', { name: 'Создать новую версию', exact: true })).toHaveAttribute('title', 'Создать следующую черновую версию')
  await page.getByRole('tab', { name: 'История версий', exact: true }).click()
  await expect(page.getByRole('cell', { name: 'v1', exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Показать атрибуты', exact: true }).click()
  await expect(page.getByRole('cell', { name: 'phones Телефоны', exact: true })).toBeVisible()
  const historyAttributes = page.getByRole('table').filter({ has: page.getByRole('cell', { name: 'phones Телефоны', exact: true }) })
  await expect(historyAttributes.getByRole('columnheader', { name: 'Проверки', exact: true })).toBeVisible()
  await expect(historyAttributes.getByRole('columnheader', { name: 'Regex', exact: true })).toHaveCount(0)
  await page.getByRole('tab', { name: 'Текущая схема', exact: true }).click()

  await page.getByRole('button', { name: 'Создать новую версию', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Черновая версия v2', exact: true })).toBeVisible()
  const draftAttributes = page.getByRole('table').filter({
    has: page.getByRole('button', { name: 'Изменить', exact: true }),
  })
  const publishedAttributes = page.getByRole('table').filter({
    has: page.getByRole('cell', { name: 'display_name Наименование', exact: true }),
    hasNot: page.getByRole('button', { name: 'Изменить', exact: true }),
  })
  await expect(draftAttributes.getByRole('cell', { name: 'display_name Наименование', exact: true })).toBeVisible()
  await expect(draftAttributes.getByRole('cell', { name: 'phones Телефоны', exact: true })).toBeVisible()
  const displayNameRow = draftAttributes.getByRole('row').filter({
    has: page.getByRole('cell', { name: 'display_name Наименование', exact: true }),
  })
  await displayNameRow.getByRole('button', { name: 'Изменить', exact: true }).click()
  await expect(page.getByLabel('Код', { exact: true })).toHaveAttribute('readonly', '')
  await page.getByLabel('Название', { exact: true }).fill('Полное наименование')
  await page.getByRole('button', { name: 'Сохранить изменения', exact: true }).click()
  await expect(page.getByText('Атрибут display_name обновлён в черновой версии')).toBeVisible()
  await expect(draftAttributes.getByRole('cell', { name: 'display_name Полное наименование', exact: true })).toBeVisible()
  await expect(publishedAttributes.getByRole('cell', { name: 'display_name Наименование', exact: true })).toBeVisible()
  const addressRow = draftAttributes.getByRole('row').filter({
    has: page.getByRole('cell', { name: 'address Адрес', exact: true }),
  })
  await addressRow.getByRole('button', { name: 'Удалить', exact: true }).click()
  await expect(page.getByText('Атрибут address удалён из черновой версии')).toBeVisible()
  await expect(draftAttributes.getByRole('cell', { name: 'address Адрес', exact: true })).toHaveCount(0)
  await expect(publishedAttributes.getByRole('cell', { name: 'address Адрес', exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Опубликовать', exact: true }).click()
  await expect(page.getByText('Опубликована версия 2')).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Черновая версия v2', exact: true })).toHaveCount(0)

  await page.getByRole('link', { name: 'Запросы', exact: true }).click()
  await page.getByRole('button', { name: 'JSON', exact: true }).click()
  await page.getByLabel('Source system', { exact: true }).fill(sourceSystem)
  await page.getByLabel('Source request ID').fill(requestId)
  await page.getByLabel('Сущность', { exact: true }).selectOption(entityCode)
  await page.getByLabel('Attributes JSON', { exact: true }).fill(JSON.stringify(attributes, null, 2))
  await page.getByRole('button', { name: 'Выполнить create-request' }).click()
  await expect(page.getByText('OK_NEW', { exact: true })).toBeVisible()
  const goldenKey = (await page.locator('.font-mono.text-lg').innerText()).trim()
  expect(goldenKey).toMatch(new RegExp(`^${entityPrefix}-\\d{6}$`))

  await page.getByRole('button', { name: 'Выполнить create-request' }).click()
  await expect(page.getByText('OK_NEW', { exact: true })).toBeVisible()
  await expect(page.locator('.font-mono.text-lg')).toHaveText(goldenKey)
  await page.getByRole('button', { name: 'Новый request ID' }).click()
  await page.getByRole('button', { name: 'Выполнить create-request' }).click()
  await expect(page.getByText('OK_EXISTING', { exact: true })).toBeVisible()
  await expect(page.locator('.font-mono.text-lg')).toHaveText(goldenKey)
  await page.getByRole('button', { name: 'Новый request ID' }).click()
  await page.getByLabel('Attributes JSON', { exact: true }).fill(JSON.stringify({ external_id: 'E2E003' }, null, 2))
  await page.getByRole('button', { name: 'Выполнить create-request' }).click()
  await expect(page.getByText('REJECTED', { exact: true })).toBeVisible()
  await expect(page.getByText('Ошибки валидации')).toBeVisible()
  await page.screenshot({ path: testInfo.outputPath('create-rejected.png'), fullPage: true })
  await page.getByRole('button', { name: 'Новый request ID' }).click()
  await page.getByLabel('Attributes JSON', { exact: true }).fill(JSON.stringify({
    external_id: 'E2E002', display_name: 'Некорректный телефон',
    phones: [{ kind: 'work', number: '+7 (495) 123-45-67', extra: true }],
  }, null, 2))
  await page.getByRole('button', { name: 'Выполнить create-request' }).click()
  await expect(page.getByText('REJECTED', { exact: true })).toBeVisible()
  await expect(page.getByText(/phones\[0\]\.number.*regex/)).toBeVisible()
  await expect(page.getByText(/phones\[0\].*неизвестное поле: extra/)).toBeVisible()

  // Создание через форму: поля подставляются из опубликованной метамодели.
  await page.getByLabel('Attributes JSON', { exact: true }).fill('{}')
  await page.getByRole('button', { name: 'Форма', exact: true }).click()
  await page.getByRole('button', { name: 'Новый request ID' }).click()
  await page.getByLabel('Внешний идентификатор', { exact: true }).fill('E2E-FORM')
  await page.getByLabel('Наименование', { exact: true }).fill('Создано через форму')
  await page.getByLabel('Статус поставщика', { exact: true }).selectOption('active')
  await page.getByRole('button', { name: 'Выполнить create-request' }).click()
  await expect(page.getByText('OK_NEW', { exact: true })).toBeVisible()

  await page.getByRole('link', { name: 'Записи', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Записи', exact: true })).toBeVisible()
  await page.getByLabel('Сущность', { exact: true }).selectOption(entityCode)
  await page.getByLabel('Golden key', { exact: true }).fill(goldenKey)
  await expect(page.getByLabel('Сущность', { exact: true })).toHaveValue(entityCode)
  await page.getByRole('button', { name: 'Найти', exact: true }).click()
  await expect(page.getByRole('heading', { name: goldenKey, exact: true })).toBeVisible()
  await expect(page.getByText('Исходное наименование', { exact: true }).last()).toBeVisible()
  await expect(page.getByText('expected_version = 1', { exact: true })).toBeVisible()

  attributes.display_name = 'Актуальное наименование'
  await page.getByLabel('Attributes JSON', { exact: true }).fill(JSON.stringify(attributes, null, 2))
  await page.getByLabel('Причина изменения').fill('Актуализация наименования')
  await page.getByRole('button', { name: 'Сохранить новую версию' }).click()
  await expect(page.getByText('Сохранена версия 2')).toBeVisible()
  await expect(page.getByText('expected_version = 2', { exact: true })).toBeVisible()
  await expect(page.getByText('Актуальное наименование', { exact: true }).last()).toBeVisible()

  const future = new Date(Date.now() + 24 * 60 * 60 * 1000)
  const afterFuture = new Date(Date.now() + 48 * 60 * 60 * 1000)
  attributes.display_name = 'Будущее наименование'
  await page.getByLabel('Attributes JSON', { exact: true }).fill(JSON.stringify(attributes, null, 2))
  await page.getByLabel('valid_from (необязательно)').fill(localDateTime(future))
  await page.getByLabel('Причина изменения').fill('Запланированное изменение')
  await page.getByRole('button', { name: 'Сохранить новую версию' }).click()
  await expect(page.getByText('Сохранена версия 3')).toBeVisible()
  await expect(page.getByText('expected_version = 2', { exact: true })).toBeVisible()
  await expect(page.getByText('будущая', { exact: true })).toBeVisible()

  await page.getByRole('button', { name: 'На момент', exact: true }).click()
  await expect(page.getByText('Выберите дату и время для чтения записи')).toBeVisible()
  await page.getByLabel('Дата и время', { exact: true }).fill(localDateTime(afterFuture))
  await expect(page.getByText('Будущее наименование', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Текущая', exact: true }).click()
  await page.getByRole('button', { name: 'Сохранить новую версию' }).click()
  await expect(page.getByText('Конфликт версии (409).')).toBeVisible()
  await expect(page.getByText('Конфликт: есть запланированная версия; сначала дождитесь активации или отмените её')).toBeVisible()
  await page.screenshot({ path: testInfo.outputPath('record-pending-conflict.png'), fullPage: true })

  await page.getByRole('button', { name: 'Отменить будущую версию' }).click()
  await expect(page.getByText('Запланированная версия 3 отменена')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Отменить будущую версию' })).toHaveCount(0)
  await expect(page.getByRole('heading', { name: 'Просмотр v3 и diff' })).toHaveCount(0)
  attributes.display_name = 'Срочное наименование'
  await page.getByLabel('Attributes JSON', { exact: true }).fill(JSON.stringify(attributes, null, 2))
  await page.getByLabel('Причина изменения').fill('Срочное изменение после отмены')
  await page.getByRole('button', { name: 'Сохранить новую версию' }).click()
  await expect(page.getByText('Сохранена версия 3')).toBeVisible()
  await expect(page.getByText('Срочное наименование', { exact: true }).last()).toBeVisible()

  // Изменение и деактивация через раздел «Запросы».
  await page.getByRole('link', { name: 'Запросы', exact: true }).click()
  await page.getByRole('button', { name: 'Изменение', exact: true }).click()
  await page.getByLabel('Сущность', { exact: true }).selectOption(entityCode)
  await page.getByLabel('Golden key', { exact: true }).fill(goldenKey)
  await page.getByRole('button', { name: 'Загрузить', exact: true }).click()
  await expect(page.getByText('текущая v3', { exact: true })).toBeVisible()
  await expect(page.getByLabel('Внешний идентификатор', { exact: true })).toHaveValue('E2E001')
  await page.getByLabel('Полное наименование', { exact: true }).fill('Изменено через запросы')
  await page.getByLabel('Correlation ID', { exact: true }).fill(`ui-update-${runId}`)
  await page.getByLabel('Причина изменения', { exact: true }).fill('Изменение через раздел запросов')
  await page.getByRole('button', { name: 'Сохранить новую версию' }).click()
  await expect(page.getByText('Сохранена версия 4', { exact: true })).toBeVisible()

  await page.getByRole('button', { name: 'Деактивация', exact: true }).click()
  await page.getByLabel('Сущность', { exact: true }).selectOption(entityCode)
  await page.getByLabel('Golden key', { exact: true }).fill(goldenKey)
  await page.getByRole('button', { name: 'Загрузить', exact: true }).click()
  await expect(page.getByText('текущая v4', { exact: true })).toBeVisible()
  await page.getByLabel('Correlation ID', { exact: true }).fill(`ui-deactivate-${runId}`)
  await page.getByLabel('Причина деактивации', { exact: true }).fill('Дубль контрагента')
  await page.getByRole('button', { name: 'Деактивировать запись', exact: true }).click()
  await expect(page.getByText('Запись деактивирована', { exact: true })).toBeVisible()
  await expect(page.getByText('archived', { exact: true }).first()).toBeVisible()

  await page.getByRole('link', { name: 'Импорт', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Импорт CSV', exact: true })).toBeVisible()
  await page.getByLabel('Сущность', { exact: true }).selectOption(entityCode)
  await page.getByLabel('Source system', { exact: true }).fill('e2e-csv')
  await page.getByLabel('CSV-файл').setInputFiles({
    name: 'vendors.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from('external_id,display_name\nIMP001,Импортированный поставщик\nIMP002,\n', 'utf8'),
  })
  await page.getByRole('button', { name: 'Импортировать', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'REJECTED-строки' })).toBeVisible()
  await expect(page.getByText('Всего строк').locator('..').getByText('2', { exact: true })).toBeVisible()
  await expect(page.getByText('Создано', { exact: true }).locator('..').getByText('1', { exact: true })).toBeVisible()
  await expect(page.getByText('Отклонено', { exact: true }).locator('..').getByText('1', { exact: true })).toBeVisible()
  await expect(page.getByText('bad,', { exact: false })).toHaveCount(0)
  await expect(page.getByRole('cell', { name: '2', exact: true })).toBeVisible()
  await expect(page.locator('tbody').getByText(/display_name/)).toBeVisible()
  await page.screenshot({ path: testInfo.outputPath('csv-report.png'), fullPage: true })

  await page.getByRole('link', { name: 'События', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Outbox', exact: true })).toBeVisible()
  await page.getByLabel('Сущность', { exact: true }).selectOption(entityCode)
  await expect(page.getByRole('cell', { name: goldenKey, exact: true }).first()).toBeVisible()
  await expect(page.getByText('Created', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('Updated', { exact: true }).first()).toBeVisible()
  const recordEventRow = page.getByRole('row').filter({
    has: page.getByRole('cell', { name: goldenKey, exact: true }),
  }).first()
  await expect(recordEventRow.locator('td').first()).toHaveText(/\d{2}\/\d{2}\/\d{2}, \d{2}:\d{2}:\d{2}/)
  await expect(page.getByRole('columnheader', { name: 'Время (МСК)', exact: true })).toBeVisible()
  await recordEventRow.getByText('Показать JSON', { exact: true }).click()
  await expect(recordEventRow.locator('details[open] pre')).toContainText(goldenKey)
  await page.getByRole('button', { name: 'Обновить', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Обновить', exact: true })).toBeEnabled()
  await page.screenshot({ path: testInfo.outputPath('outbox.png'), fullPage: true })

  expect(httpErrors, 'HTTP-ответы с ошибками').toEqual([
    '422 POST http://localhost:8080/api/records/create-request',
    '422 POST http://localhost:8080/api/records/create-request',
    `409 PUT http://localhost:8080/api/records/${entityCode}/${goldenKey}`,
  ])
  expect(consoleErrors.filter(message => !/the server responded with a status of (409|422)/.test(message)), 'Ошибки console.error').toEqual([])
  expect(pageErrors, 'Необработанные ошибки страницы').toEqual([])
  expect(notFound, 'HTTP 404').toEqual([])
  expect(failedRequests, 'Неудачные сетевые запросы').toEqual([])
})


test('keyset-список, фильтр и история одним запросом', async ({ page }) => {
  const consoleErrors: string[] = []
  const pageErrors: string[] = []
  const versionRequests: string[] = []
  const asOfRequests: string[] = []
  page.on('console', message => { if (message.type() === 'error') consoleErrors.push(message.text()) })
  page.on('pageerror', error => pageErrors.push(error.message))
  page.on('request', request => {
    if (request.url().endsWith('/versions')) versionRequests.push(request.url())
    if (request.url().includes('asOf=')) asOfRequests.push(request.url())
  })

  const runId = Date.now().toString()
  const entityCode = `ui_list_${runId}`
  const entityPrefix = prefixFor('L', runId)
  const backend = 'http://localhost:8080'
  let response = await page.request.post(`${backend}/api/metamodel/entities`, {
    data: { code: entityCode, name: `Список E2E ${runId}`, kind: 'flat', key_prefix: entityPrefix },
  })
  expect(response.status()).toBe(201)
  response = await page.request.post(`${backend}/api/metamodel/entities/${entityCode}/attributes`, {
    data: {
      code: 'inn', name: 'ИНН', data_type: 'string', required: true, match_key: true,
      unique_per_entity: true, personal_data: false, ref_targets: null, enum_options: null,
      composed_type: null, validation: { regex: '^\\d{10}$' },
    },
  })
  expect(response.status()).toBe(201)
  response = await page.request.post(`${backend}/api/metamodel/entities/${entityCode}/attributes`, {
    data: {
      code: 'name_full', name: 'Наименование', data_type: 'string', required: true, match_key: false,
      unique_per_entity: false, personal_data: false, ref_targets: null, enum_options: null,
      composed_type: null, validation: null,
    },
  })
  expect(response.status()).toBe(201)
  response = await page.request.post(`${backend}/api/metamodel/entities/${entityCode}/publish`)
  expect(response.status()).toBe(200)

  let firstGoldenKey = ''
  for (let index = 0; index < 26; index++) {
    const inn = String(1000000000 + index)
    response = await page.request.post(`${backend}/api/records/create-request`, {
      data: {
        source_system: 'e2e-list', source_request_id: `list-${runId}-${index}`,
        entity_code: entityCode, attributes: { inn, name_full: `Организация ${index}` },
      },
    })
    expect(response.status()).toBe(201)
    if (index === 0) firstGoldenKey = (await response.json()).golden_key
  }
  response = await page.request.put(`${backend}/api/records/${entityCode}/${firstGoldenKey}`, {
    data: {
      expected_version: 1, source_system: 'e2e-list', correlation_id: `current-${runId}`,
      author: 'editor', change_reason: 'Текущая версия',
      attributes: { inn: '1000000000', name_full: 'Текущее наименование' },
    },
  })
  expect(response.status()).toBe(200)
  response = await page.request.put(`${backend}/api/records/${entityCode}/${firstGoldenKey}`, {
    data: {
      expected_version: 2, source_system: 'e2e-list', correlation_id: `future-${runId}`,
      author: 'planner', change_reason: 'Будущая версия',
      valid_from: new Date(Date.now() + 48 * 60 * 60 * 1000).toISOString(),
      attributes: { inn: '1000000000', name_full: 'Будущее наименование' },
    },
  })
  expect(response.status()).toBe(200)

  await page.goto('/records')
  await page.getByLabel('Сущность', { exact: true }).selectOption(entityCode)
  await expect(page.getByLabel('Golden key', { exact: true })).toHaveAttribute('placeholder', `${entityPrefix}-000001`)
  await expect(page.getByRole('columnheader', { name: 'Статус', exact: true })).toHaveCount(0)
  await expect(page.getByTitle('active', { exact: true }).first()).toHaveText('A')
  await page.getByLabel('Размер страницы').selectOption('25')
  await expect(page.getByRole('columnheader', { name: 'name_full', exact: true })).toBeVisible()
  await page.getByText(/Колонки таблицы \(2 из 2\)/).click()
  const nameColumn = page.getByRole('checkbox', { name: 'Наименование name_full' })
  await nameColumn.uncheck()
  await expect(page.getByRole('columnheader', { name: 'name_full', exact: true })).toHaveCount(0)
  await nameColumn.check()
  await expect(page.getByRole('columnheader', { name: 'name_full', exact: true })).toBeVisible()
  await expect(page.locator('tbody tr')).toHaveCount(25)
  await expect(page.getByText('Показано: 25', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Загрузить ещё' }).click()
  await expect(page.locator('tbody tr')).toHaveCount(26)
  await expect(page.getByText('Показано: 26', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Загрузить ещё' })).toHaveCount(0)

  await page.getByLabel('ИНН (inn)', { exact: true }).fill('1000000000')
  await page.getByRole('button', { name: 'Применить фильтры' }).click()
  await expect(page.locator('tbody tr')).toHaveCount(1)
  await expect(page.getByText(firstGoldenKey, { exact: true })).toBeVisible()

  await page.getByText(firstGoldenKey, { exact: true }).click()
  await expect(page.getByRole('heading', { name: firstGoldenKey, exact: true })).toBeVisible()
  await expect(page.getByText('Таймлайн версий', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Отменить будущую версию' })).toBeVisible()
  await expect.poll(() => versionRequests.length).toBe(1)
  await page.getByRole('button', { name: 'Показать версию 3', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Просмотр v3 и diff' })).toBeVisible()
  await expect(page.getByText('Будущее наименование', { exact: true }).last()).toBeVisible()
  await page.getByRole('button', { name: 'Сбросить к текущей' }).click()
  await page.getByRole('button', { name: 'Показать версию 1', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Просмотр v1 и diff' })).toBeVisible()
  const diffRow = page.getByRole('row').filter({ has: page.getByRole('cell', { name: 'name_full', exact: true }) })
  await expect(diffRow).toContainText('Организация 0')
  await expect(diffRow).toContainText('Текущее наименование')
  await expect(diffRow).toContainText('было → стало')
  await page.getByRole('button', { name: 'Сбросить к текущей' }).click()
  await expect(page.getByRole('heading', { name: /Просмотр v/ })).toHaveCount(0)
  expect(versionRequests).toHaveLength(1)
  expect(asOfRequests).toEqual([])
  expect(consoleErrors).toEqual([])
  expect(pageErrors).toEqual([])
})


test('навигация, заглушки и типы данных на живом API', async ({ page }) => {
  const consoleErrors: string[] = []
  const pageErrors: string[] = []
  const notFound: string[] = []
  page.on('console', message => { if (message.type() === 'error') consoleErrors.push(message.text()) })
  page.on('pageerror', error => pageErrors.push(error.message))
  page.on('response', response => { if (response.status() === 404) notFound.push(response.url()) })

  const response = await page.request.get('http://localhost:8080/api/metamodel/shared-types')
  expect(response.status()).toBe(200)
  const sharedTypes = await response.json() as { code: string; name: string; fields: string }[]

  await page.goto('/metamodel')
  const links = page.getByRole('navigation', { name: 'Основная навигация' }).getByRole('link')
  await expect(links).toHaveText([
    'Метамодель', 'Записи', 'Запросы', 'Импорт', 'Экспорт', 'События', 'Проверки', 'Типы данных',
  ])

  await page.getByRole('link', { name: 'Экспорт', exact: true }).click()
  await expect(page).toHaveURL(/\/export$/)
  await expect(page.getByRole('heading', { name: 'Экспорт', exact: true })).toBeVisible()
  await expect(page.getByText('Раздел в разработке. API пока не реализован.', { exact: true })).toBeVisible()

  await page.getByRole('link', { name: 'Проверки', exact: true }).click()
  await expect(page).toHaveURL(/\/checks$/)
  await expect(page.getByRole('heading', { name: 'Проверки', exact: true })).toBeVisible()
  await expect(page.getByText('Раздел в разработке. API пока не реализован.', { exact: true })).toBeVisible()

  await page.getByRole('link', { name: 'Типы данных', exact: true }).click()
  await expect(page).toHaveURL(/\/types$/)
  await expect(page.getByRole('heading', { name: 'Типы данных', exact: true })).toBeVisible()
  if (sharedTypes.length) {
    await expect(page.locator('tbody tr')).toHaveCount(sharedTypes.length)
    for (const type of sharedTypes) {
      await expect(page.getByRole('cell', { name: type.code, exact: true })).toBeVisible()
    }
  } else {
    await expect(page.getByText('Типы данных не найдены', { exact: true })).toBeVisible()
  }

  expect(consoleErrors).toEqual([])
  expect(pageErrors).toEqual([])
  expect(notFound).toEqual([])
})
