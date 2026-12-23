# mdm-box

Коробочная MDM/НСИ-платформа с метаданными-управляемым ядром.
Архитектурные решения зафиксированы в `MDM. Базовая линия архитектурных решений.md`
(рядом с проектом); ниже — только как запустить и что где лежит.

## Стек

- Java 21 + Spring Boot 3 + Maven
- PostgreSQL (единственная поддерживаемая СУБД, ADR-018) + Flyway (ADR-026)
- Модульный монолит (ADR-012): `metamodel`, `records`, `integration/outbox`

## Запуск

```bash
docker compose up -d postgres
mvn spring-boot:run
```

Для работы с `mdm-box-ui` используйте dev-профиль (CORS для `localhost:5173`):

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

Тесты (миграция + сквозной сценарий на embedded PostgreSQL, без Docker):

```bash
mvn test
```

Полный `mvn test` выполняется в CI на Ubuntu с Java 21 (`.github/workflows/ci.yml`);
локально на macOS embedded PostgreSQL может требовать поднятия лимита SysV shared memory
(см. `AGENTS.md`).

## Поток работы (MVP)

1. **Моделируем сущность** в метамодели (ADR-016):

```bash
curl -X POST localhost:8080/api/metamodel/entities \
  -H 'Content-Type: application/json' \
  -d '{"code": "legal_entity", "name": "Юридическое лицо", "key_prefix": "LE"}'

curl -X POST localhost:8080/api/metamodel/entities/legal_entity/attributes \
  -H 'Content-Type: application/json' \
  -d '{"code": "inn", "name": "ИНН", "data_type": "string", "required": true,
       "match_key": true, "unique_per_entity": true,
       "validation": {"regex": "^\\d{10}$"}}'

curl -X POST localhost:8080/api/metamodel/entities/legal_entity/publish
curl localhost:8080/api/metamodel/entities/legal_entity/versions

# Новый draft атомарно копирует атрибуты текущей published-версии.
curl -X POST localhost:8080/api/metamodel/entities/legal_entity/draft

# Либо вся правка черновой версии одним вызовом: создать draft (если его нет)
# и привести атрибуты к переданному набору — за одну транзакцию.
# UI metamodel работает именно так: правки живут локально, в БД попадают по «Сохранить».
curl -X PUT localhost:8080/api/metamodel/entities/legal_entity/draft \
  -H 'Content-Type: application/json' \
  -d '{"attributes":[{"code":"inn","name":"ИНН организации","data_type":"string",
       "required":true,"match_key":true,"unique_per_entity":true,
       "validation":{"regex":"^\\d{10}$"}}]}'

# Точечные правки тоже остаются доступны.
curl -X PUT localhost:8080/api/metamodel/entities/legal_entity/draft/attributes/inn \
  -H 'Content-Type: application/json' \
  -d '{"code": "inn", "name": "ИНН организации", "data_type": "string", "required": true,
       "match_key": true, "unique_per_entity": true,
       "validation": {"regex": "^\\d{10}$"}}'
curl -X DELETE localhost:8080/api/metamodel/entities/legal_entity/draft/attributes/name_full
```

`PUT /draft` возвращает `{"version": <номер черновой версии>}`; атрибуты, которых нет в
переданном наборе, удаляются из draft, дубли кодов и некорректные спецификации дают 409/400.
Точечные `PUT` и `DELETE` возвращают `{"updated": "<attrCode>"}` и `{"deleted": "<attrCode>"}`.
Все операции работают только с draft: при отсутствии атрибута — 404; код атрибута в пути и
теле точечного `PUT` должен совпадать. Published и superseded остаются неизменными.

Атрибут поддерживает политику маскирования `masking_policy`: `none` (по умолчанию), `full` —
значение скрывается целиком, `partial` — скрываются только перечисленные в `masking_fields`
поля составного типа (`data_type: composed`). Политика «Частичное» допустима только для
`composed`, а список полей сверяется с выбранным `composed_type`. Маскирование применяется
при чтении записей через API (`***`); в БД и в сохранённом `outbox_event.payload` значения
остаются полными по ADR-007. HTTP-проекции `/api/outbox` и `/api/steward/pending-requests`
также маскируют `attributes` (ADR-040).

`match_key` и `unique_per_entity` допустимы только для скалярных атрибутов с
`multiple=false` (не для `composed`). Попытка добавить или сохранить draft-атрибут
с таким сочетанием возвращает 400; UI снимает и блокирует эти флаги. Уже
опубликованные схемы автоматически не мигрируются, но новая draft-версия не сможет
сохранить недопустимую комбинацию.

Публикация в той же транзакции генерирует физику (ADR-003): партиции
`record_legal_entity` / `record_version_legal_entity` / `record_version_archive_legal_entity`,
последовательность golden key, индексы по match/unique-атрибутам,
view `v_legal_entity`. Имена объектов ограничены 63 байтами PostgreSQL: длинные имена
получают детерминированный SHA-256-суффикс. Имена match/unique-индексов включают
идентификатор сущности (`idx_<entity_id>_<attr>`, `uq_<entity_id>_<attr>`), поэтому
разные сущности не могут занять одно имя индекса; при удалении индекс удаляется только
с таблицы своей сущности. Все объекты регистрируются в `generated_object`; при новой
публикации устаревшие match/unique-индексы удаляются, а партиции и последовательности
сохраняются. Публикация также сравнивает предыдущую
published- и новую draft-версии и для затронутых активных DQ-правил создаёт задачи
стюарду; ответ содержит `{"published_version": <n>, "dq_tasks_created": <k>}`.

Эталонный контент-пак из `MDM. Контент-пак/` загружается ZIP-архивом с `manifest.yaml`:

```bash
(cd '../MDM. Контент-пак' && zip -q /tmp/mdm-content-pack.zip ./*.yaml)
curl -X POST localhost:8080/api/metamodel/content-pack -F file=@/tmp/mdm-content-pack.zip
curl localhost:8080/api/metamodel/composed-types
```

Файлы обрабатываются в порядке манифеста, составные типы создаются первыми, затем все сущности,
их атрибуты и публикации. Импорт атомарен: неизвестный `ref_targets`, `composed_type` или ошибка
YAML откатывает весь пакет. Списочные YAML-правила `validation` нормализуются в JSON-объект
с `regex` и исходным `rules`. Неисполняемые правила (например, checksum), `default` и constraints
не скрываются: они перечисляются в `warnings` отчёта. Доступные составные типы возвращаются
отдельным read-only API. Поле `multiple: true` поддерживается и в YAML, и в API атрибутов.
В эталонном пакете `phone_typed` описывает тип и номер телефона; `legal_entity.phones` и
`person.phones` — множественные composed-атрибуты этого типа.

Типы данных `composed_type` и `enum_type` — изменяемая конфигурация без версий и снимков
(ADR-036): правки через API/UI действуют на новые и обновляемые версии записей. Уже
созданные версии записей не перевалидируются при чтении, outbox-снапшоты не переписываются.
Если после сужения enum/состава полей старые значения перестают проходить валидацию при
`PATCH`, их выявление и исправление — отдельная задача data steward в будущей итерации.

`key_prefix` и `name` сущности уникальны. Конфликт возвращает 409 и код сущности, которая
уже использует префикс или название. `/versions` возвращает полную историю схемы по
`version DESC`: статус, время публикации и атрибуты каждой версии.

2. **Системы создают записи только через create-request** (ADR-005):

```bash
curl -X POST localhost:8080/api/records/create-request \
  -H 'Content-Type: application/json' \
  -d '{"request_source_system": "erp", "request_id": "req-1",
       "entity_code": "legal_entity",
       "attributes": {"inn": "7707083893", "name_full": "ООО Ромашка"}}'
# -> {"result": "OK_NEW", "golden_key": "LE-000001"}
# повтор с тем же request_id -> тот же ответ (идемпотентность)
# тот же ИНН из другой системы -> {"result": "OK_EXISTING", ...}
```

`OK_NEW` возвращается со статусом 201, `OK_EXISTING` — 200, `PENDING` — 202
(`Accepted`, заявка передана data steward), `REJECTED` — 422.
Повторы request ID и запросы с одинаковыми match-ключами сериализуются advisory locks,
поэтому параллельные create-request не создают дубли. Атрибуты, отсутствующие в
published-схеме, отклоняются с ошибкой `неизвестный атрибут: <code>`; это же правило
действует при обновлении и CSV-импорте. Для `required=true` отсутствие значения, `null`,
пустая/пробельная строка, а для `multiple=true` — пустой массив `[]` отклоняются 422;
для необязательного атрибута отсутствие — это отсутствие ключа или `null`, а пустая
строка не является валидной датой/таймстемпом. `date` проверяется строго как `YYYY-MM-DD`,
`timestamp` — как ISO-8601 без часового пояса (`YYYY-MM-DDTHH:mm[:ss]`) или с offset/Z
(`2026-12-10T12:30:00+03:00`). Для `multiple=true` значение должно быть массивом, каждый
элемент проверяется по типу, enum, формату даты и regex; для немножественного атрибута
массив запрещён. Composed-объекты валидируются рекурсивно по `composed_type.fields`: проверяются
обязательность, типы, regex, enum, формат дат и отсутствие неизвестных полей на каждом уровне.
Ошибки валидации собираются списком, не останавливаясь на первом поле. Явный `null` в
необязательном атрибуте при create-request трактуется как отсутствие значения и не
сохраняется в `record_version.value`, outbox и PENDING-очереди — так же, как в `PATCH`/`PUT`.
Уже созданные версии записей при чтении не ревалидируются (ADR-036).
Для `ref` значение должно быть golden key с префиксом одной из сущностей `ref_targets`;
запись с этим ключом должна существовать (архивные записи разрешены). Проверки выполняются
и для каждого элемента множественной ссылки, и при обновлении. Полиморфные ссылки с
несколькими `ref_targets` поддерживаются. Публикация версии сущности отклоняется с 422,
если `ref_targets` пуст или содержит несуществующую сущность.

Совпадение ключевого атрибута (`match_key` или `unique_per_entity`) с текущей версией
активной записи возвращает `200 OK_EXISTING` с её golden key и записывается в
`create_request_log` (повтор идемпотентен). Архивная `unique_per_entity` без `match_key`
значение не занимает — создаётся новая запись.

Если match-ключ запроса принадлежит **архивной** записи или значение ключевого
атрибута (`match_key` или `unique_per_entity`) зарезервировано planned-версией активной
записи, новая запись не создаётся: create-request получает `202` с `result = PENDING`
(`golden_key = null`, пояснение в `errors`), а заявка попадает в `create_pending_request`
с `conflict_type = archived_key | planned_key`. Повтор с тем же `request_id` возвращает
сохранённый `PENDING` без дубля заявки. Data steward разбирает очередь:

```bash
# pending | resolved | rejected (по умолчанию pending), limit 1..200
curl 'localhost:8080/api/steward/pending-requests?status=pending'
# Реактивировать архивную запись: active + событие Reactivated, лог -> OK_EXISTING
curl -X POST localhost:8080/api/steward/pending-requests/<id>/reactivate \
  -H 'Content-Type: application/json' \
  -d '{"author":"steward","reason":"подтверждено обращение"}'
# Заменить match-атрибут архивной записи и создать новую запись по запросу
curl -X POST localhost:8080/api/steward/pending-requests/<id>/replace-key \
  -H 'Content-Type: application/json' \
  -d '{"author":"steward","reason":"ключ принадлежал ошибочно","new_value":"7707083894"}'
# Отменить planned-версию и создать запись по заявке planned_key
# (resolution = planned_cancelled, лог -> OK_NEW)
curl -X POST localhost:8080/api/steward/pending-requests/<id>/cancel-planned-accept-create \
  -H 'Content-Type: application/json' \
  -d '{"author":"steward","reason":"отменяем planned-версию"}'
# Отклонить заявку: лог -> REJECTED с причиной
curl -X POST localhost:8080/api/steward/pending-requests/<id>/reject \
  -H 'Content-Type: application/json' \
  -d '{"author":"steward","reason":"дубль не подтверждён"}'
```

`author` и `reason` обязательны. В HTTP-ответах очередь маскирует `attributes` по текущей
published-схеме сущности; в `create_pending_request.attributes` сохраняется полный JSON для
последующих решений стюарда. `reactivate` и `replace-key` относятся только к
`conflict_type = archived_key` (для `planned_key` возвращают 409). Ограничение `replace-key`:
он ревалидирует весь исторический снапшот архивной записи по текущей published-схеме,
поэтому после сужения типа/состава полей (ADR-036) замена даже несвязанного ключа может
вернуть 422; разбор таких записей — отдельная задача стюарда. `replace-key` создаёт
новую версию архивной записи (старая `current → expired`, запись остаётся `archived`,
событие `Updated`), затем создаёт новую активную запись по исходным атрибутам заявки
(`Created`). Для `planned_key` действие `cancel-planned-accept-create` отменяет
planned-версию записи (`status = cancelled`, `cancelled_at = now()`, текущей версии
возвращается `valid_to = infinity`), затем создаёт новую запись по заявке; если planned-версия
уже успела стать `current`, заявка закрывается как `already_active` с `OK_EXISTING` без
дубля. Повторное решение по уже обработанной заявке возвращает 409. `unique_per_entity`
действует только на активные записи: архивная запись не мешает создать новую с тем же
значением (если атрибут не является match-ключом), а при реактивации конфликт с
активной записью отклоняется с 409.

3. **Импортируем CSV** в adoption-режиме через тот же create-request:

```bash
curl -X POST localhost:8080/api/records/import/csv \
  -F request_source_system=legacy -F entity_code=legal_entity -F file=@legal_entities.csv
```

Первая строка CSV — коды атрибутов. Каждая строка получает
`request_id = имя_файла:номер_строки:<хэш заголовка и значений строки>`; повтор того же файла не создаёт дубли, а изменённая строка с тем же именем файла получает новый идентификатор и обрабатывается заново.
Каждая строка выполняется в собственной транзакции: ошибка одной строки получает `ERROR`
и не откатывает остальные строки и уже поставленные `PENDING`-заявки (ADR-034).
Отчёт содержит счётчики `total`, `succeeded`, `pending`, `rejected`, `failed` и построчные
результаты `OK_NEW / OK_EXISTING / PENDING / REJECTED / ERROR`; `PENDING` не входит в
`succeeded` и означает, что ключ принадлежит архивной записи или planned-версии и передан стюарду.

Готовые примеры для всех сущностей контент-пака — в `examples/csv/`:
`legal_entity.csv`, `person.csv`, `product.csv`, `outlet.csv`, `client.csv`,
`contract.csv` (10–20 строк каждый). В `examples/csv/README.md` описан порядок
импорта, зависимости по `ref` и правила формата.

Множественные атрибуты (`multiple: true`) передаются одной ячейкой с JSON-массивом:
`"[""a"",""b""]"` для строк/enum/дат, `"[1,2.5]"` для чисел,
`"[{""kind"":""work"",""number"":""+74951234567""}]"` для composed.
Пустая ячейка означает «атрибут не передан», `[]` — пустой список.

Массовое обновление существующих записей — отдельный режим
`POST /api/records/import/csv/updates` (multipart: `request_source_system`,
`entity_code`, `author`, `change_reason`, `file`). Это **полная замена записи**
(`PUT`-семантика): в заголовке обязательны `golden_key` и все published-атрибуты
сущности; недостающие, лишние или повторяющиеся колонки дают `400` на уровне файла.
Пустая ячейка означает отсутствие атрибута: необязательный удаляется, обязательный
даёт `REJECTED/422`. Masked-атрибуты должны содержать реальные значения для записи
в БД; `***` отклоняется `ReadMaskGuard` как `REJECTED/422` (экспортированный CSV с
`***` нельзя напрямую загрузить как update без замены masked-колонок). Каждая строка —
отдельная транзакция и новая версия с событием `Updated` (полный снапшот). Повтор
запроса идемпотентен через `record_change_request_log`: та же пара
`request_source_system` + `файл:строка` возвращает `OK_EXISTING` и не создаёт вторую
версию. Результаты строк: `OK_UPDATED / OK_EXISTING / REJECTED / ERROR`; архивные
записи, отсутствующий golden key, запланированная версия и ошибки валидации
отклоняются построчно. Пример — `examples/csv/legal_entity_updates.csv`.

Массовая архивация — `POST /api/records/import/csv/deactivations` с теми же
полями. Колонка `golden_key` обязательна, остальные колонки игнорируются.
Запись переводится `active → archived` без новой версии, в outbox пишется
`Deactivated` с полным снапшотом. Уже архивные записи, `merged_away`,
отсутствующий golden key и запланированная будущая версия отклоняются
построчно. Повтор файла идемпотентен тем же журналом; результаты строк:
`OK_ARCHIVED / OK_EXISTING / REJECTED / ERROR`.
Пример — `examples/csv/legal_entity_deactivations.csv`.

Экспорт в CSV — `POST /api/records/export/{entity}` с JSON-телом:

```bash
curl -X POST localhost:8080/api/records/export/legal_entity \
  -H 'Content-Type: application/json' \
  -d '{"status":"active","golden_keys":["LE-000001","LE-000002"],"mode":"versions"}' \
  -o legal_entity_versions.csv
```

- `mode`: `current` (по умолчанию) — одна строка на текущую версию записи;
  `versions` — одна строка на каждую версию с `valid_to`, автором, причиной
  изменения и `created_at`.
- `status`: `active`, `archived`, `merged_away`; пусто — все.
- `golden_keys`: необязательный список (можно строкой через запятую); если
  заполнен, выгружаются только эти записи. Неизвестный ключ — 404, лимит 1000.
- Колонки: `golden_key, record_status, record_version, entity_version, valid_from`
  (+ `valid_to, author, change_reason, created_at` для версий) и атрибуты
  записи; атрибуты с маскированием выгружаются как `***`. Даты — ISO-8601;
  открытый `valid_to` выгружается пустой ячейкой.
- Ответ — `text/csv` в UTF-8 с BOM, `Content-Disposition: attachment` и
  `X-Export-Rows` с числом строк. Имя файла —
  `{entity}_{mode}_{yyyyMMdd_HHmmss}.csv`, например
  `legal_entity_current_20261214_161022.csv`. Общий лимит `mdm.export.max-rows`
  (по умолчанию 10000); при превышении — 422.
- Маскированные атрибуты выгружаются как `***`. Такой файл нельзя напрямую
  использовать как полное CSV-обновление (`csv/updates`): masked-колонки должны
  содержать реальные значения, иначе строка получит `REJECTED` из-за `***`.

4. **Обновляем запись**: полным снапшотом (`PUT`) или частично (`PATCH`), версия n+1 (ADR-006/030):

```bash
curl -X PUT localhost:8080/api/records/legal_entity/LE-000001 \
  -H 'Content-Type: application/json' \
  -d '{"expected_version": 1, "request_source_system": "erp", "request_id": "update-1",
       "author": "steward", "change_reason": "уточнение наименования",
       "attributes": {"inn": "7707083893", "name_full": "ООО Ромашка Новая"}}'
# -> {"golden_key": "LE-000001", "record_version": 2, "entity_version": 1}
```

`PUT` — полная замена снапшота: отсутствующие необязательные атрибуты удаляются, обязательные — дают 422.

`PATCH` — частичное обновление: в `attributes` передаются только изменяемые атрибуты; отсутствующие поля не меняются, `null` удаляет необязательный атрибут/вложенное поле, вложенные `composed`-объекты сливаются рекурсивно, массивы заменяются целиком. Сервер накладывает патч на полный `value` текущей версии, валидирует и сохраняет полный снапшот в новую версию и outbox:

```bash
curl -X PATCH localhost:8080/api/records/legal_entity/LE-000001 \\
  -H 'Content-Type: application/json' \\
  -d '{"expected_version": 1, "request_source_system": "erp", "request_id": "update-2",
       "author": "steward", "change_reason": "уточнение наименования",
       "attributes": {"name_full": "ООО Ромашка Новая"}}'
# -> {"golden_key": "LE-000001", "record_version": 2, "entity_version": 1}
```

Маскирование — только выходная проекция чтения. Masked-поле в `PATCH` можно не передавать — тогда оно сохраняет прежнее полное значение; если передать новое значение — оно заменит старое. В `PUT` отсутствие необязательного masked-поля означает его удаление. Значение `***` является маской чтения и отклоняется сервером на всех путях записи (create-request, CSV-создание/обновление, `PATCH`/`PUT`, `replace-key`) в masked-атрибут/поле: create-request/CSV получают `REJECTED`, update/replace-key — 422. Проверка атрибутных прав отложена вместе с аутентификацией (ADR-023).

При `PUT`/`PATCH`/CSV-обновлении значение ключевого атрибута (`match_key` или
`unique_per_entity`), совпадающее с текущей версией архивной записи, отклоняется с 409
и сообщением, что требуется решение data steward (ADR-039). Для create-request правило
архивной `unique_per_entity` без `match_key` по-прежнему не блокирует новую активную
запись (ADR-032).

`expected_version` обязателен: при несовпадении с текущей версией API возвращает 409.
Необязательный `request_id` — идентификатор операции для аудита и outbox; если не передан,
сервер генерирует UUID. UI передаёт человекочитаемый код вида `REQ-YYYYMMDD-HHmmss-XXXXXX`.
Опциональный `valid_from` в ISO-8601 планирует будущую версию: старый valid-time
интервал закрывается на её границе, но `current_version_id` и outbox не меняются
до активации scheduler'ом. As-of чтение использует только valid-time интервалы.
Пока существует неактивированная версия, новые апдейты отклоняются с 409: сначала
нужно дождаться её активации или отменить её. Scheduler с интервалом
`mdm.activation.fixed-delay` (по умолчанию 1000 мс) переключает `current_version_id`
на наступившие версии и пишет `Updated` в outbox. Каждый тик обрабатывает батч до
500 записей одной транзакцией. Если одна версия не читается как JSON-объект, батч
откатывается, эта версия фиксируется в `record_version_activation_log` (ошибка,
`failed_at`, `task_id`) и получает задачу стюарду `record_activation_failed`, после
чего батч повторяется без неё. Отмеченная версия не выбирается до решения «Решено»
(оно ставит `resolved_at` и снимает блокировку); «Отклонить» оставляет её
заблокированной. За один тик выполняется не более 100 повторов батча; конверт и
payload событий совпадают с обычным обновлением.

Отмена запланированной версии открывает интервал текущей версии (`valid_to = 'infinity'`
в БД, `valid_to: null` в API):

```bash
curl -X DELETE localhost:8080/api/records/legal_entity/LE-000001/versions/2
```

`valid_from` в прошлом — осознанное исправление valid-time: оно меняет ответы as-of
за скорректированный период и требует непустого `change_reason`. Дата исправления
не может быть раньше начала текущей версии.

Известная редкая гонка: обновление блокирует новые значения ключевых атрибутов, но не
старые, которые освобождает. Параллельный create-request по старому ключу может кратко
получить `OK_EXISTING`/`409` по состоянию до коммита обновления; дубликаты не создаются,
повтор запроса после коммита даёт корректный результат.

Статусы и состояние версии разделены (ADR-028):

- `record.status`: `active | archived | merged_away`;
- `record_version.workflow_status`: `draft | on_approval | approved | rejected`
  (наружу отдаются только `approved`; существующие create/update/CSV-версии
  создаются сразу `approved`);
- `record_version.status`: `new | planned | current | expired | cancelled`:
  - `new` — approval ещё не завершён успешно (`workflow_status = draft | on_approval`);
  - `planned` — утверждена и ждёт `valid_from`;
  - `current` — действует сейчас;
  - `expired` — закрыта/замещена;
  - `cancelled` — отменённая planned-версия (`approved`) или отклонённая (`rejected`)
    с заполненным `cancelled_at`; строка не удаляется.
- Отмена запланированной версии переводит её `status = cancelled`, сохраняет аудит
  и возвращает `current`-версии открытый интервал (`valid_to = 'infinity'` в БД,
  `valid_to: null` в API).
- Наружу по умолчанию отдаются только `record.status = active` +
  `workflow_status = approved` + `status = current`; as-of не показывает
  неутверждённые и отменённые версии.
- `record_version.record_active` — технический признак, синхронизированный с
  `record.status = active` для текущей версии; генерируемые match/unique-индексы
  строятся с предикатом `status = 'current' AND workflow_status = 'approved' AND record_active`.
  Поэтому `unique_per_entity` ограничивает только активные записи, а административный
  `record_active` не меняет историю версий.

Деактивация переводит запись `active → archived`, не создавая новую версию и не
меняя valid-time. Событие `Deactivated` с полным снапшотом текущей версии пишется
в outbox в той же транзакции; повторная деактивация возвращает 409:

```bash
curl -X POST localhost:8080/api/records/legal_entity/LE-000001/deactivate \
  -H 'Content-Type: application/json' \
  -d '{"request_source_system": "erp", "request_id": "deactivate-1",
       "author": "steward", "change_reason": "дубль контрагента"}'
# -> {"golden_key": "LE-000001", "status": "archived", "record_version": 2}
```

`author` и `change_reason` обязательны; `request_id` необязателен (по умолчанию UUID). Обновление и деактивация доступны только для
записей в статусе `active`; архивная запись остаётся доступной для чтения и может
быть целью `ref`.

5. **Читаем** (ADR-006):

```bash
curl 'localhost:8080/api/records/legal_entity?limit=50&status=active'
curl 'localhost:8080/api/records/legal_entity?limit=50&inn=7707083893'
curl 'localhost:8080/api/records/legal_entity?limit=50&cursor=123'
curl localhost:8080/api/records/legal_entity/LE-000001
curl 'localhost:8080/api/records/legal_entity/LE-000001?asOf=2026-03-01T00:00:00Z'
curl localhost:8080/api/records/legal_entity/LE-000001/versions
```

Список сортируется по числовому `record.id ASC` и использует keyset-пагинацию без `OFFSET`
и `COUNT(*)`: `limit` по умолчанию 50, значения больше 200 молча урезаются до 200,
`cursor` — `next_cursor` предыдущего ответа. Ответ содержит `items` и `next_cursor: null`
на последней странице. Атрибутные фильтры передаются прямыми query-параметрами и работают
только на равенство по `match_key`/`unique_per_entity`; для остальных возвращается 400
`атрибут не индексирован: <code>`. `/versions` возвращает историю утверждённых
(`workflow_status = approved`) версий, включая будущие и отменённые `planned`, по
`record_version DESC`; `draft`/`on_approval`/`rejected` не отдаются. В ответах чтения `valid_from`/`valid_to` отдаются
в ISO-8601; открытый интервал — `valid_to: null` (UI показывает `∞`). В БД открытый
`valid_to` по-прежнему хранится как `timestamptz 'infinity'`.

6. **События** Created/Updated/Deactivated лежат в `outbox_event` (конверт по ADR-007).
Payload всегда содержит полный снапшот: `golden_key`, `record_version`, `entity_version`,
`record_status`, `valid_from`, `valid_to`, `attributes`. В БД `outbox_event.payload` остаётся
полным для будущего релея; HTTP-лента `/api/outbox` маскирует `payload.attributes` по схеме
версии метамодели события (`entity_type` + `entity_version`) и при отсутствии схемы не отдаёт
сырые `attributes`. Конверт также несёт
`record_version` (версия записи, монотонна по golden key) и `entity_version` (версия
метамодели-штампа); внутренние `id` наружу не отдаются. В новых событиях `valid_from`/
`valid_to` — ISO-8601, открытый `valid_to` — `null`; старые payload со строкой
`"infinity"` не переписываются, потребители поддерживают оба формата.
Поле `correlation_id` в конверте и `record_version` заполняется из `request_id` операции: для create-request — `request_id`, для update/deactivate — `request_id` (или UUID, если он не передан), для CSV — `file:row:hash`. Read-only лента доступна с фильтром и лимитом (1–500, по умолчанию 100):

```bash
curl 'localhost:8080/api/outbox?entity=legal_entity&limit=100'
```

Релей в Kafka — итерация 2 (ADR-020).

Все JSON-запросы и ответы используют `snake_case` (`spring.jackson.property-naming-strategy=SNAKE_CASE`).
Ошибки API используют 400 для некорректного запроса (включая malformed `asOf`),
404 для отсутствующих сущностей/записей/версий, 409 для конфликтов состояния, дублей
атрибутов и занятых имени/префикса сущности, 422 для ошибок валидации атрибутов записи.
Неизвестный маршрут `/api/**` возвращает 404 с понятным русским сообщением и подсказкой
обновить/перезапустить бэкенд, если он запущен в старой версии; UI также распознаёт
стандартный ответ Spring `No static resource ...`.

## Проверки (DQ)

Правила контроля качества хранятся в `dq_rule`, привязаны к сущности и, кроме
`freshness`, к атрибуту published-версии метамодели. Проверка только читает
текущие версии записей: данные и outbox не меняются.

Типы правил:

- `required` — атрибут заполнен;
- `regex` — строка соответствует шаблону;
- `length` — длина строки в диапазоне `min`/`max`;
- `range` — число в диапазоне `min`/`max`;
- `unique` — значение не повторяется среди активных записей (`record.status = active`); архивные и `merged_away` в проверке уникальности не участвуют даже при `include_archived=true`;
- `ref_exists` — golden key ссылки существует (архивная цель допустима);
- `freshness` — запись обновлялась не позже `max_days` дней.

```bash
curl -X POST localhost:8080/api/checks/rules -H 'Content-Type: application/json' -d '{
  "code": "le_inn_10", "name": "ИНН из 10 цифр", "entity_code": "legal_entity",
  "attribute_code": "inn", "rule_type": "regex", "severity": "error",
  "params": {"pattern": "^\\d{10}$"}
}'
curl 'localhost:8080/api/checks/rules?entity_code=legal_entity'
curl -X POST localhost:8080/api/checks/runs -H 'Content-Type: application/json' \
  -d '{"entity_code": "legal_entity", "include_archived": false}'
curl 'localhost:8080/api/checks/runs?entity_code=legal_entity&limit=20'
curl localhost:8080/api/checks/runs/<uuid>
```

Правило создаётся по одному запросу; дублирующийся код возвращает 409. Запуск
создаёт запись в `dq_run` в отдельной транзакции и выполняет проверку во второй:
при ошибке вычисления/findings откатываются, а запуск сохраняется со статусом
`failed` и `error_message`. При старте сервиса зависшие `running`-запуски (оставшиеся
после падения/перезапуска) переводятся в `failed` с `finished_at` и
`error_message = "запуск прерван перезапуском сервиса"`. Ограничение: reaper помечает
все `running` в БД, поэтому рассчитан на один экземпляр приложения (ADR-025); при
нескольких экземплярах нужен owner/heartbeat. По умолчанию проверяются `active` и `merged_away` записи,
`include_archived=true` добавляет архивные. `entity_code` можно не передавать — тогда
проверяются все сущности, у которых есть активные правила. Значения атрибутов в
findings не попадают, только golden key, атрибут и сообщение. Лимиты:
`mdm.dq.max-records` (20000 записей) и `mdm.dq.max-findings` (10000 нарушений);
при превышении — 422 и сохранённый failed-запуск.

`POST /api/checks/runs` и `GET /api/checks/runs/{id}` возвращают только
`RunSummary` (`id`, `status`, `records_checked`, `rules_checked`, `findings`,
`errors`, `error_message`, ...). `errors` — число findings с `severity = error`.
Findings грузятся отдельным запросом с keyset-пагинацией (`limit` 1–500,
по умолчанию 100):

```bash
curl 'localhost:8080/api/checks/runs/<uuid>/findings?limit=100&cursor=123'
# -> {"items": [...], "next_cursor": 123}
```

Запуск синхронный и читает данные в `READ_COMMITTED` (не строгий снимок на момент
старта). Параметры правил, регулярные выражения и `ref_exists` подготавливаются
в рамках запуска; `ref_exists` проверяет `ref_targets` из версии метамодели
конкретной записи, архивная цель допустима.

При публикации новой версии метамодели сравниваются старая published- и новая
draft-версии: для активных DQ-правил на удалённые/изменённые атрибуты создаются
задачи data steward (`steward_task`, тип `dq_rule_review`) с деталями изменения.
Публикация не блокируется и возвращает `dq_tasks_created`; задачи решаются через
`GET /api/steward/tasks`, `POST /api/steward/tasks/<id>/resolve` и `/reject`
(`author` и `reason` обязательны). Тем же API решаются задачи `record_activation_failed`,
создаваемые планировщиком активации записей.

## Структура

```
src/main/java/io/mdmbox/
  metamodel/      метамодель: api, service, store (ADR-016), generation (ADR-003)
  records/        записи: create-request + CSV, обновление/деактивация + scheduler, чтение + as-of (ADR-006)
  dq/             DQ-правила и запуск проверок (ADR-012)
  integration/    outbox (ADR-007/020)
  common/         ошибки API
src/main/resources/db/migration/   Flyway-миграции
src/test/java/    миграционный и сквозной тесты (embedded PostgreSQL)
```

## Что дальше (по плану MVP)

- Merged + tombstone (ADR-008), релей outbox в Kafka (ADR-020)
- Аутентификация, роли и workflow согласования версий (ADR-023)
- Исполнение checksum/default/constraints из контент-пака
