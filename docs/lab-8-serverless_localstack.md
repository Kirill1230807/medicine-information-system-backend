# Лабораторна робота №8: Розгортання серверного застосунку в локальному AWS-середовищі за допомогою LocalStack

## 1. Мета та завдання роботи

Метою роботи є адаптація та розгортання серверного HTTP-застосунку у локальному емуляторі хмарного середовища AWS (**LocalStack**) з використанням архітектури **Serverless**:
* **Amazon API Gateway** — маршрутизація вхідних HTTP-запитів;
* **AWS Lambda** — виконання бізнес-логіки обробки запитів на Java;
* **Amazon DynamoDB** — збереження, отримання та видалення даних у NoSQL-сховищі;
* **AWS IAM** — керування правами виконання Lambda-функції.

---

## 2. Архітектура рішення

У межах проєкту `medicine-information-system-backend` реалізовано окремий Maven-модуль **`lambda-service`** (Java 21 / Maven), що виконує роль мікросервісу керування медичними нотатками пацієнтів (`MedicalNotes`).

### Схема взаємодії компонентів

```text
+---------------+       HTTP (REST)        +-----------------------+
|  HTTP Client  | -----------------------> |   Amazon API Gateway  |
| (PowerShell / |                          |   (MedicalNotesAPI)   |
|  curl/Postman)| <----------------------- |   Stage: dev          |
+---------------+      JSON Response       +-----------------------+
                                                       |
                                                       | AWS_PROXY Integration
                                                       v
+---------------+   AWS SDK v2 (DynamoDB)  +-----------------------+
|    Amazon     | <----------------------- |      AWS Lambda       |
|   DynamoDB    |                          | (medical-notes-lambda)|
| (MedicalNotes)| -----------------------> |   Runtime: java21     |
+---------------+     Item / Scan Data     +-----------------------+
```

### Опис компонентів системи

1. **LocalStack (`mis-localstack`):**
   * Запускається у Docker-контейнері (конфігурація у `docker-compose.localstack.yaml`) із відкритим портом шлюзу `4566`.
   * Активні сервіси: `lambda`, `apigateway`, `dynamodb`, `iam`, `logs`.
   * Прокинутий сокет Docker (`/var/run/docker.sock`) дозволяє LocalStack запускати окремі ізольовані контейнери для виконання Java Lambda-функцій.

2. **Amazon DynamoDB (`MedicalNotes`):**
   * NoSQL-таблиця зі схемою первинних ключів: `id` (`String`, Partition Key / `HASH`).
   * Режим тарифікації: `PAY_PER_REQUEST`.
   * Структура документа:
     * `id` (String, UUID) — унікальний ідентифікатор нотатки;
     * `patientId` (String) — ідентифікатор пацієнта;
     * `doctorName` (String) — ім'я лікаря;
     * `diagnosis` (String) — встановлений діагноз;
     * `note` (String) — текст рекомендацій або нотатки;
     * `createdAt` (String, ISO-8601) — час створення запису.

3. **AWS Lambda (`medical-notes-lambda`):**
   * Реалізована на Java (`com.bank.lambdaservice.handler.MedicalNoteLambdaHandler`) з використанням `aws-lambda-java-core`, `aws-lambda-java-events` та `software.amazon.awssdk:dynamodb`.
   * Збирається у єдиний виконуваний fat-JAR (`target/lambda-service-1.0.0.jar`) за допомогою плагіна `maven-shade-plugin`.
   * Клієнт DynamoDB використовує легкий HTTP-клієнт `UrlConnectionHttpClient` для мінімізації часу холодного старту JVM та підключається до LocalStack через змінну середовища `AWS_ENDPOINT_URL`.

4. **Amazon API Gateway (`MedicalNotesAPI`):**
   * REST API з ієрархією ресурсів `/notes` та `/notes/{id}`.
   * Інтеграція типу `AWS_PROXY` передає повний контекст HTTP-запиту (метод, шлях, параметри шляху, тіло запиту) безпосередньо в обробник `MedicalNoteLambdaHandler`.
   * Розгорнуто у стадію `dev`.

---

## 3. Специфікація HTTP API

Базовий URL після розгортання:
`http://localhost:4566/restapis/{API_ID}/dev/_user_request_`

| HTTP Метод | Маршрут | Призначення | Тіло запиту (JSON) | Коди відповіді |
| :--- | :--- | :--- | :--- | :--- |
| `POST` | `/notes` | Створення нової медичної нотатки | `{"patientId": "...", "doctorName": "...", "diagnosis": "...", "note": "..."}` | `201 Created`, `400 Bad Request` |
| `GET` | `/notes` | Отримання списку всіх медичних нотаток | — | `200 OK` |
| `GET` | `/notes/{id}` | Отримання нотатки за її UUID | — | `200 OK`, `404 Not Found` |
| `DELETE` | `/notes/{id}` | Видалення нотатки за її UUID | — | `200 OK`, `404 Not Found` |

---

## 4. Послідовність розгортання

### Крок 1. Запуск середовища LocalStack
```powershell
docker compose -f docker-compose.localstack.yaml up -d
```
Перевірка доступності сервісів:
```powershell
curl.exe http://localhost:4566/_localstack/health
```

### Крок 2. Збірка Java-модуля Lambda
```powershell
cd lambda-service
..\mvnw.cmd clean package
cd ..
```
У результаті створюється артефакт `lambda-service/target/lambda-service-1.0.0.jar`.

### Крок 3. Автоматизоване розгортання ресурсів через AWS CLI
Розгортання виконується скриптом `deploy-localstack.ps1`, який викликає офіційний образ `amazon/aws-cli` у Docker та автоматично виконує такі дії:
1. Створює IAM-роль виконання `lambda-execution-role` (`aws iam create-role`).
2. Створює таблицю DynamoDB `MedicalNotes` (`aws dynamodb create-table`).
3. Завантажує fat-JAR та реєструє Lambda-функцію `medical-notes-lambda` (`aws lambda create-function --runtime java21`).
4. Створює REST API `MedicalNotesAPI`, ресурси `/notes` та `/notes/{id}`, налаштовує методи `POST`, `GET`, `DELETE` з інтеграцією `AWS_PROXY` (`aws apigateway create-rest-api`, `create-resource`, `put-method`, `put-integration`).
5. Надає API Gateway дозвіл на виклик Lambda (`aws lambda add-permission`).
6. Публікує API у стадію `dev` (`aws apigateway create-deployment`) та виводить готовий `Base URL API`.

Запуск скрипту:
```powershell
powershell -ExecutionPolicy Bypass -File .\deploy-localstack.ps1
```

---

## 5. Перевірка роботи застосунку

Приклади тестових запитів через PowerShell (`$BASE_URL` — адреса, виведена скриптом `deploy-localstack.ps1`):

1. **Створення запису (`POST /notes`):**
   ```powershell
   $note = Invoke-RestMethod -Uri $BASE_URL -Method Post -ContentType "application/json" `
     -Body '{"patientId":"patient-101","doctorName":"Dr. Kovalenko","diagnosis":"Acute Bronchitis","note":"Prescribed rest and warm fluids"}'
   ```

2. **Отримання списку та запису за ID (`GET /notes`, `GET /notes/{id}`):**
   ```powershell
   Invoke-RestMethod -Uri $BASE_URL -Method Get
   Invoke-RestMethod -Uri "$BASE_URL/$($note.id)" -Method Get
   ```

3. **Пряма перевірка збережених даних у DynamoDB:**
   ```powershell
   docker run --rm --network host `
     -e AWS_ACCESS_KEY_ID=test -e AWS_SECRET_ACCESS_KEY=test -e AWS_DEFAULT_REGION=us-east-1 `
     amazon/aws-cli --endpoint-url=http://localhost:4566 dynamodb scan --table-name MedicalNotes
   ```

4. **Видалення запису (`DELETE /notes/{id}`):**
   ```powershell
   Invoke-RestMethod -Uri "$BASE_URL/$($note.id)" -Method Delete
   ```