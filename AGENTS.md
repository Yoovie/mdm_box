# AGENTS.md — правила работы с репозиторием mdm-box

Коробочная MDM/НСИ-платформа: метаданные-управляемое ядро, модульный монолит,
Java + Spring Boot + PostgreSQL, отдельная админ-консоль на React.

Главный источник истины по архитектуре — `MDM. Базовая линия архитектурных решений.md`
(рядом с этим файлом). Если код и ADR расходятся, **приоритет у ADR**; расхождение
нужно либо исправить, либо явно описать как известное отклонение. Молчаливая правка
принятого решения запрещена — изменение оформляется новым ADR.

## Структура репозитория

```
.
├── AGENTS.md                              этот файл
├── MDM. Базовая линия архитектурных решений.md   ADR — источник истины
├── MDM. Контент-пак/                      эталонные метамодели (YAML)
├── mdm-box/                               бэкенд (Spring Boot, Maven)
│   ├── src/main/java/io/mdmbox/
│   │   ├── metamodel/                     api, service, store, generation
│   │   ├── records/                       create-request, update, CSV, scheduler, steward, чтение
│   │   ├── integration/outbox/            транзакционный outbox
│   │   └── common/                        ошибки API, dev CORS
│   ├── src/main/resources/db/migration/   Flyway-миграции
│   └── src/test/java/io/mdmbox/           тесты на embedded PostgreSQL
└── mdm-box-ui/                            админ-консоль (React + Vite)
    ├── src/lib/api.ts                     REST-клиент, единственная точка HTTP
    ├── src/pages/                         Метамодель, Записи, Запросы, Импорт/Экспорт, События, Проверки, Стюард, Типы данных
    └── e2e/                               Playwright-сценарий на живом API
```

## Стек и версии

- Бэкенд: Java 21 (ADR-012); `pom.xml` собирает на **21**.
- Spring Boot 3.3.5, Maven, Spring JDBC (без JPA), Flyway, Jackson.
- PostgreSQL — единственная поддерживаемая СУБД (ADR-018). Другие СУБД не добавлять.
- Фронтенд: React 19, TypeScript, Vite, Tailwind, shadcn/ui, React Router, TanStack Query.
- Тесты бэкенда: JUnit 5 + zonky embedded PostgreSQL, Docker для них не нужен.

## Команды

### Бэкенд

```bash
cd mdm-box
docker compose up -d postgres          # PostgreSQL 16, БД mdm, пользователь mdm/mdm
mvn spring-boot:run                    # http://localhost:8080
mvn spring-boot:run -Dspring-boot.run.profiles=dev   # CORS для UI
mvn test                               # миграции + сквозные сценарии
```

- DSN по умолчанию: `jdbc:postgresql://localhost:5432/mdm` (см. `application.yaml`).
- Переопределение без правки файлов: `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
  `SPRING_DATASOURCE_PASSWORD`.
- Профиль `dev` разрешает CORS **только** для `http://localhost:5173`. Открывать UI
  нужно по `localhost`, а не `127.0.0.1`, иначе запросы упадут по CORS.
- macOS: если `mvn test` падает на `initdb ... could not create shared memory segment`,
  это системный лимит, а не ошибка кода. Поднять лимит:
  `sudo sysctl -w kern.sysv.shmmax=16777216 kern.sysv.shmall=4096`
  (или остановить локальный PostgreSQL-контейнер, занимающий SysV shared memory).

### Фронтенд

```bash
cd mdm-box-ui
npm install
npm run dev        # http://localhost:5173, API — http://localhost:8080
npm run build      # tsc -b && vite build — обязательная проверка
npm run lint       # oxlint
npm run test:e2e   # требует запущенных бэкенда и UI, Chromium
```

### CI

GitHub Actions (`.github/workflows/ci.yml`) на Ubuntu выполняет:

- backend: `mvn -B test` на Java 21 (полный `EndToEndTest` через embedded PostgreSQL);
- frontend: `npm ci`, `npm run build`, `npm run lint`;
- E2E: PostgreSQL 16 сервисом, backend в профиле `dev`, Vite и `npm run test:e2e`.

E2E создаёт собственную сущность `ui_vendor_*` и **загрязняет локальную БД**.
Не запускать против БД с данными, которые нельзя менять. Тест ожидает HTTP `409`
и `422` как штатные ответы — не «чинить» эти ожидания.

## Архитектурные инварианты (не нарушать)

1. **Записи рождаются только через create-request** (ADR-005).
   Не добавлять прямые INSERT в `record`/`record_version` из API или импорта.
   Идемпотентность — по `(request_source_system, request_id)`.
2. **Golden-ключ** — единственная внешняя идентичность записи (ADR-004, ADR-019).
   Формат: префикс + дефис + десятичный номер последовательности; паддинг до 6 знаков —
   отображение, не контракт. Сортировка записей — по числовому `id`, не по строке ключа.
   Наружу и в события не отдавать внутренние UUID/`id` (`entity.id`, `attribute.id`,
   `entity_version.id`); публичные поля — коды, golden key, `record_version` и
   `entity_version` (ADR-035).
3. **Версии иммутабельны** (ADR-006, ADR-016, ADR-021). Не обновлять `record_version`
   и не переписывать историю. Изменение = новая версия с автором и причиной.
4. **Три независимые оси (ADR-028/ADR-031)**: статус записи (`record.status`:
   `active`/`archived`/`merged_away`), workflow версии (`record_version.workflow_status`:
   `draft`/`on_approval`/`approved`/`rejected`) и хранимый статус версии
   (`record_version.status`: `new`/`planned`/`current`/`expired`/`cancelled`) +
   valid-time (`valid_from`/`valid_to`). `new` — approval ещё не завершён успешно;
   `planned` — утверждена и ждёт `valid_from`; `current` — действует сейчас;
   `expired` — закрыта/замещена; `cancelled` — отменённая planned или отклонённая
   (rejected) версия с заполненным `cancelled_at`. Ошибка активации planned-версии
   не меняет `status`/`workflow_status`: версия остаётся `approved` + `planned`,
   фиксируется в `record_version_activation_log` и получает `steward_task`
   `record_activation_failed` (ADR-041). История и будущие версии легальны,
   интервалы одной записи не пересекаются; отменённая версия сохраняется, а не удаляется.
5. **Наружу публикуются только действующие утверждённые версии.** Значение по умолчанию:
   `record.status = active` + `record_version.workflow_status = approved` +
   `record_version.status = current`. As-of чтение — исключение: работает в прошлое
   и будущее только по `approved`-версиям без отмены. Черновики и версии на согласовании
   (`new`) не видны.
6. **Outbox — конверт ADR-007 + полный снапшот**, не дельта. Обязательные поля
   конверта: `message_id`, `event_type`, `entity_type`, `entity_key`,
   `record_version`, `entity_version`, `occurred_at`, `source_system`, `correlation_id`,
   `schema_version`. Payload: `golden_key`, `record_version`, `entity_version`,
   `record_status`, `valid_from`, `valid_to`, `attributes`. `record_version` — версия
   записи (монотонна по golden key, не убывает на статусных событиях), `entity_version` —
   версия метамодели-штампа (ADR-035). Событие пишется в той же транзакции, что и
   изменение данных.
7. **Метамодель — данные в реляционных таблицах платформы** (ADR-016), не в jsonb.
   Версия записи штампуется `entity_version_id` write-once. История не ревалидируется.
8. **Партиционирование по `entity_id`** (ADR-017). Партиции, индексы, view и
   последовательности генерируются публикацией метамодели (ADR-003), а не Flyway.
   Все сгенерированные объекты обязаны регистрироваться в `generated_object`.
9. **Имена объектов PostgreSQL ≤ 63 байт.** Для длинных имён используется
   детерминированный суффикс; не обрезать имена «на глаз».
10. **Flyway — только схема платформы**, forward-only, чистый SQL (ADR-026).
    Файлы `V<n>__<snake_case>.sql`, существующие миграции не редактировать.
11. **Модульный монолит** (ADR-012): не выделять сервисы, не добавлять второе
    хранилище, не вводить брокер как обязательную зависимость MVP.
12. **Домен не зашивается в код** (ADR-002, ADR-010). В коде платформы не должно быть
    «контрагентов» и «товаров» — только сущности, атрибуты, записи.
13. **Активная уникальность и PENDING (ADR-032).** `unique_per_entity` действует
    только на `record.status = active`; для этого `record_version.record_active`
    синхронизируется с текущей версией записи и входит в предикат generated-индексов.
    Совпадение `match_key` или `unique_per_entity` с текущей версией активной записи
    в create-request даёт `OK_EXISTING` с golden key этой записи и пишется в лог
    (повтор идемпотентен). Match-ключ текущей версии архивной записи, а также значение
    ключевого атрибута (`match_key` или `unique_per_entity`), зарезервированное
    planned-версией активной записи, не даёт `OK_EXISTING` и не создаёт запись: запрос
    получает `PENDING` (202), попадает в `create_pending_request` с `conflict_type`
    (`archived_key` | `planned_key`) и решается стюардом с обновлением лога и outbox
    в одной транзакции (`reactivate`/`replace-key` — только для `archived_key`,
    `cancel-planned-accept-create` — для `planned_key`, `reject` — для обоих).
    `unique_per_entity` без `match_key` у архивной записи новую активную запись
    не блокирует.
14. **Типы данных изменяемы (ADR-036).** `composed_type` и `enum_type` не
    версионируются и обновляются in-place; `entity_version` фиксирует состав
    атрибутов и коды типов, но не определения типов. Валидация новых/обновляемых
    версий записей использует актуальные определения типов; существующие
    `record_version` не ревалидируются, outbox-снапшоты неизменны. Сужающие
    правки типов могут сделать старые значения невалидными для `PATCH` — разбор
    таких записей стюардом относится к отдельной итерации.

## Соглашения API

- Базовый путь `/api`. Ошибки — JSON Spring Boot (`timestamp`, `status`, `error`,
  `message`, `path`); текст ошибок на русском.
- Коды ответов:
  - `200` — успешное чтение/повтор `OK_EXISTING`, решения стюарда;
  - `201` — создание (`OK_NEW`, новая сущность/draft/атрибут);
  - `202` — create-request поставлен в `PENDING` к data steward;
  - `400` — некорректный запрос, включая malformed `asOf`, неизвестный статус заявки,
    отсутствие `author`/`reason`;
  - `404` — нет сущности, записи, версии или заявки;
  - `409` — конфликт состояния, несовпадение `expected_version`, дубль атрибута,
    повторное решение по заявке;
  - `422` — `REJECTED` и ошибки валидации атрибутов записи.
- Системные даты API/outbox/CSV — ISO-8601; открытый `valid_to` — `null` в JSON
  (в БД `'infinity'`, в CSV пустая ячейка), UI показывает `∞` (ADR-038).
- HTTP-проекции `/api/outbox` и `/api/steward/pending-requests` маскируют `attributes`;
  в БД `outbox_event.payload` и `create_pending_request.attributes` остаются полными (ADR-040).
- Все JSON-запросы и ответы — `snake_case` через глобальную Jackson naming strategy
  (`request_source_system`, `request_id`, `entity_code`, `data_type`, `key_prefix`).
  В request-контрактах, журналах запросов, CSV и очереди PENDING используются
  `request_source_system`/`request_id` (ADR-033); `source_system` в конверте outbox
  и `record_version.source_system` остаются происхождением события/версии по ADR-007.
  В публичных контрактах записей — `record_version`/`entity_version`, внутренние
  `id`/`entity_version_id` не отдаются (ADR-035). При изменении контракта обновлять
  клиент и тесты синхронно.
- CSV create-request: каждая строка выполняется в отдельной транзакции, ошибка
  строки не откатывает соседние строки и `PENDING`-заявки; отчёт содержит
  `total`, `succeeded`, `pending`, `rejected`, `failed` (ADR-034).
- CSV update (`/api/records/import/csv/updates`) — полная замена записи (PUT):
  в заголовке `golden_key` и все published-атрибуты, иначе 400; пустая ячейка
  удаляет необязательный атрибут (обязательный → REJECTED), masked-поля задаются
  реальными значениями (`***` → REJECTED).
- DQ (ADR-037): правило создаётся по одному (`POST /api/checks/rules`), дубль — 409.
  `POST /api/checks/runs` и `GET /runs/{id}` возвращают `RunSummary`; failed-запуски
  сохраняются с `error_message` без частичных findings; `GET /runs/{id}/findings`
  — keyset-пагинация (`limit` по умолчанию 100, cap 500). `ref_exists` использует
  `ref_targets` из версии метамодели записи. `RunSummary.errors` — число error-findings.
  DQ `unique` проверяет только активные записи (`record.status = active`), архивные и
  `merged_away` не участвуют даже при `include_archived=true` (остальные правила
  проверяют архивные при `include_archived=true`). При старте сервиса зависшие
  `dq_run.status = running` помечаются `failed` с `finished_at` и `error_message`.
  Публикация новой версии метамодели создаёт `steward_task` (`dq_rule_review`) для
  затронутых активных DQ-правил и возвращает `dq_tasks_created`; решения стюарда —
  `/api/steward/tasks` (`resolve`/`reject`, автор и причина обязательны).
- Создание следующей draft-версии метамодели копирует атрибуты published. До публикации
  атрибуты draft можно добавлять, изменять и удалять через `/draft/attributes`; published
  и superseded неизменны.
- Валидация записи: отклонять **неизвестные атрибуты** (не игнорировать), проверять
  required, тип, `multiple`, `enum_options` и `validation.regex`. Для `multiple=true`
  значение — массив, для `false` массив запрещён. Composed проверяется рекурсивно по
  полям `composed_type`, включая неизвестные вложенные поля. Ref проверяется по префиксу
  одной из сущностей `ref_targets` и существованию записи с указанным golden key;
  архивная цель легитимна, каскадов нет. Пустой или неизвестный `ref_targets` запрещает
  публикацию версии метамодели. Ошибки собирать списком, не останавливаться на первой.
  `required=true` отклоняет пустую/пробельную строку и `[]` для `multiple`; `date` —
  строго `YYYY-MM-DD`, `timestamp` — ISO-8601 локально или с offset/Z (ADR-038).
  `match_key`/`unique_per_entity` запрещены для `multiple=true` и `composed`.
- Пагинация outbox: `limit` 1–500 (по умолчанию 100), фильтр `entity`.
- Список записей: keyset по `record.id ASC`, `limit` по умолчанию 50 и hard cap 200,
  `cursor = next_cursor`; без `OFFSET` и `COUNT(*)`. Атрибутные фильтры — прямые
  query-параметры, только равенство по `match_key`/`unique_per_entity`.
  `GET /{entity}/{goldenKey}/versions` возвращает всю историю утверждённых
  (`workflow_status = approved`) версий одним запросом; `draft`/`on_approval`/`rejected`
  не отдаются.
- Create-request с ключом архивной записи или planned-версии → `PENDING`
  (`conflict_type = archived_key | planned_key`, см. инвариант 13).
  Общие блокировки — advisory-locks по identity запроса и ключам в отсортированном
  порядке. Стейкхолдеры решают через `/api/steward/pending-requests`
  (`GET`, `POST /{id}/reactivate`, `POST /{id}/replace-key`,
  `POST /{id}/cancel-planned-accept-create`, `POST /{id}/reject`);
  `author` и `reason` обязательны. `unique_per_entity` проверяется только по
  активным записям; конфликт с архивной не блокирует новую запись, но проверяется
  при реактивации. Для `PATCH`/`PUT`/CSV-обновления значение `match_key` или
  `unique_per_entity`, совпадающее с текущей версией архивной записи (если значение
  атрибута меняется), отклоняется 409 с отсылкой к data steward (ADR-039).

## Работа с БД и транзакциями

- Публикация метамодели и создание create-request — транзакционные. Не разрывать
  изменение данных и запись в outbox на разные транзакции.
- Конкурентные create-request сериализуются advisory-locks: по identity запроса и
  по каждому match-ключу. При добавлении нового пути создания записи сохранять
  эту защиту и порядок блокировок (сортировка ключей), чтобы не получить deadlock.
- Чтение текущей версии — через `record.current_version_id`, не сканом истории.
- Уникальность и матчинг — частичные индексы по действующим утверждённым версиям
  активных записей: `status = 'current' AND workflow_status = 'approved' AND record_active`
  (ADR-031/032), не глобальные. При деактивации/реактивации записи обновлять
  `record_active` текущей версии в той же транзакции; новый путь смены `record.status`
  обязан синхронизировать признак.
- Не выполнять деструктивные операции с БД пользователя (DROP DATABASE, TRUNCATE,
  удаление томов Docker) без явной команды. Для демо использовать отдельную БД,
  например `mdm_demo`.

## Фронтенд

- UI работает **только с живым API, без моков**. Не добавлять фиктивные данные.
- Весь HTTP — через `src/lib/api.ts`; не разбрасывать `fetch` по компонентам.
- Серверное состояние — TanStack Query; после мутаций инвалидировать затронутые ключи.
- Ожидаемые бизнес-ошибки (`409`, `422`) показывать пользователю, а не ронять страницу.
  `api.createRequest` уже принимает `422` как штатный ответ.
- Ошибки API выводить текстом бэкенда; конфликт версии `409` выделять отдельно.
- Форма атрибутов поддерживает `enum_options`, множественные `ref_targets` и выбор
  `composed_type` из составных типов. Существование целей `ref` и составного типа обязательно
  проверяется также на бэкенде; не ограничиваться проверкой в браузере.
- Стиль: функциональные компоненты, существующие UI-примитивы (`components/ui`),
  Tailwind-классы, русские подписи. Не добавлять новую библиотеку компонентов.

## Тесты и Definition of Done

Минимальный набор перед коммитом:

```bash
cd mdm-box && mvn test
cd ../mdm-box-ui && npm run build && npm run lint
```

Требования:

- Новое поведение API сопровождается тестом (контрактным или E2E).
- Изменение кодов ответов/формата ошибок — обновить `ApiContractTest` и README.
- Изменение outbox payload — обновить проверку полного снапшота в `EndToEndTest`.
- Изменение генерации DDL — проверить лимит 63 байта, реестр `generated_object`
  и удаление устаревших индексов.
- E2E запускать только на подходящей локальной БД; он ожидает `409` и `422`.
- `npm run lint` может содержать предупреждения (React purity/set-state-in-effect);
  ошибок быть не должно. Не подавлять правила без причины.

## Известные отклонения (актуально на декабрь 2026)

Это не разрешение нарушать ADR, а честная карта текущего состояния:

- Нет аутентификации/авторизации (ADR-023): API открыт, ролей и токенов нет.
- Нет релея outbox в Kafka/RabbitMQ (ADR-020) — только таблица и read-only лента.
- Контент-пак импортируется с нормализацией `validation`, но checksum/default/constraints
  пока не исполняются; такие ограничения возвращаются в `warnings` отчёта импорта.
- `Merged` + tombstone, иерархии — итерация 2 и позже.
- Полноценный workflow-UI/переходы `draft → on_approval → approved/rejected` и роли — итерация 2;
  модель версии и гейт `approved` уже есть (ADR-028), а create/update/CSV пока автоматически
  создают `approved`-версии.
- Старые события в `outbox_event` могут не содержать полный снапшот и используют
  `version` вместо `record_version` в payload; новые события пишутся по ADR-007/035.
  Потребители должны учитывать оба формата при миграции.
- `replace-key` ревалидирует весь старый снапшот архивной записи по текущей
  published-схеме: после сужения типов (ADR-036) замена даже несвязанного ключа может
  дать 422; разбор таких записей — отдельная задача стюарда.
- При обновлении записи блокируются новые значения ключей, но не старые: редкая
  гонка с параллельным create-request по старому ключу может кратковременно вернуть
  `OK_EXISTING`/`409`; дубликатов нет, повтор даёт корректный результат.
- Reaper DQ-запусков при старте помечает все `running` в БД; рассчитан на один
  экземпляр приложения (ADR-025). Для нескольких экземпляров нужен owner/heartbeat.
- Тесты на macOS могут требовать поднятия `kern.sysv.shmmax` (см. раздел «Команды»).

## Правила для агентов

- Сначала прочитать ADR и профильный README, затем менять код.
- Не пушить в remote без явной команды пользователя. Коммит — только по просьбе.
- Не переписывать историю Git, не делать `reset --hard`, `clean -fd`, force-push
  и не удалять чужие незакоммиченные изменения.
- Не трогать пользовательские данные и БД без разрешения. Не удалять старые БД,
  контейнеры и тома «для чистоты».
- Не менять принятые ADR молча: либо следуйте им, либо предложите новый ADR.
  Статусная модель записи/версии и активная уникальность зафиксированы в ADR-028,
  ADR-031, ADR-032 и AGENTS.md.
- Не добавлять зависимости и инфраструктуру (брокеры, кэши, вторые СУБД, ORM)
  без обоснования и явного согласования.
- Держать изменения локальными и в стиле окружающего кода; не делать попутный
  рефакторинг в том же коммите.
- Документацию и сообщения коммитов писать по-русски, в стиле существующих
  (`Initial commit: ...`, `Усилить контракты записей ...`).
- Если проверка невозможна из-за окружения (например, shared memory на macOS),
  явно сообщить об этом, а не выдавать её за успешную.
