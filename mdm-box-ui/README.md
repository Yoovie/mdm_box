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

- **Метамодель** — сущности, published/draft-версии, атрибуты и публикация; импорт ZIP контент-пака; атрибуты `enum`, `ref` и `composed` с выбором существующих целей и shared types.
- **Записи** — поиск по golden key, current/as-of чтение, версии, редактирование и отмена будущей версии.
- **Create-request** — создание записи с идемпотентным request ID и результатами валидации.
- **Импорт CSV** — загрузка файла и построчный отчёт по отклонённым строкам.
- **Outbox** — лента Created/Updated с фильтром по сущности и JSON payload.

Ошибки API показываются текстом ответа бэкенда. Конфликты обновления `409` выделены отдельно.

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

Тест проверяет импорт контент-пака, сложные типы атрибутов, метамодель, create-request (`OK_NEW`, `OK_EXISTING`, `REJECTED`), поиск, обновление, as-of, конфликт `409`, отмену будущей версии, CSV и outbox. Также проверяются отсутствие HTTP 404, необработанных ошибок страницы и неожиданных ошибок консоли; сетевой log ожидаемого `409` исключён отдельно.
