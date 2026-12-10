# Inventory Service

The first checkout milestone reserves stock by product. Open the Maven project in IntelliJ and use Java 21. It runs as a standalone Spring Boot process and binds to `127.0.0.1:8081` for local development.

## Set up MySQL

Create a dedicated local schema named `checkout_inventory` and a test schema named `checkout_inventory_test`. Give your local application account permission to create tables and read and write rows in those schemas. Spring creates both tables on startup in whichever schema the instance uses.

Open a local PowerShell terminal in the service directory. Prompt for the database credentials and make them available only to the running process. Keep the password out of IDE run configurations and project files.

```powershell
$env:INVENTORY_DB_USER = Read-Host 'MySQL application username'
$env:INVENTORY_DB_PASSWORD = [System.Net.NetworkCredential]::new(
    '', (Read-Host 'MySQL application password' -AsSecureString)
).Password
try {
    mvn spring-boot:run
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

The order UUID is the idempotency key. A successful reservation returns HTTP 200. An unavailable product or insufficient stock returns HTTP 409 with a recorded `REJECTED` result. Retrying the same order ID and body replays its result. Changing the product or quantity for an existing ID returns HTTP 409.

## Run the concurrency test

Set `INVENTORY_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/checkout_inventory_test` before running the PowerShell block above. Replace `mvn spring-boot:run` with `mvn test` for that run. The test uses real MySQL and starts Spring Boot on a random port. It creates its own data and checks two requests for the last unit, replay of the winner, rejection of a changed request, and the final stock count. Maven skips this test when the test database URL is absent.

The API currently supports reservation only. It is intended for loopback development while the Orders integration, reservation commit and release, and service authentication are still being designed.
