# Inventory Service

The first checkout milestone reserves stock by product. Open the Maven project in IntelliJ and use Java 21. It runs as a standalone Spring Boot process and binds to `127.0.0.1:8081` for local development.

## Set up MySQL

Create a dedicated local schema named `checkout_inventory` and a test schema named `checkout_inventory_test`. Spring creates both tables on startup. For an existing schema from the reservation milestone, it also extends the status column while preserving existing rows. The local account needs CREATE, SELECT, INSERT, and UPDATE for development. An existing table upgrade also needs ALTER. Grant DELETE to the test account for fixture cleanup.

Open PowerShell or IntelliJ's Terminal at the repository root. If Maven is unavailable on PATH, uncomment the second Maven assignment and adjust the bundled Maven path to match your installation. The snippet supplies the prompted credentials to the running process.

```powershell
cd incident-management/inventory-service

$inventoryMaven = 'mvn'
# $inventoryMaven = 'C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.3\plugins\maven-plugin\lib\maven3\bin\mvn.cmd'

$env:INVENTORY_DB_USER = Read-Host 'MySQL application username'
$env:INVENTORY_DB_PASSWORD = [System.Net.NetworkCredential]::new(
    '', (Read-Host 'MySQL application password' -AsSecureString)
).Password
try {
    & $inventoryMaven spring-boot:run
} finally {
    Remove-Item Env:INVENTORY_DB_USER, Env:INVENTORY_DB_PASSWORD -ErrorAction SilentlyContinue
}
```

Set `INVENTORY_DB_URL` in that terminal if your development server differs from `jdbc:mysql://127.0.0.1:3306/checkout_inventory`.

## Try a reservation

After startup, seed a product in the development schema.

```sql
INSERT INTO product_stock (product_id, available_quantity)
VALUES ('c672248b-0a3a-43d6-950a-90f359c47649', 1);
```

```powershell
Invoke-RestMethod -Method Put `
  -Uri 'http://127.0.0.1:8081/reservations/413ad61a-8d7d-4e42-a213-bf48bfab88cb' `
  -ContentType 'application/json' `
  -Body '{"productId":"c672248b-0a3a-43d6-950a-90f359c47649","quantity":1}'
```

The order UUID is the idempotency key. A successful reservation returns HTTP 200. An unavailable product or insufficient stock returns HTTP 409 with a recorded `REJECTED` result. Retrying the same order ID and body returns its current state. `RESERVED` and `COMMITTED` return HTTP 200, and `RELEASED` and `REJECTED` return HTTP 409. Changing the product or quantity for an existing ID returns HTTP 409.

## Check the lifecycle in Postman

Use `http://127.0.0.1:8081` and the order UUID from a successful reservation. The following requests have an empty body.

| Method and path | Expected result |
|---|---|
| `GET /reservations/{orderId}` | HTTP 200 with the current status, or 404 for an unknown order |
| `PUT /reservations/{orderId}/commit` | HTTP 200 with `COMMITTED`. Stock was already deducted when reserved. |
| `PUT /reservations/{orderId}/release` | HTTP 200 with `RELEASED`. Stock becomes available again. |

Repeat the same commit or release to verify the same result. Then try the opposite action and expect HTTP 409. Use a separate reservation to try the other success path. Commit and release return HTTP 404 for an unknown order.

## Run the Inventory integration tests

Set `INVENTORY_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/checkout_inventory_test` before running the PowerShell block above. Replace `& $inventoryMaven spring-boot:run` with `& $inventoryMaven test` for that run. The test uses real MySQL and starts Spring Boot on a random port. It creates its own data and checks stock contention, lookup, commit and release retries, and concurrent commit and release. Maven skips this test when the test database URL is absent.

The API is intended for trusted loopback development. Orders uses it to reserve, commit, and release stock.
