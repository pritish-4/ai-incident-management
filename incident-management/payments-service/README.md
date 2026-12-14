# Simulated Payments Service

A standalone Java 21 Spring Boot service at `http://127.0.0.1:8082`. Use fictional amounts and currencies. The API accepts an amount in minor units and a three-letter uppercase currency code. It is intended for loopback development.

## Start the service

In MySQL Workbench, create a dedicated `checkout_payments` schema. The service creates its table on startup. The application account needs CREATE, SELECT, INSERT, and UPDATE on that schema.

Open PowerShell or IntelliJ's Terminal at the repository root. If Maven is unavailable on PATH, uncomment the second Maven assignment and adjust the bundled Maven path to match your installation.

```powershell
cd incident-management/payments-service

$paymentsMaven = 'mvn'
# $paymentsMaven = 'C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.3\plugins\maven-plugin\lib\maven3\bin\mvn.cmd'

$env:PAYMENTS_DB_USER = Read-Host 'MySQL username'
$env:PAYMENTS_DB_PASSWORD = [System.Net.NetworkCredential]::new(
    '', (Read-Host 'MySQL password' -AsSecureString)
).Password

try {
    & $paymentsMaven spring-boot:run
} finally {
    Remove-Item Env:PAYMENTS_DB_USER, Env:PAYMENTS_DB_PASSWORD -ErrorAction SilentlyContinue
}
```

Set `PAYMENTS_DB_URL` if your database URL differs from `jdbc:mysql://127.0.0.1:3306/checkout_payments`.

## Verify in Postman

Generate a fresh attempt UUID for each scenario. Send `PUT /payments/{attemptId}` with a raw JSON body.

```json
{
  "amountMinor": 1999,
  "currency": "USD",
  "scenario": "TIMEOUT_AFTER_APPROVAL"
}
```

| Scenario | First response |
| --- | --- |
| `APPROVE` | HTTP 200 and `AUTHORIZED` |
| `DECLINE` | HTTP 200 and `DECLINED` |
| `TIMEOUT_AFTER_APPROVAL` | The service commits `AUTHORIZED` and delays its response, then returns HTTP 504. A client with a shorter deadline may time out first. |

After a timeout, send `GET /payments/{attemptId}` or repeat the original PUT with the same UUID and body. Both return HTTP 200 and the current persisted state. Changing the amount, currency, or scenario for the same UUID returns HTTP 409.

Send `PUT /payments/{attemptId}/void` with an empty body. An authorized attempt becomes `VOIDED` and repeating the void returns the same result. Replaying the original authorization also returns `VOIDED`. Voiding a declined attempt returns HTTP 409. Lookup and void return HTTP 404 for unknown attempts.

## Run integration tests

Create a separate `checkout_payments_test` schema. Give the test account the same grants there plus DELETE for fixture cleanup. Set `PAYMENTS_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/checkout_payments_test` and replace the startup command in the block above with `& $paymentsMaven test`. The HTTP integration tests are skipped when that URL is absent.
