# Примеры CSV для импорта сущностей

Набор демонстрационных файлов для страницы **«Импорт CSV»**,
`POST /api/records/import/csv` (создание),
`POST /api/records/import/csv/updates` (массовое обновление) и
`POST /api/records/import/csv/deactivations` (массовая архивация).
Данные вымышленные, но проходят валидацию опубликованных метамоделей из
`MDM. Контент-пак/` (типы, enum, regex, обязательные атрибуты).

| Файл | Сущность | Строк | Зависимости |
| --- | --- | ---: | --- |
| `legal_entity.csv` | `legal_entity` | 15 | нет |
| `person.csv` | `person` | 15 | нет |
| `product.csv` | `product` | 20 | нет |
| `outlet.csv` | `outlet` | 12 | нет |
| `client.csv` | `client` | 12 | `legal_entity` |
| `contract.csv` | `contract` | 12 | `client` |
| `multi_attributes.csv` | `marketing_campaign` | 12 | сущность создаётся отдельно |
| `legal_entity_updates.csv` | `legal_entity` | 15 | `legal_entity` уже импортирован |
| `legal_entity_deactivations.csv` | `legal_entity` | 3 | `legal_entity` уже импортирован |

## Порядок импорта

1. Загрузите контент-пак, чтобы сущности были созданы и опубликованы
   (см. `mdm-box/README.md`, раздел про content-pack).
2. Импортируйте файлы в порядке таблицы: сначала независимые сущности,
   затем `client.csv`, затем `contract.csv`.
3. `multi_attributes.csv` требует собственной сущности — команды ниже.

`client.csv` ссылается на golden keys `LE-000001 … LE-000012`, а
`contract.csv` — на `CL-000001 … CL-000012`. На чистой базе такие ключи
появятся после импорта `legal_entity.csv` и `client.csv` в том же порядке.
Если записи уже существуют, последовательность могла уйти вперёд — замените
значения `subject_ref` / `counterparty_ref` на реальные golden keys из
раздела «Записи». Ссылка на несуществующую запись отклоняется с `REJECTED`.

## Матчинг и повторный импорт

Create-request считает запись существующей, если совпал **любой** из `match_key`
опубликованной сущности (логика «ИЛИ»). Поэтому:

- повторная загрузка того же файла даёт `OK_EXISTING` благодаря
  `source_request_id = имя_файла:номер_строки`;
- в `contract.csv` у каждого клиента только один договор: `counterparty_ref`
  входит в match-ключи, и второй договор с тем же клиентом вернул бы
  `OK_EXISTING`, даже если номер другой;
- в `legal_entity.csv` уникальны и `inn`, и `ogrn`; повтор одного из них
  тоже даст `OK_EXISTING`.

## Формат файла

- UTF-8, разделитель — запятая, первая строка — коды атрибутов
  (`inn,kpp,ogrn,...`), а не их русские названия.
- Пустая ячейка = атрибут не передан. Обязательные атрибуты должны быть
  заполнены в каждой строке.
- Поля с запятыми и JSON-значения оборачиваются в двойные кавычки;
  кавычки внутри значения удваиваются:
  `"{""country"":""RU"",""city"":""Москва""}"`.
- Составные атрибуты (`legal_address`, `address`, `contact`) передаются
  JSON-объектом в одной ячейке.
- `enum` — одно из значений `enum_options` без пробелов вокруг.
- `date` — строка `YYYY-MM-DD`, `decimal`/`integer` — число без разделителей
  тысяч, `boolean` — `true` или `false`.

## Множественные атрибуты

Атрибут с `multiple: true` передаётся одной ячейкой с **JSON-массивом**.
В самом CSV кавычки удваиваются, как у любого JSON-значения:

```csv
code,tags,budget_items,start_dates,channels
CAMP-2026-001,"[""лето"",""акция""]","[120000,35000.5]","[""2026-06-01"",""2026-07-01""]","[""email"",""sms""]"
```

После снятия CSV-обёртки значения выглядят так:

| `data_type` | Значение в ячейке |
| --- | --- |
| `string` | `["основной","рабочий"]` |
| `decimal` | `[1000,2500.5]` |
| `integer` | `[1,2,3]` |
| `date` | `["2026-06-01","2026-07-01"]` |
| `enum` | `["email","sms"]` |
| `composed` | `[{"kind":"work","number":"+74951234567"}]` |

Правила:

- пустая ячейка означает «атрибут не передан», пустой массив `[]` — передан
  пустой список;
- если ячейка не является JSON-массивом (`x|y`, `1.5`, `a`), строка
  отклоняется с ошибкой «значение должно быть JSON-массивом»;
- для немножественного атрибута массив, наоборот, запрещён;
- каждый элемент проверяется по своему типу, regex, enum и `ref_targets`;
  элементы composed-типа рекурсивно проверяются по полям shared type.

Рабочие примеры: `multi_attributes.csv` для скалярных массивов и колонка
`phones` в `legal_entity.csv` / `person.csv` для множественного composed.

### Сущность для `multi_attributes.csv`

В контент-паке нет домена с множественными скалярными атрибутами, поэтому
сущность создаётся отдельно:

```bash
curl -X POST localhost:8080/api/metamodel/entities \
  -H 'Content-Type: application/json' \
  -d '{"code":"marketing_campaign","name":"Маркетинговая кампания",
       "kind":"flat","key_prefix":"MC"}'

curl -X PUT localhost:8080/api/metamodel/entities/marketing_campaign/draft \
  -H 'Content-Type: application/json' \
  -d '{"attributes":[
        {"code":"code","name":"Код кампании","data_type":"string","required":true},
        {"code":"tags","name":"Теги","data_type":"string","multiple":true},
        {"code":"budget_items","name":"Бюджет по статьям","data_type":"decimal","multiple":true},
        {"code":"start_dates","name":"Даты старта","data_type":"date","multiple":true},
        {"code":"channels","name":"Каналы","data_type":"enum","multiple":true,
         "enum_options":["email","sms","push","call"]}]}'

curl -X POST localhost:8080/api/metamodel/entities/marketing_campaign/publish
```

После публикации файл импортируется как обычно.

## Массовое обновление

`legal_entity_updates.csv` — пример массового обновления. CSV-импорт создания
не меняет существующие записи, поэтому для обновления используется отдельный
режим: колонка `golden_key` адресует запись, остальные колонки — изменяемые
атрибуты. Атрибуты, которых нет в файле, берутся из текущей версии.

```bash
curl -X POST localhost:8080/api/records/import/csv/updates \
  -F source_system=erp \
  -F entity_code=legal_entity \
  -F author=steward \
  -F change_reason='сверка с ЕГРЮЛ 2026' \
  -F file=@examples/csv/legal_entity_updates.csv
```

Правила:

- `golden_key` обязателен в заголовке; пустой ключ или отсутствующая запись —
  `REJECTED`;
- обновляются только `active`-записи; архивная запись, запланированная будущая
  версия и ошибки валидации дают `REJECTED` с причиной;
- каждая строка — отдельная транзакция и новая версия с автором и причиной,
  событие `Updated` с полным снапшотом;
- повторная загрузка того же файла с тем же `source_system` возвращает
  `OK_EXISTING` и не создаёт вторую версию; чтобы применить правки ещё раз,
  измените `source_system` или имя файла;
- пустая ячейка = «не менять»; очистить атрибут через CSV пока нельзя;
- результат строки — `OK_UPDATED`, `OK_EXISTING`, `REJECTED` или `ERROR`.

## Массовая архивация

Удаление в платформе — это архивация: запись получает статус `archived`,
версии и valid-time не меняются, в outbox пишется `Deactivated` с полным
снапшотом. Массовая архивация — отдельный режим с колонкой `golden_key`:

```bash
curl -X POST localhost:8080/api/records/import/csv/deactivations \
  -F source_system=erp \
  -F entity_code=legal_entity \
  -F author=steward \
  -F change_reason='закрытие контрагентов' \
  -F file=@examples/csv/legal_entity_deactivations.csv
```

Правила:

- `golden_key` обязателен; остальные колонки игнорируются;
- архивируются только `active`-записи; уже архивная запись, `merged_away`,
  отсутствующий golden key и запланированная будущая версия дают `REJECTED`;
- новая версия не создаётся, поэтому `version` в отчёте — версия на момент
  архивации;
- повтор файла с тем же `source_system` возвращает `OK_EXISTING` и не пишет
  событие `Deactivated` второй раз;
- результат строки — `OK_ARCHIVED`, `OK_EXISTING`, `REJECTED` или `ERROR`.

Через UI: **Импорт CSV** → «Операция: Архивация» → сущность, `source_system`,
автор и причина → файл → «Архивировать».

Через UI: **Импорт CSV** → «Операция: Обновление» → сущность, `source_system`,
автор и причина → файл → «Обновить».

## Импорт

Через UI: **Импорт CSV** → выбрать сущность → указать `source_system` →
выбрать файл → «Импортировать».

Через API:

```bash
curl -X POST localhost:8080/api/records/import/csv \
  -F source_system=legacy \
  -F entity_code=legal_entity \
  -F file=@examples/csv/legal_entity.csv
```

`source_request_id` формируется как `имя_файла:номер_строки`, поэтому повторная
загрузка того же файла не создаёт дубли (`OK_EXISTING`). Отчёт импорта содержит
построчный результат `OK_NEW / OK_EXISTING / REJECTED / ERROR` и причины
отклонения; в UI показывается сводка и таблица REJECTED-строк.
