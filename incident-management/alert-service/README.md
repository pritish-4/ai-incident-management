# Alert Service

The Alert Service accepts Alertmanager v4 webhooks on `http://127.0.0.1:8084/webhooks/alertmanager` and provides an alert inbox at `GET /alerts`. It is intended for trusted local use on loopback. Configure the [Incident Console realm](../incident-console/README.md) and send a Keycloak bearer access token with an incident operator or commander role for all `/alerts` requests, including the Postman walkthrough. The loopback webhook continues to accept direct Alertmanager deliveries.

## Start the service

Create a dedicated `incident_alerts` schema in MySQL Workbench. The application account needs CREATE, REFERENCES, SELECT, INSERT, and UPDATE in that schema. The service creates its tables at startup. For an existing schema, start a single instance with ALTER permission on first startup to add the delivery marker. Existing episodes appear as NEW in triage until acknowledged.

From the repository root, run in PowerShell. If Maven is unavailable on PATH, set `$alertsMaven` to the full path to IntelliJ's bundled `mvn.cmd`.

```powershell
cd incident-management/alert-service

$alertsMaven = 'mvn'
$env:ALERTS_DB_USER = Read-Host 'MySQL application username'
$env:ALERTS_DB_PASSWORD = [System.Net.NetworkCredential]::new(
    '', (Read-Host 'MySQL application password' -AsSecureString)
).Password

try {
    & $alertsMaven spring-boot:run
} finally {
    Remove-Item Env:ALERTS_DB_USER, Env:ALERTS_DB_PASSWORD -ErrorAction SilentlyContinue
}
```

Set `ALERTS_DB_URL` if your database differs from `jdbc:mysql://127.0.0.1:3306/incident_alerts`. Start the local monitoring stack with its [checked-in configuration](../monitoring/README.md) after the Alert Service starts.

## Verify delivery

1. Follow the monitoring walkthrough to stall a checkout by temporarily stopping Payments. The stalled alert should appear in Alertmanager.
2. In Postman, send `GET http://127.0.0.1:8084/alerts?status=FIRING`. Look for `OrdersCheckoutStalled`.
3. Restart Payments and poll the Alerts API with `GET http://127.0.0.1:8084/alerts?status=RESOLVED`. The same fingerprint and start time should now have a resolution time.

The inbox returns the most recently received alert episodes first. The optional `status` is `FIRING` or `RESOLVED`, and `limit` accepts 1 through 100 and defaults to 50.

Each episode is identified by the Alertmanager fingerprint and the exact start instant. Repeated deliveries update the same episode. Resolution is terminal for an episode, so a delayed firing notification leaves it resolved. A different start instant opens a new episode. The service stores the name, service, and severity labels along with lifecycle timestamps.

The webhook accepts up to 100 alerts and 256 KiB per batch. An invalid notification rejects the entire batch. If MySQL cannot persist a batch, the service returns HTTP 503 so the sender can retry.

## Acknowledge and dismiss an alert

Copy the fingerprint and UTC startsAt timestamp of an episode from the inbox. In Postman, set startsAt in the Params tab. Use these requests with an empty body.

| Method and path | Query parameters | Result |
| --- | --- | --- |
| GET /alerts/{fingerprint} | startsAt | Returns the exact episode and its triage details. |
| PUT /alerts/{fingerprint}/acknowledgement | startsAt | Acknowledges an episode and records the time of the first acknowledgement. |
| PUT /alerts/{fingerprint}/dismissal | startsAt and reason | Dismisses an acknowledged episode and records its reason and time. |

Use DUPLICATE, EXPECTED, or NO_ACTION_NEEDED for reason. A repeated action returns the stored result. Dismissing before acknowledgement or trying to change a saved dismissal reason returns 409. An unknown episode returns 404.

The inbox accepts triageStatus=NEW, triageStatus=ACKNOWLEDGED, or triageStatus=DISMISSED alongside the source status filter. Alertmanager resolution and operator triage each retain their own status and timestamps. Use the Incident Console to declare an incident from an acknowledged episode or link it to an open incident.

## Notification events

The first firing delivery for a new episode writes one row to `alert_notification_outbox` in the same transaction as the episode. Existing episodes, resolved-first deliveries, and webhook retries do not enqueue an event. Each row carries the source event ID, fingerprint, start time, and enqueue time. Follow the [Kafka publisher setup](../monitoring/notification-publishing.md) to enable delivery.

## Run integration tests

Create a disposable `incident_alerts_test` schema and grant DELETE to the test account for fixture cleanup. Set `ALERTS_TEST_DB_URL`, set `INCIDENT_TEST_ACCESS_TOKEN` to a fresh access token from the configured realm with an incident role, and use the credential prompts above with `& $alertsMaven test` in place of startup. Enter the token through a secure input prompt and clear the environment variable after the run. Maven skips the MySQL suite when either the URL or token is absent.
