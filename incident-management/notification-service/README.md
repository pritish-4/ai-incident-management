# Notification Service

This Java 21 Spring Boot worker consumes `incident-notifications.v1` and sends simulated email to the local Mailpit HTTP API. It owns a MySQL schema and exposes no HTTP API. For Kafka setup and publisher options, see the [publisher guide](../monitoring/notification-publishing.md).

## Run locally

1. Create an `incident_notifications` MySQL schema. The application account needs CREATE, REFERENCES, SELECT, INSERT, and UPDATE on that schema.
2. Start Mailpit bound to loopback with relay and forwarding disabled. For a Windows executable, set `MP_UI_BIND_ADDR=127.0.0.1:8025` and `MP_SMTP_BIND_ADDR=127.0.0.1:1025` before starting it. The worker uses `http://127.0.0.1:8025/api/v1/send` without authentication for this local demo.
3. Start Kafka and enable the publishers in the Alert and Incident services. In a separate PowerShell terminal, run the worker from this module.

```powershell
$env:NOTIFICATIONS_DB_USER = Read-Host 'MySQL application username'
$env:NOTIFICATIONS_DB_PASSWORD = [System.Net.NetworkCredential]::new(
    '', (Read-Host 'MySQL application password' -AsSecureString)
).Password
try {
    mvn spring-boot:run
} finally {
    Remove-Item Env:NOTIFICATIONS_DB_USER, Env:NOTIFICATIONS_DB_PASSWORD -ErrorAction SilentlyContinue
}
```

| Variable | Default |
| --- | --- |
| `NOTIFICATIONS_DB_URL` | `jdbc:mysql://127.0.0.1:3306/incident_notifications` |
| `KAFKA_BOOTSTRAP_SERVERS` | `127.0.0.1:9092` |
| `NOTIFICATIONS_TOPIC` | `incident-notifications.v1` |
| `NOTIFICATIONS_CONSUMER_GROUP` | `incident-notifications-service.v1` |
| `MAILPIT_HTTP_PORT` | `8025` |
| `NOTIFICATIONS_ENGINEER_EMAIL` | `engineer@example.test` |
| `NOTIFICATIONS_COMMANDER_EMAIL` | `commander@example.test` |

## Verify delivery

Create a new firing alert and approve a commander recommendation. The Mailpit inbox shows one message for each event, addressed to the configured engineer and commander respectively. Both recipient settings accept fictional `.test` addresses. Kafka content cannot choose a recipient or supply email text.

A valid event is committed to MySQL before its Kafka offset is acknowledged. Replayed events use the existing row and recipient. Invalid records are skipped with a partition and offset logged. Use a trusted local topic with only the Alert and Incident publishers writing to it. Keep the topic, group, and service database paired when resetting the demo to avoid skipping or replaying unrelated events.

Check `notification` for the delivery state and `notification_attempt` for the history. An unsuccessful send retries after 30 seconds. If the worker stops during an attempt, the next worker reclaims it once the 30-second lease expires and records the old outcome as `UNKNOWN`. Mailpit may already have accepted a request whose response was lost. Retrying that request can produce a duplicate email with the same event ID.

## Run the integration test

Create a fresh disposable schema, set `NOTIFICATIONS_TEST_DB_URL` to its JDBC URL and provide the database credentials above. Run `mvn test`. The test starts embedded Kafka and a loopback HTTP server that simulates the Mailpit send endpoint. Maven skips the integration test when the test URL is absent.
