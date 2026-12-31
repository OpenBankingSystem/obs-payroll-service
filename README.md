# obs-payroll-service

Окремий зарплатний backend: Java 25, Spring Boot 4.0.11, Spring Data JPA, PostgreSQL 18, Flyway. Предметна логіка відокремлена від HTTP, БД і платіжного gRPC. Рукописний Java-код використовує явні типи.

Сервіс зберігає зарплатні проєкти, працівників, фіксовані/погодинні ставки, щоденний табель, місячні звіти, премії, нарахування, аванси, податки та документи. Підтверджена відомість автоматично створює завдання на чернетки зарплатних і податкових платежів у Payment service. Банк отримує платіж через його чинний процес перевірки, підписання та відправлення.

## Предметна модель

- `domain/compensation`, `domain/tax`: чистий розрахунок у копійках із округленням HALF_UP; фіксований оклад пропорційно відпрацьованому плану або погодинна ставка за хвилинами; премії й додаткові нарахування.
- `domain`: проєкт, працівник, табель, місячний звіт, незмінна відомість і підсумки. Нарахування зберігає ставку, профіль оподаткування, версії джерел і податкової політики.
- `application`: сценарії, порти власності/доступу/зберігання/платежів, підтвердження та outbox worker.
- `infrastructure`: Spring Data JPA, PostgreSQL receipts/locks, lease платежів, gRPC mTLS Auth/Access/Payment.
- `web`: клієнтський API, внутрішні та CRM маршрути, документи, перевірка identity, помилки без персональних даних.

Власна схема БД `payroll`: `payroll_record`, `payroll_tax_policy`, `payroll_settlement`, `payroll_payment_job`, `payroll_receipt`, `payroll_audit`, `payroll_documents`, `payroll_document_content`. Записи табелю й звітів мають окремі версії, пошукові колонки та повний JSON-знімок. Фіналізований місяць працівника має унікальний settlement у межах компанії.

## API

[OpenAPI 3.1](docs/openapi.json) описує клієнтські, CRM і внутрішні маршрути та схеми JSON. Базові шляхи:

| Споживач | Base path | Авторизація |
| --- | --- | --- |
| Клієнт / браузер | `/api/v1/payroll/projects` | Bearer, актуальні Auth + Access; clientId береться з identity |
| CRM | `/crm/v1/clients/{clientId}/payroll/projects` | mTLS SPIFFE + прив'язка до дозволених компаній |
| Внутрішній сервіс | `/internal/v1/clients/{clientId}/payroll/projects` | mTLS SPIFFE, окремі reader/writer allowlist |

| Метод / шлях від base path | Дія |
| --- | --- |
| `POST /`, `GET /` | Створити / переглянути проєкти |
| `GET /{projectId}`, `PUT /{projectId}` | Прочитати / змінити реквізити договору й одержувачів податків |
| `POST /{projectId}/employees`, `GET /{projectId}/employees` | Додати / переглянути працівників |
| `GET /{projectId}/employees/{employeeId}`, `PUT ...` | Прочитати / змінити працівника |
| `PATCH /{projectId}/employees/{employeeId}/compensation` | Установити оклад чи погодинну ставку |
| `PUT /{projectId}/employees/{employeeId}/time-entries/{date}` | Створити / змінити щоденний табель |
| `GET /{projectId}/employees/{employeeId}/time-entries?from=2026-10-01&to=2026-10-31` | Прочитати табель |
| `PUT /{projectId}/employees/{employeeId}/reports/{period}` | Подати місячний звіт |
| `GET /{projectId}/employees/{employeeId}/reports`, `GET .../{period}` | Переглянути місячні звіти |
| `PUT /{projectId}/reports` | Пакет звітів до 500 працівників в одній транзакції |
| `POST /{projectId}/runs`, `GET /{projectId}/runs` | Розрахувати / переглянути відомості |
| `GET /{projectId}/runs/{runId}` | Повний розрахунок gross/net/податків із джерелами |
| `POST /{projectId}/runs/{runId}/finalize` | Підтвердити, сформувати CSV і завдання на чернетки платежів |
| `GET /{projectId}/runs/{runId}/payments` | Доставка чернеток, зовнішні paymentId/revision/state, помилки та наступна спроба |
| `/{projectId}/documents` | Завантаження, метадані, контент, зміна стану й відкликання документів |

Суми — цілі копійки UAH, час — хвилини, період — `YYYY-MM`. Списки використовують `size=100&page=0` (до 500); документи — `limit=100&page=0` (до 200). JSON невідомих і дубльованих полів відхиляється; максимум 1 MiB на JSON-запит, 10 MiB на файл документа.

Для змін payroll обов'язковий `Idempotency-Key` до 128 символів. Повторення з тим самим actor/client і payload повертає початкову відповідь. Інший payload із тим самим ключем — 409. Зміни передають `expectedRevision`; створення табелю/звіту — 0, зміна — фактична версія. Документи використовують власний `expectedVersion`.

Права Access: `PAYROLL:READ`, `MANAGE`, `CALCULATE`, `CREATE_PAYMENTS` для ресурсу `PAYROLL_PROJECT`. Підтвердження вимагає `CREATE_PAYMENTS`. Gateway публікує клієнтські маршрути; CRM та internal доступні напряму за mTLS.

## Приклади

Зміна окладу (`PATCH .../employees/{employeeId}/compensation`):

```json
{
  "expectedRevision": 1,
  "details": { "type": "FIXED", "rateMinor": 2000000 }
}
```

Для погодинної оплати: `{"type":"HOURLY","rateMinor":25000}` — 250 UAH за годину.

Місячний звіт (`PUT .../employees/{employeeId}/reports/2026-10`):

```json
{
  "expectedRevision": 0,
  "details": {
    "period": "2026-10",
    "basis": "MONTHLY",
    "appliedCompensation": { "type": "FIXED", "rateMinor": 2000000 },
    "work": {
      "workedMinutes": 9600,
      "plannedMinutes": 9600,
      "bonusMinor": 200000,
      "adjustmentsMinor": 0,
      "advancesPaidMinor": 0,
      "claimedGrossMinor": 2200000,
      "claimedNetMinor": 1694000
    },
    "externalReference": "crm-payroll-2026-10-employee-42"
  }
}
```

`appliedCompensation` — фактична ставка конкретного місяця, її можна передати з CRM. Працівник також має базову ставку для наступних звітів. `DAILY` потребує табелю; якщо щоденні записи вже є, їхні суми повинні точно збігатися з місячним звітом незалежно від `basis`. Введення часу поза строком працевлаштування відхиляється. Пакетний звіт має `{"reports":[{"employeeId":"UUID","expectedRevision":0,"details":{...}}]}`; помилка будь-якого рядка скасовує весь пакет.

`claimedGrossMinor` і `claimedNetMinor` — необов'язкові контрольні суми CRM, що звіряються з розрахунком. `alreadyPaidTaxes` зберігає сплачені ПДФО/ВЗ/ЄСВ; аванс зменшує залишок net, сплачені податки зменшують окремі податкові платежі. Такі суми потребують `supportingDocuments` — UUID документів `TAX_EVIDENCE` / `BANK_RESPONSE` цього проєкту. Уже сплачені суми не можуть перевищувати місячне нарахування.

`appliedTaxProfile` у місячному звіті необов'язковий: він дозволяє зафіксувати умови конкретного місяця, зокрема неповний місяць роботи та право на ПСП. Без нього застосовується профіль працівника. Право на пільги й спеціальний ЄСВ підтверджує роботодавець. Працівнику зі зафіксованим звільненням можна нарахувати остаточну зарплату за місяць роботи.

Створення відомості (`POST .../runs`):

```json
{
  "period": "2026-10",
  "paymentDate": "2026-10-31",
  "documentNumber": "ЗП-2026-10-001",
  "employeeIds": ["01900000-0000-7000-8000-000000000006"]
}
```

Порожній `employeeIds` обирає працівників цього проєкту, які працювали у зазначеному місяці. До 500 рядків; для більшого складу потрібно явно розбивати відомості. Змінені реквізити, ставка або звіт роблять попередній розрахунок непридатним для підтвердження — створіть актуальний розрахунок. `POST .../runs/{runId}/finalize` приймає `{"expectedRevision":1}` і новий Idempotency-Key.

Підтвердження атомарно зберігає settlement, CSV-реєстр і outbox. Повторний розрахунок/виплата цього місяця працівника блокується; табель і звіт фіналізованого місяця не редагуються. Донарахування та сторнування закритого місяця потребують окремого сценарію коригування. Поточна модель підтримує одну остаточну місячну відомість і облік уже сплачених авансів.

## Банки, податки й платежі

- [Банківські реквізити та офіційні джерела](docs/BANK-FIELDS.md)
- [Податкові правила й межі застосування](docs/TAX-RULES.md)
- [Платіжний контракт і конфігурація](docs/PAYMENTS.md)
- [Документи, стани та CRM bindings](docs/DOCUMENTS.md)

Початкова політика БД покриває 2026 рік: ПДФО 18%, ВЗ 5%, ЄСВ роботодавця 22%, за документованих умов 8,41%; мінімальна зарплата 8 647 UAH і максимальна база ЄСВ 172 940 UAH. ПСП зменшує тільки базу ПДФО. Інший період без перевіреної політики відхиляється. Нові політики додаються окремою Flyway-міграцією; діапазони не можуть перетинатися. Це зарплатні нарахування, не повна система кадрового обліку, лікарняних, відпусток або звітності ДПС.

Проєкт містить юридичну назву/ЄДРПОУ, банк, номер і дату договору, bankProjectReference, sourceAccountId, optional commissionAccountId/transitIban та фактичних одержувачів податків. Працівник містить CRM reference, табельний номер, ПІБ, РНОКПП, дати роботи, підрозділ/посаду, IBAN/банк, bankEmployeeReference та необов'язкові cardId/storedCardToken. PAN/CVV/PIN тут не зберігаються. Поточний платіжний контракт підтримує числовий РНОКПП; паспортна альтернатива потребує окремого розширення ідентифікації.

CSV — спільний реєстр із періодом, номером відомості, табельним номером, ПІБ, РНОКПП, IBAN і залишком net. Його UUID повертається як `registerDocumentId`; завантаження через documents content API. Формат імпорту конкретного банку підключається за його специфікацією. Реквізити ДПС задаються явно: для ЄСВ бюджетний код необов'язковий, код виду сплати `101` не є кодом бюджетної класифікації.

Worker з lease та обмеженим backoff створює чернетки поза транзакцією нарахування. Неоднозначна відповідь повторює той самий збережений ключ та інструкцію. Після створення worker читає зовнішні стани до `EXECUTED`/`REJECTED`/`CANCELLED`; статус `FAILED` може бути змінений чинним процесом Payment service. Стан `DRAFT` не означає виплату. При відмові залежності завдання залишається у БД з кодом помилки; реквізити інструкції не змінюються автоматично.

## Запуск і перевірка

Для запуску потрібен SunJSSE з `X25519MLKEM768` (перевірено на Temurin 25.0.5.1). [Спільна політика TLS 1.3](../obs-tls/README.md) забороняє класичний обмін ключами. Перед прямим викликом Maven виконайте `mvn -f ../obs-tls/pom.xml install`.

Потрібні JDK 25, Maven 3.9+, Docker для інтеграційних тестів. `scripts/verify.sh` перевіряє явні Java-типи й запускає всі тести та збірку; налаштовує Docker Desktop socket override на macOS.

```bash
./scripts/verify.sh
```

Перевірено 10.10.2026: payroll `clean verify` — 93 тести, Payment — 65, Gateway — 115, Access — 41; без помилок і пропусків. Зібраний JAR окремо запущено з production YAML, тимчасовим PostgreSQL 18 і TLS: readiness `UP`, публічний запит без Bearer та внутрішній запит без client certificate — 401. Тимчасові процеси, БД і сертифікати після перевірки видалено.

Для локального запуску скопіюйте `.env.example` у `.env`, задайте пароль БД і шляхи до server TLS certificate/private key/CA. Завантажте ці змінні у середовище процесу. `compose.yml` запускає окремий PostgreSQL на localhost:5443; сервіс HTTPS за замовчуванням використовує 18097 із env example.

```bash
docker compose up -d postgres
SPRING_PROFILES_ACTIVE=dev java -jar target/obs-payroll-service-0.1.0-SNAPSHOT.jar
```

Auth/Access та Payment адреси й mTLS матеріали налаштовуються окремо. У прикладі всі gRPC адреси треба узгодити з власним розгортанням. Незадана залежність відмовляє в доступі/операції; часткова TLS-конфігурація відхиляється під час старту. Сертифікат payroll потрібно включити до Auth `AUTH_SESSION_READERS`, Access `ACCESS_RESOURCE_CALLERS` і Payment `PAYMENT_PAYROLL_CREATORS`; сертифікат Payment — до Account `ACCOUNT_READERS`. Gateway upstream `GATEWAY_PAYROLL_URI` має довіряти CA payroll.

CRM allowlist і client bindings задаються додатковим Spring YAML (приклад у DOCUMENTS.md), який можна підключити через `SPRING_CONFIG_ADDITIONAL_LOCATION`. Порожні allowlist нічого не дозволяють. Health probes: `/actuator/health/liveness`, `/actuator/health/readiness`; подробиці вимкнено.

Dockerfile збирає сервіс на Temurin 25 й запускає jar під UID 10001. Для production потрібні власні сертифікати, секрети БД, актуальні реквізити ДПС та доступи до залежностей.

### Transactional audit

Mutations append protobuf JSON audit events to `payroll.audit_outbox` in their local database transaction. A local relay publishes to `obs.audit.events.v1` with idempotence and broker acknowledgements; retry preserves event IDs. Rejected attempts are written independently after business rollback. Plain reads and idempotency replays do not append mutation events.

Kafka brokers use `spring.kafka.bootstrap-servers` (`AUDIT_KAFKA_BOOTSTRAP_SERVERS`). Standard `spring.kafka` TLS/SASL configuration applies. `obs.audit.relay-enabled=false` pauses publishing while durable audit writes remain active. `scripts/verify.sh` installs the sibling audit API contract before verification. Build the container from the banking directory: `docker build -f obs-payroll-service/Dockerfile .`.

Audit implementation and operating controls: [docs/AUDIT.md](docs/AUDIT.md).
