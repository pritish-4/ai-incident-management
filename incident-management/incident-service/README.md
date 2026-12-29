# Incident Service

The Incident Service runs on `http://127.0.0.1:8085`. It stores incidents, alert links, and a timeline in MySQL. It also records team assignment and customer impact on the incident timeline. Start the [Alert Service](../alert-service/README.md) to convert acknowledged alerts into incidents or link them to open incidents. Incidents can also be declared manually. Use the [Incident Console realm](../incident-console/README.md) and send a Keycloak bearer access token with an incident role for every API call, including the Postman walkthrough. The commander role is required to save a recommendation decision.

## Start the service

Create the `incident_management` schema in MySQL. The application account needs CREATE, REFERENCES, SELECT, INSERT, and UPDATE. Use the same credential-prompt pattern as the Alert Service README with `INCIDENTS_DB_USER` and `INCIDENTS_DB_PASSWORD`, then run `mvn spring-boot:run` from this module. The default database address is `jdbc:mysql://127.0.0.1:3306/incident_management`. Set `INCIDENTS_DB_URL` or `ALERTS_BASE_URL` if your local addresses differ. For an existing Incident schema, start one Incident Service instance with ALTER permission for the first startup so it can upgrade the timeline and any missing assignment and impact fields.

## Verify in Postman

1. Acknowledge an episode in the Alert Service and copy its fingerprint and UTC `startsAt` timestamp.
2. Send `POST /incidents` with a fresh UUID in the `Idempotency-Key` header and a raw JSON body. Replace the alert reference below with your copied values. For a manual incident, omit the `alert` field.

```json
{
  "title": "Checkout orders delayed",
  "severity": "HIGH",
  "alert": {
    "fingerprint": "c701f9d44a9b5ea1",
    "startsAt": "2026-12-16T09:00:00Z"
  }
}
```

3. Expect HTTP 201 and an `OPEN` incident. Follow the `Location` header with GET. Resend the original POST with the same key and body to verify that it returns the same incident ID.
4. Acknowledge a second episode and send `PUT /incidents/{incidentId}/alerts/{fingerprint}`. Enter `startsAt` as a query parameter in Postman and leave the request body empty. `GET /incidents/{incidentId}/alerts` lists the links.
5. Send `PUT /incidents/{incidentId}/resolution` with an empty body. Expect HTTP 200 and `RESOLVED`. Send `GET /incidents/{incidentId}/timeline` to see `CREATED`, two `ALERT_LINKED` events, and `RESOLVED`.

Severity accepts `LOW`, `MEDIUM`, `HIGH`, or `CRITICAL`. Acknowledgement is checked with the Alert Service for each new link. An episode can belong to one incident. A later source status or triage change leaves the incident association as recorded. Repeating a successful link or resolution returns the existing result. Changing the incident creation payload for the same key or attempting to move an episode to another incident returns HTTP 409. If the Alert Service is unavailable, operations that need a new eligibility check return HTTP 503. Established idempotent replays are served from the Incident database.

`GET /incidents`, `GET /incidents/{incidentId}/alerts`, and `GET /incidents/{incidentId}/timeline` accept `limit` from 1 to 100, with 50 as the default. For links, use `offset` to page. For a timeline, use the last returned `eventId` as the next `after` value.

## Assign a team and record impact

Use the ID of an open incident from the walkthrough. Send `PUT /incidents/{incidentId}/assignment` with this JSON.

```json
{"team": "checkout"}
```

The team slug can have up to 64 lowercase letters, digits, and single hyphens between groups. To record customer impact, send `PUT /incidents/{incidentId}/impact` with a nonblank summary of up to 500 characters.

```json
{"summary": "Some customers could not submit checkout orders."}
```

Both requests return the updated incident with HTTP 200. `GET /incidents/{incidentId}/timeline` shows `TEAM_ASSIGNED` and `IMPACT_UPDATED` with the values recorded at the time of each change. Repeating a PUT with the current value returns the incident. New changes to a resolved incident return HTTP 409.

## Track response tasks and mitigations

Use a client-generated UUID for each item. Send `PUT /incidents/{incidentId}/response-items/{itemId}` with either `TASK` or `MITIGATION` as the kind and a nonblank summary of up to 500 characters.

```json
{"kind": "MITIGATION", "summary": "Restore Payments and confirm queued orders recover."}
```

The item starts in `OPEN`. Repeat the same PUT to get the current item without adding a timeline event. Reusing the UUID for the same incident with different details returns HTTP 409.

Send `PUT /incidents/{incidentId}/response-items/{itemId}/status` with `{"status":"IN_PROGRESS"}` or `{"status":"COMPLETED"}`. An open item can move directly to completed. Mark a mitigation completed once its result has been verified. Repeating the current status returns the stored item. Moving backward or changing an item on a resolved incident returns HTTP 409. Operators can still resolve an incident with unfinished items.

List items with `GET /incidents/{incidentId}/response-items` using optional `offset` and `limit`, or append the item UUID to look up one item. The timeline records `RESPONSE_ITEM_ADDED` and `RESPONSE_ITEM_STATUS_CHANGED` with a snapshot of the item at the time of the event.

## Review commander recommendations

Send a bodyless `PUT /incidents/{incidentId}/commander-recommendation` to evaluate an open incident. These are the initial rules for the local demo.

| Severity | When the service recommends involving a commander |
| --- | --- |
| `CRITICAL` | Immediately on evaluation |
| `HIGH` | A customer-impact summary is recorded, the incident has been open for at least 15 minutes, or at least two alert episodes are linked |
| `LOW` or `MEDIUM` | No recommendation |

A qualifying evaluation returns HTTP 200 and saves the reason and evidence. An ineligible evaluation returns HTTP 204 and can be retried as the incident develops. Once saved, the recommendation can be read with GET at the same path and repeated evaluations return the saved evidence. GET returns HTTP 404 before a recommendation exists.

To record a decision, send `PUT /incidents/{incidentId}/commander-recommendation/decision` with either `{"decision":"APPROVED"}` or `{"decision":"DISMISSED"}`. A recommendation accepts one decision while the incident is open. An identical retry returns the saved decision, and a conflicting decision returns HTTP 409. The timeline records the recommendation and decision. Approval records the operator's decision to involve a commander. Person selection and notification belong to later work.

Approving a recommendation also writes one row to `incident_notification_outbox` in the same transaction as the decision and its timeline event. The row carries the source event ID, incident ID, and enqueue time for the [Kafka publisher](../monitoring/notification-publishing.md).

## Investigate a checkout incident

The console's **Investigate incident** button calls `POST /incidents/{incidentId}/investigation`. Either incident role can request a report. The report includes a hypothesis, one suggested operator check, references to the evidence supporting the hypothesis, and limitations. The request does not write incident state or trigger the proposed check.

For the Windows demo, the investigation can use the native Codex CLI or a local Ollama model. A configured Codex executable takes precedence. The existing incident workflow can run with investigation disabled.

### Use Codex with your ChatGPT sign-in

Install the [Codex CLI](https://learn.chatgpt.com/docs/cli) and use its native `codex.exe`. Set the two investigation variables in the PowerShell session that will start the Incident Service. This example uses the Windows x64 npm installation under `IncidentLabCodex`. Adjust the executable path for a different install location.

```powershell
$env:INVESTIGATION_CODEX_EXECUTABLE = Join-Path $env:LOCALAPPDATA 'IncidentLabCodex\cli\node_modules\@openai\codex-win32-x64\vendor\x86_64-pc-windows-msvc\bin\codex.exe'
$env:INVESTIGATION_CODEX_HOME = Join-Path $env:LOCALAPPDATA 'IncidentLabCodex\home'
New-Item -ItemType Directory -Force -Path $env:INVESTIGATION_CODEX_HOME | Out-Null
$env:CODEX_HOME = $env:INVESTIGATION_CODEX_HOME
& $env:INVESTIGATION_CODEX_EXECUTABLE login status
if ($LASTEXITCODE -ne 0) { & $env:INVESTIGATION_CODEX_EXECUTABLE login }
```

Run `login status` again to confirm sign-in. If you start the service through IntelliJ, set the two `INVESTIGATION_CODEX_*` variables in its run configuration and run it as the same Windows user who signed in. Keep the dedicated Codex home outside the repository and use it only for authentication. The service rejects global instructions in that profile. Codex sends the limited investigation evidence to the hosted service associated with that sign-in. Use this mode for demo data or evidence approved for that service. [Codex CLI authentication](https://learn.chatgpt.com/docs/auth?surface=cli)

The Incident Service invokes Codex in a temporary working directory with a read-only sandbox and a 60-second deadline. It disables shell commands, web search, and local hooks. Managed workspace policy still applies. It passes the evidence through standard input and accepts only a structured selection. Failed sign-in, timeouts, and unusable responses return HTTP 503. Check the dedicated profile with `login status` if the console cannot generate a report. Keep this sign-in setup on the local demo. A shared deployment needs request limits for the model account. [Codex hooks and managed policy](https://learn.chatgpt.com/docs/hooks#managed-hooks-from-requirementstoml)

### Use a local Ollama model

Run Ollama on loopback with an installed local chat model and cloud features disabled (`OLLAMA_NO_CLOUD=1`). Set `INVESTIGATION_MODEL` to the installed model name. Ollama uses port `11434` by default. Set `INVESTIGATION_OLLAMA_PORT` to override it.

### Evidence and demo verification

Prometheus uses loopback port `9090` by default for either model backend. Set `INVESTIGATION_PROMETHEUS_PORT` to override it.

The service checks up to 25 timeline events and five linked alert episodes. The model receives event types, recognized checkout alert states, allowlisted Orders metric observations, and candidate hypotheses. Incident text, alert annotations, alert fingerprints, and tokens stay out of the prompt. The service keeps evidence IDs and proposed actions out of the Codex request. It validates the model's choice against the evidence and returns server-defined wording. Prometheus observations cover checkouts on one Orders scrape target. They are evaluated at request time for an open incident or at resolution time for a resolved incident.

For a live acceptance check, start the local checkout and [monitoring stack](../monitoring/README.md). Stop the demo Payments Service and submit a checkout. While checkout is still pending, declare an incident from the acknowledged `OrdersCheckoutStalled` alert and select **Investigate incident**. Check that the report cites the stall and describes the checkout symptom. If it cites the pending-age metric, verify the value in Prometheus. The report should leave the root cause unverified and suggest a check such as inspecting the checkout step and verifying Payments reachability at authorization. Restore Payments and verify order completion through the demo workflow.

## Run integration tests

Use disposable MySQL schemas for Incident and Alert. Start the Alert Service against its test schema. In the Incident test terminal, set `INCIDENTS_TEST_DB_URL` and `INCIDENTS_TEST_ALERTS_URL`, then provide `INCIDENTS_DB_USER` and `INCIDENTS_DB_PASSWORD`. Set `INCIDENT_TEST_ACCESS_TOKEN` to a fresh commander access token from the realm used by both services and run `mvn test`. Enter the token through a secure input prompt and clear the environment variable after the run. The suite creates fixture incidents and alert episodes in the test schemas. Maven skips the MySQL suite when a test URL or token is absent.
