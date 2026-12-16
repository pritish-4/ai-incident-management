# Orders Service

Orders coordinates the local checkout demo. It runs at `http://127.0.0.1:8083` and uses Inventory on port 8081 and simulated Payments on port 8082. The client supplies fictional checkout amounts and a payment scenario. The three services are intended for trusted local use on loopback.

## Start Orders

Create a dedicated `checkout_orders` schema in MySQL Workbench. Give the application account CREATE, SELECT, INSERT, and UPDATE on the schema. Spring creates the table when Orders starts. Start [Inventory](../inventory-service/README.md) and [Payments](../payments-service/README.md) in their own terminals.

Open PowerShell or IntelliJ's Terminal at the repository root. If Maven is unavailable on PATH, uncomment the second Maven assignment and adjust the bundled Maven path to match your installation.

```powershell
cd incident-management/orders-service

$ordersMaven = 'mvn'
# $ordersMaven = 'C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.3\plugins\maven-plugin\lib\maven3\bin\mvn.cmd'

$env:ORDERS_DB_USER = Read-Host 'MySQL username'
$env:ORDERS_DB_PASSWORD = [System.Net.NetworkCredential]::new(
    '', (Read-Host 'MySQL password' -AsSecureString)
).Password

try {
    & $ordersMaven spring-boot:run
} finally {
    Remove-Item Env:ORDERS_DB_USER, Env:ORDERS_DB_PASSWORD -ErrorAction SilentlyContinue
}
```

The default database URL is `jdbc:mysql://127.0.0.1:3306/checkout_orders`. Set `ORDERS_DB_URL` to override it, or set `INVENTORY_BASE_URL` and `PAYMENTS_BASE_URL` if the other local services use different ports.

See [local checkout monitoring](../monitoring/README.md) for the Prometheus endpoint and the one-time ALTER permission needed when upgrading an existing Orders schema.

## Try a checkout in Postman

Seed one unit of a fresh product in the Inventory schema, as described in its README. Send `POST http://127.0.0.1:8083/orders` with a fresh UUID in the `Idempotency-Key` header and a raw JSON body. Replace the product UUID below with the one you seeded.

```json
{
  "productId": "c672248b-0a3a-43d6-950a-90f359c47649",
  "quantity": 1,
  "amountMinor": 1999,
  "currency": "USD",
  "scenario": "TIMEOUT_AFTER_APPROVAL"
}
```

- The first response is `202 Accepted`. Follow its `Location` header with GET until the order reaches `CONFIRMED`, `CANCELLED`, or `NEEDS_ATTENTION`.
- Repeat the POST with the same key and fields to get the same order and its current status. Changing any field with that key returns `409`.
- Use the returned order UUID with `GET /reservations/{orderId}` on Inventory and `GET /payments/{orderId}` on Payments. The timeout scenario should finish with `COMMITTED` inventory and one `AUTHORIZED` payment attempt.
- Submit a second order for the same product with a fresh key. With one unit in stock across the two orders, at most one can confirm. The other cancels with `INVENTORY_UNAVAILABLE`.
- To check a decline, seed a new product and submit an order with `DECLINE`. It cancels with `PAYMENT_DECLINED`, and Inventory returns the unit.

## Recovery

The order row stores the current work step and the next time the worker can claim it. Claims expire after ten seconds. An interrupted worker can resume from the stored step, and a stale worker's result cannot overwrite a newer claim. Network errors and retryable upstream responses reschedule the current step. Retries use the same order UUID for Inventory and Payments.

A payment decline releases stock. An indeterminate authorization retains the reservation while the worker retries. After approval, checkout retries an indeterminate inventory commit. The worker voids an authorization when Inventory reports a terminal reservation state that prevents commit. Conflicting downstream data and definitive errors that do not establish a safe action leave the order in `NEEDS_ATTENTION` for inspection. Reservation expiration and an operator recovery API are still open.

## Run integration tests

Use separate disposable MySQL schemas for Orders, Inventory, and Payments. Start with an empty Orders schema. Start Inventory and Payments against their test schemas on dedicated loopback ports before running `& $ordersMaven test` in place of the Orders startup command. Set these variables in the Orders test terminal.

| Variable | Value |
| --- | --- |
| `ORDERS_TEST_DB_URL` | Orders test JDBC URL |
| `INVENTORY_TEST_DB_URL` | JDBC URL for the running Inventory instance's test schema |
| `PAYMENTS_TEST_DB_URL` | JDBC URL for the running Payments instance's test schema |
| `ORDERS_TEST_INVENTORY_URL` | Base HTTP URL of the running Inventory test instance |
| `ORDERS_TEST_PAYMENTS_URL` | Base HTTP URL of the running Payments test instance |

Provide each service's `*_DB_USER` and `*_DB_PASSWORD` in the test process environment. The test accounts need DELETE for fixture cleanup. The suite is skipped when any of the five URLs is absent.
