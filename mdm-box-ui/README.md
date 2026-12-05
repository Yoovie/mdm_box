# mdm-box-ui

Десктопная админ-консоль для MDM/НСИ-платформы `mdm-box`. Работает только с живым API, без моков.

## Стек

React, TypeScript, Vite, Tailwind CSS, shadcn/ui-компоненты, React Router, TanStack Query.

## Запуск

Сначала поднимите бэкенд из соседнего каталога `mdm-box`:

```bash
cd ../mdm-box
docker compose up -d postgres
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

Профиль `dev` разрешает CORS только для `http://localhost:5173`. Затем запустите UI:

```bash
cd ../mdm-box-ui
npm install
npm run dev
```

Откройте `http://localhost:5173` (именно `localhost`, а не другой origin).

## Разделы

- **Метамодель** — сущности, published/draft-версии, атрибуты и публикация; история всех версий с раскрытием снапшотов; импорт ZIP контент-пака; атрибуты `enum`, `ref`, `composed` и множественные значения с выбором существующих целей и shared types.
- **Записи** — keyset-список с настраиваемыми колонками published-схемы и фильтрами по индексированным атрибутам, компактные ярлыки статуса, поиск по golden key, current/as-of чтение, версии, просмотр и key-diff по клику на карточку версии, редактирование и отмена будущей версии.
- **Create-request** — создание записи с идемпотентным request ID и результатами валидации.
- **Импорт CSV** — загрузка файла и построчный отчёт по отклонённым строкам.
- **Outbox** — лента Created/Updated с фильтром по сущности и JSON payload.

Ошибки API показываются текстом ответа бэкенда. Конфликты обновления `409` выделены отдельно.
Дата и время во всех разделах выводятся в часовом поясе Europe/Moscow в формате
`dd/mm/yy, hh:mm:ss`; placeholder golden key строится из префикса выбранной сущности.

Страница записей использует API списка и получает всю историю одним запросом:

```bash
curl 'localhost:8080/api/records/legal_entity?limit=25&status=active&inn=7707083893'
curl 'localhost:8080/api/records/legal_entity?limit=25&cursor=123'
curl localhost:8080/api/records/legal_entity/LE-000001/versions
```

`next_cursor` из ответа передаётся в `cursor` кнопкой «Загрузить ещё». Нумерованных страниц
и запросов `COUNT(*)` нет. Список атрибутных фильтров строится по `match_key` и
`unique_per_entity` из published-версии метамодели.

## Проверки

```bash
npm run lint
npm run build
```

Сквозной браузерный сценарий требует запущенные dev-бэкенд и UI. Он создаёт отдельную сущность и проходит полный цикл без очистки или изменения других данных:

```bash
npx playwright install chromium
npm run test:e2e
```

Тест проверяет импорт контент-пака, сложные и множественные типы атрибутов, историю метамодели, create-request (`OK_NEW`, `OK_EXISTING`, `REJECTED`), вложенную валидацию composed, поиск, обновление, as-of, конфликт `409`, отмену будущей версии, CSV и outbox. Отдельный сценарий проверяет keyset-пагинацию, настраиваемые колонки, фильтр и key-diff версий одним запросом истории. Также проверяются отсутствие HTTP 404, необработанных ошибок страницы и неожиданных ошибок консоли; сетевые log ожидаемых `409`/`422` исключены отдельно.
