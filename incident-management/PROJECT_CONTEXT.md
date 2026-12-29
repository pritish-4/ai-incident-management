# Incident Management System and Checkout Demo

## Project goal

Build a production-oriented incident management platform as a backend portfolio project, with a possible internal pitch later. First deliver the incident workflow end to end with deterministic rules. Then add an agent that helps investigate incidents using evidence from multiple services. A separate checkout application supplies realistic traffic, concurrency, and failures for the incident platform to monitor.

The first release runs locally on Windows with IntelliJ IDEA Community Edition and no Docker access. Use Java 21, Spring Boot, Maven, MySQL, and independently running services. Use React for the incident UI and Kafka where asynchronous delivery is useful. Keycloak is already running locally. Prometheus and Alertmanager both passed their Windows executable version checks. The local monitoring configuration now scrapes Orders and routes slow-checkout alerts to Alertmanager. Alertmanager forwards notifications to the loopback Alert Service.

## Target architecture

```mermaid
flowchart LR
    Client[Checkout client] --> Orders[Orders Service]
    Orders --> Inventory[Inventory Service]
    Orders --> Payments[Simulated Payments Service]
    Orders -. metrics .-> Prometheus
    Inventory -. metrics .-> Prometheus
    Payments -. metrics .-> Prometheus
    Prometheus --> Alertmanager
    Alertmanager -->|Webhook| Alerts[Alert Service]
    UI[React incident UI] --> Alerts
    UI --> Incidents[Incident Service]
    UI -->|Login| Keycloak
    Alerts <-->|Alert to incident linkage| Incidents
    Alerts -->|Alert events| Kafka
    Incidents -->|Incident events| Kafka
    Kafka --> Notifications[Notification Service]
    Notifications --> Inbox[Local email inbox]
```

| Component | Responsibility |
|---|---|
| Orders | Own orders, checkout request idempotency, order states, and coordination across Inventory and Payments. |
| Inventory | Own stock per product and reservations. Use MySQL transactions to prevent overselling. |
| Payments | Simulate authorization, decline, and timeout. Persist outcomes and support idempotent retries and authorization voids. Use fictional payment data. |
| Alert Service | Receive Alertmanager webhooks, deduplicate notifications, and manage alert acknowledgement and linkage to incidents. |
| Incident Service | Own incident lifecycle, severity, impact, assigned team, commander escalation, tasks, and the audit timeline. |
| Notification Service | Consume events and deliver simulated email. Track attempts and retry failures independently of interactive requests. |
| React and Keycloak | Provide engineer and commander views of the same incident and timeline. Use real login. Enforce permissions in the backend APIs. |

Each service owns its data. HTTP serves interactive operations and checkout service calls. Kafka serves work such as notification delivery that can happen after the original operation completes. A transactional outbox is a candidate for events that must survive the database-to-broker failure gap. On-call schedules, collaboration across teams on an incident, and real email delivery are later extensions. Mailpit is a proposed local inbox.

## Checkout workflow

1. The client submits a checkout with an idempotency key. Orders persists a pending order and the work needed to resume processing, then returns HTTP 202 with an order ID and a status URL.
2. The client polls the status URL while a background worker in Orders reserves inventory, requests payment authorization, and commits stock before marking the order confirmed.
3. If payment is declined, Orders releases the reservation and cancels the order. A timeout leaves the payment outcome unknown. Orders checks the original attempt or retries using the same key. If stock cannot be committed after authorization, Orders voids the authorization.
4. Demonstrate two customers competing for the last unit and a payment authorization that succeeds before the caller times out. Verify stock and payment outcomes after a retry.

Orders persists each checkout step and schedules retries in MySQL. Workers reclaim interrupted work and use the same order UUID for downstream retries. Reservation expiration and operator recovery remain open.

## Incident workflow

1. Prometheus detects checkout symptoms such as elevated error rate, latency, or dependency failures. Alertmanager groups notifications and sends them to the Alert Service.
2. Notify the engineer first. The engineer acknowledges and triages the alert, then dismisses it, links it to an existing incident, or explicitly declares a new incident. Support manual declaration for issues reported outside monitoring.
3. Assign the incident to one team. The system recommends a commander based on a combination of severity, customer impact, duration, and related alerts. It shows the reason and records the engineer's approval or dismissal. The local workflow saves the evidence when an operator evaluates an eligible incident and records the decision when the operator responds. Commander selection and routing without an on-call schedule are open design decisions.
4. For a serious incident, the commander coordinates the response, assigns tasks and tracks impact. Engineers investigate, record evidence, apply mitigations, and verify recovery. The shared timeline records the decisions and actions.
5. Resolve the incident after recovery has been verified. Keep email delivery asynchronous, using a simulated inbox for the local demo.

## Agent after the core product

The read-only investigation workflow is available from the Incident Console and `POST /incidents/{incidentId}/investigation` with a configured Codex CLI or Ollama backend. It reads a bounded incident timeline, linked alerts, and Orders metrics from Prometheus. The model selects from hypotheses supported by the available evidence. The report cites the evidence, states limitations, and suggests an operator check. The service performs no operational actions. Logs, deployments, and runbooks are future evidence sources. The [Incident Service README](incident-service/README.md#investigate-a-checkout-incident) describes sign-in, setup, and the simulated Payments outage acceptance scenario.

## Implementation status

- [Inventory Service](inventory-service/README.md) is the first implemented component. It binds to loopback and supports reserve, lookup, commit, and release under `/reservations/{orderId}`. The order ID is the request key. Replaying the same product and quantity returns the current state. Commit and release are idempotent and mutually exclusive.
- Verified with a disposable MySQL 8.0.41 instance. Four HTTP integration tests covered contention for the last unit, lookup, idempotent commit and release, and a race between commit and release. Fresh schema initialization and upgrade of an existing schema passed. Maven compiled the project. The tests ran directly in JUnit because the offline Maven cache lacked Surefire dependencies.
- The independent review verified a fix for credential handling in the setup documentation. Before shared deployment, add service authentication and verify a patched Connector/J release compatible with the target MySQL version. The current version falls under CVE-2026-60586.
- [Simulated Payments Service](payments-service/README.md) binds to loopback on port 8082 and persists an outcome per attempt UUID in MySQL. It supports authorization, lookup, and void. The timeout scenario commits approval before delaying the first response. A lookup or identical retry returns the current state.
- Maven passed all four Payments and all four Inventory HTTP integration tests against disposable MySQL 8.0.41 schemas. The Payments security review verified the fix that keeps rejected client input out of default logs and error responses.
- [Orders Service](orders-service/README.md) coordinates the local checkout on port 8083. It accepts idempotent submissions, exposes status, and drives reservation, payment authorization, inventory commit, and compensation through a durable worker.
- Seven Orders integration tests passed with live Inventory and Payments on disposable MySQL 8.0.41 schemas. A scheduled checkout smoke test recovered from a payment timeout and confirmed one authorization and one stock deduction.
- [Local monitoring](monitoring/README.md) exposes Orders checkout duration, retries, pending count, and oldest pending age. Prometheus forwards stalled-checkout and unavailable-telemetry alerts to the local Alertmanager. A disposable checkout fired the stalled alert while Payments was offline, then confirmed and cleared the alert after Payments restarted.
- [Alert Service](alert-service/README.md) stores firing and resolved Alertmanager notifications in MySQL, deduplicates retries by fingerprint and start time, and exposes an alert inbox.
- Four Alert Service integration tests passed against disposable MySQL 8.0.41. Live Alertmanager firing and resolved deliveries updated the same stored episode.
- Alert triage records acknowledgement and dismissal per episode. Operators can filter the inbox by triage status. Webhook updates and recurring episodes preserve independent source and triage lifecycles.
- Six Alert Service integration tests passed, including competing dismissals and triage preservation across webhook resolution. Startup preserved alerts created under the original schema.
- [Incident Service](incident-service/README.md) supports manual declaration and creation from an acknowledged alert. It owns single-incident alert links, OPEN and RESOLVED states, and the timeline. Each write and its timeline event persist in one MySQL transaction.
- Five Incident Service integration tests and six Alert Service regression tests passed against disposable MySQL 8.0.41. End-to-end coverage includes creation from an acknowledged alert, linking a second episode, resolution, timeline pagination, and rollback when an episode is already linked.
- Open incidents support a single owning team slug and a customer-impact summary. Changes and their timeline entries are committed together.
- Six Alert Service and six Incident Service tests passed on MySQL 8.0.41. An alert-based incident recorded assignment and impact in order, concurrent retries produced one assignment event, and an upgrade preserved existing incident history.
- Open incidents support response tasks and mitigation records. Item creation and status changes record snapshots in the incident timeline in the same transaction.
- Commander recommendations now use explicit severity, impact, age, and linked-alert rules. The Incident Service saves the evaluation evidence and reason, then records one approval or dismissal on the timeline. Commander identity and notification routing remain open.
- The Alert and Incident services store notification events in transactional outboxes. The first firing delivery for a new alert episode queues an engineer notification event. Approval of a commander recommendation queues a commander notification event. Optional publishers send pending events to Kafka with stable, source-qualified IDs and mark them published after broker acknowledgement. The [Notification Service](notification-service/README.md) consumes those events, deduplicates by event ID in MySQL, and routes simulated email to configured engineer or commander addresses through Mailpit. Delivery attempts and retries are tracked independently of Kafka intake. Dynamic recipient routing remains open.

- The [Incident Console](incident-console/README.md) brings alert triage, incident declaration and linking, commander recommendations, resolution, and timeline review into the local browser workflow. The Alert and Incident APIs validate Keycloak access tokens for operator routes. Both incident roles can manage alerts and incidents, and the commander role can decide recommendations. Alertmanager still delivers directly to the loopback webhook.
- Chrome verified Keycloak login and logout, alert acknowledgement, incident declaration and linking, commander approval, and the resolution timeline. An operator's direct decision request returned HTTP 403. Nine Alert Service tests and twelve Incident Service tests passed against disposable MySQL schemas with Keycloak access tokens.

## Handoff and upkeep

Treat the source code and tests as authoritative for current behavior. When a change affects service boundaries, contracts, incident workflows, the stack, verified milestones, or open decisions, update this brief in the same task. Follow the workspace-root `AGENTS.md` for implementation, testing, separate security review, and follow-up on findings.
