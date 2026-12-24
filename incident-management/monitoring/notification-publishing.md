# Publish notification events to Kafka

Start a local Kafka broker and create the `incident-notifications.v1` topic before enabling either service. For a single-broker local demo, create the topic with one partition and replication factor one. With an unpacked Kafka distribution, run the following from its root in PowerShell after starting the broker.

```powershell
.\bin\windows\kafka-topics.bat --bootstrap-server 127.0.0.1:9092 --create --if-not-exists --topic incident-notifications.v1 --partitions 1 --replication-factor 1
```

In each terminal that starts Alert Service or Incident Service, set these variables alongside the service's existing database settings.

```powershell
$env:NOTIFICATIONS_PUBLISHER_ENABLED = 'true'
$env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
```

Set `NOTIFICATIONS_TOPIC` in both services if you use a different topic. For existing schemas, start one instance of each service with ALTER permission on its own schema for the first startup. Existing outbox rows start pending and are eligible for publishing. Publishing is disabled by default. Both services continue recording outbox events with publishing disabled or Kafka offline.

## Check delivery

Run the Kafka console consumer from the distribution root.

```powershell
.\bin\windows\kafka-console-consumer.bat --bootstrap-server 127.0.0.1:9092 --topic incident-notifications.v1 --from-beginning --property print.key=true
```

Create a new firing alert or approve a commander recommendation. The Kafka key matches the JSON `eventId`. Both event types include `eventType` and UTC `occurredAt`.

| Event type | Key example | Other fields |
| --- | --- | --- |
| `ALERT_FIRING` | `alert-service:42` | `fingerprint`, `startsAt` |
| `COMMANDER_RECOMMENDATION_APPROVED` | `incident-service:17` | `incidentId` |

Check the source outbox row for `published_at` after Kafka acknowledges the send. If delivery fails, the row stays unpublished and becomes eligible for another attempt after 30 seconds. The publisher looks for pending rows each poll, including rows committed out of ID order.

Delivery is at least once. A service can restart after Kafka accepts a record and before MySQL records the acknowledgement. Multiple publisher instances can also send the same row. Consumers should deduplicate on `eventId`. Keep a topic scoped to one environment and one set of source databases so independently generated IDs remain distinct. Use a new topic if you reset the local schemas and reuse their event IDs.
