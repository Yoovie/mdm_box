# Примеры CSV для импорта сущностей

Набор файлов для страницы **«Импорт CSV»** и API импорта. Файлы собраны под
**текущую опубликованную метамодель** на `http://localhost:5173/metamodel`
(активные сущности: `legal_entity`, `person`, `product`, `outlet`,
`product_variant`). В каждом файле **60 строк данных** (плюс строка заголовка).

| Файл | Сущность | Строк | Назначение / зависимости |
| --- | --- | ---: | --- |
| `legal_entity.csv` | `legal_entity` (LE) | 60 | Создание. Составные `contact` и `phones` передаются JSON-массивами, `legal_address` — JSON-объектом |
| `person.csv` | `person` (PE) | 60 | Создание. `contact` — JSON-объект; `gender` — `Male`/`Female` |
| `product.csv` | `product` (PR) | 60 | Создание. Уникальные `sku` и `gtin` |
| `outlet.csv` | `outlet` (OT) | 60 | Создание. В текущей схеме у `outlet` только обязательный `name` |
| `product_variant.csv` | `product_variant` (PRV) | 60 | Создание. `product` — `ref` на `PR-000001…PR-000060`; импортировать **после** `product.csv` |
| `legal_entity_updates.csv` | `legal_entity` | 60 | Полное обновление всех published-атрибутов (`golden_key` + все 8 атрибутов) для `LE-000001…LE-000060` |
| `legal_entity_deactivations.csv` | `legal_entity` | 60 | Массовая архивация (`golden_key`) для `LE-000001…LE-000060` |

## Состав колонок

Файлы соответствуют опубликованным версиям метамодели, а не исходному
контент-паку: например, у `legal_entity` сейчас нет атрибутов `status` и
`name_short`, зато есть множественный составной `contact`, у `outlet`
опубликован только `name`, а у `product_variant` — `name` и `ref` на `product`.

- **`legal_entity.csv`**: `contact, inn, kpp, legal_address, name_full, ogrn, opf, phones`.
  `inn` — 10 цифр (обязательный, уникальный, match-key), `kpp` — 9 цифр,
  `ogrn` — 13 цифр (match-key), `name_full` — обязательный. `contact` и `phones` —
  массивы объектов (`[{"phone": "...", "email": "..."}]`), `legal_address` —
  объект адреса.
- **`person.csv`**: `birth_date, contact, first_name, gender, inn, last_name, middle_name, snils`.
  Обязательные: `first_name`, `last_name`. `gender` — значения enum-типа `gender`
  (`Male`, `Female`). `inn` — 12 цифр (match-key), `snils` — 11 цифр.
- **`product.csv`**: `brand, description, gtin, name, sku, weight_kg`.
  Обязательные: `name`, `sku`; `sku` уникален и входит в match-ключи, `gtin` —
  8–14 цифр и match-key.
- **`outlet.csv`**: `name`.
- **`product_variant.csv`**: `name, product`. `product` — golden key записи
  `product` (префикс `PR`), существование цели проверяется при импорте.
- **`legal_entity_updates.csv`**: `golden_key, contact, inn, kpp, legal_address, name_full, ogrn, opf, phones` — полный снапшот записи; отсутствующая колонка даёт 400, пустая необязательная ячейка очищает атрибут.
- **`legal_entity_deactivations.csv`**: `golden_key`.

## Порядок импорта

1. `legal_entity.csv`, `person.csv`, `product.csv`, `outlet.csv` — независимые сущности.
2. `product_variant.csv` — после `product.csv` (ссылки на `PR-000001…PR-000060`).
3. Опционально `legal_entity_updates.csv`, затем `legal_entity_deactivations.csv`.

На чистой базе golden keys выдаются последовательно: `LE-000001…`, `PE-000001…`,
`PR-000001…`, `OT-000001…`, `PRV-000001…`. Если в базе уже есть записи и
последовательности ушли вперёд, замените ссылки `product` в `product_variant.csv`
и `golden_key` в файлах обновления/архивации на реальные ключи из раздела «Записи».
Если импортировать `product_variant.csv` до `product.csv`, строки с несуществующим
`PR-…` получат `REJECTED`.

Через UI: **Импорт CSV** → выбрать операцию (`Создание` / `Обновление` /
`Архивация`), сущность, `source_system`, при необходимости автора и причину →
выбрать файл → выполнить импорт.

Через API:

```bash
curl -X POST localhost:8080/api/records/import/csv \
  -F source_system=legacy \
  -F entity_code=legal_entity \
  -F file=@examples/csv/legal_entity.csv

curl -X POST localhost:8080/api/records/import/csv/updates \
  -F source_system=erp -F entity_code=legal_entity \
  -F author=steward -F change_reason='сверка с ЕГРЮЛ 2026' \
  -F file=@examples/csv/legal_entity_updates.csv

curl -X POST localhost:8080/api/records/import/csv/deactivations \
  -F source_system=erp -F entity_code=legal_entity \
  -F author=steward -F change_reason='закрытие контрагентов' \
  -F file=@examples/csv/legal_entity_deactivations.csv
```

## Формат CSV

- UTF-8, разделитель — запятая, первая строка — коды атрибутов.
- Пустая ячейка = атрибут не передан; для полного `update` необязательный атрибут удаляется, обязательный даёт `REJECTED`.
- JSON-значения и поля с запятыми оборачиваются в двойные кавычки, внутренние
  кавычки удваиваются: `"{""country"":""RU"",""city"":""Москва""}"`.
- Множественные атрибуты (`contact`, `phones`) — JSON-массив в одной ячейке:
  `"[{""phone"":""+74951234567"",""email"":""le001@example.ru""}]"`.
- Составные атрибуты (`legal_address`, `contact`, элементы `phones`) — JSON-объект
  по полям соответствующего составного типа.
- Даты — `YYYY-MM-DD`, числа — с точкой в качестве разделителя.

## Матчинг и повторный импорт

- Create-request считает запись существующей при совпадении **любого** `match_key`
  (логика «ИЛИ»), поэтому в файлах все значения match-ключей уникальны:
  `legal_entity` — `inn`/`ogrn`, `person` — `inn`, `product` — `sku`/`gtin`;
  у `outlet` и `product_variant` match-ключей нет.
- `source_request_id = имя_файла:номер_строки:<хэш строки>`, поэтому повторная загрузка того же
  файла возвращает прежний результат (`OK_EXISTING`/`OK_UPDATED`/`OK_ARCHIVED`), а
  исправленная строка с тем же именем файла получает новый ID и обрабатывается заново.
- Обновление (`updates`) заменяет запись целиком: в заголовке нужны `golden_key` и все published-атрибуты, masked-поля задаются реальными значениями (не `***`), и создаёт новую версию;
  архивация (`deactivations`) переводит `active → archived` без новой версии.
  Повтор файла идемпотентен; чтобы применить те же правки ещё раз, измените
  `source_system` или имя файла.
- Для генерации использованы корректные контрольные суммы ИНН и EAN-13, хотя
  сервер сейчас проверяет только regex-формат.
