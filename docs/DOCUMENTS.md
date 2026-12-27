# Документи зарплатного проєкту

Документи та їхні незмінні байти зберігаються у власній PostgreSQL: `payroll_documents` і `payroll_document_content`. Контент не передається через довільні зовнішні URL. Метадані містять SHA-256, розмір, MIME, власника, проєкт, за потреби працівника / розрахунок, номер документа, дату, банківський reference і поточну версію. Перегляд списку не завантажує байти документа.

Типи: `AGREEMENT`, `APPLICATION`, `EMPLOYEE_ENROLLMENT`, `PAYROLL_REGISTER`, `TAX_EVIDENCE`, `BANK_RESPONSE`. Це спільна модель вкладень; банк визначає обов'язковість конкретних заяв, договорів, підписів і формату реєстру. Збереження чи зміна стану вкладення саме по собі не відправляє документ у банк і не підписує його.

## API

Для браузера base path: `/api/v1/payroll/projects/{projectId}/documents`. Дійсний Bearer токен перевіряє Auth; актуальне членство та права `PAYROLL:READ` / `PAYROLL:MANAGE` перевіряє Access для `PAYROLL_PROJECT:{projectId}`.

Для CRM: `/crm/v1/clients/{clientId}/payroll/projects/{projectId}/documents`. Для довірених внутрішніх сервісів: `/internal/v1/clients/{clientId}/payroll/projects/{projectId}/documents`. Обидва вимагають справжнього клієнтського TLS сертифіката з єдиною SPIFFE URI SAN. CRM має явні дозволені `clientId` у конфігурації; підміна tenant у path повертає 403. `X-Client-Id`, `X-Workload-Identity`, forwarded-сертифікати не встановлюють identity.

| Метод / шлях від base path | Результат |
| --- | --- |
| `POST /` | multipart upload; новий документ у `STORED`, version 1 |
| `GET /?limit=100&page=0` | Список метаданих; limit 1–200 |
| `GET /{documentId}` | Метадані |
| `GET /{documentId}/content` | Байти attachment з `Cache-Control: no-store` |
| `PATCH /{documentId}` | Зміна стану / банківських метаданих із expectedVersion |
| `DELETE /{documentId}?expectedVersion=1` | Відкликання із збереженням контенту та SHA-256 |

Усі читання / зміни перевіряють належність документа `clientId` і `projectId`. Зв'язані `runId` та `employeeId` також перевіряються в межах цього проєкту. Чужий документ повертає 404.

## Завантаження

Multipart має JSON part `metadata` з `Content-Type: application/json` і part `file` з фактичним MIME:

```json
{
  "type": "EMPLOYEE_ENROLLMENT",
  "employeeId": "01900000-0000-7000-8000-000000000006",
  "runId": null,
  "bankReference": null,
  "documentNumber": "ЗП-42",
  "documentDate": "2026-10-10"
}
```

Допустимі `application/pdf`, `application/xml`, `text/xml`, `text/csv`, `text/plain`, максимум 10 MiB на файл. PDF перевіряється за сигнатурою; текст має бути UTF-8; XML перевіряється без DTD, зовнішніх entity чи мережевого доступу. Імена файлів не можуть містити шляхи або керуючі символи. Тип / розмір / формат перевіряються до збереження. Окремий servlet multipart limit має бути налаштований на 10MB для файлу і 11MB для запиту. Gateway стандартно допускає до 12MB.

Повторне завантаження створює новий документ. API не перезаписує bytes існуючого документа. Генератор розрахунку може додавати CSV через `PayrollDocumentService.store(...)`; це внутрішній порт з тими самими перевірками власності й контенту.

## Стани та конкурентні зміни

`STORED → SUBMITTED → ACCEPTED | REJECTED`; відхилений документ можна знову перевести у `SUBMITTED`. Будь-який активний стан можна перевести у `REVOKED`. Прийнятий документ не повертається у чернетку. Відкликаний документ доступний як metadata, завантаження контенту повертає 410.

Приклад PATCH:

```json
{
  "expectedVersion": 1,
  "state": "SUBMITTED",
  "bankReference": "bank-register-982",
  "documentNumber": "ЗП-42",
  "documentDate": "2026-10-10"
}
```

Успішна зміна збільшує version. Застаріла версія повертає 409. PATCH є повною заміною змінних metadata: передайте наявні bankReference, documentNumber і documentDate, якщо їх потрібно зберегти. Запис зберігає авторів та час створення / останньої зміни, bytes і SHA-256 залишаються незмінними.

## CRM tenant bindings

У Spring YAML URI map key треба взяти у квадратні дужки, щоб binder зберіг символи `/` і `:`:

```yaml
payroll:
  workloads:
    readers:
      - spiffe://obs.local/reporting
    writers:
      - spiffe://obs.local/payroll-orchestrator
    crm-clients:
      "[spiffe://obs.local/crm/company-a]":
        - 01900000-0000-7000-8000-000000000001
```

Порожні allowlist і bindings нічого не дозволяють. Readers не можуть писати; writers не отримують read автоматично. CRM binding надає доступ до API зазначених клієнтів. Сервер має перевіряти CA chain під час TLS handshake, `server.forward-headers-strategy=none`, client auth `WANT` для сумісності з Bearer браузера. Внутрішні / CRM маршрути не публікуються Gateway.
