# Incident Service

The Incident Service runs on `http://127.0.0.1:8085`. It stores incidents, alert links, and a timeline in MySQL. It also records team assignment and customer impact on the incident timeline. Start the [Alert Service](../alert-service/README.md) to convert acknowledged alerts into incidents or link them to open incidents. Incidents can also be declared manually. Both services are intended for trusted loopback use.

## Start the service

Create the `incident_management` schema in MySQL. The application account needs CREATE, REFERENCES, SELECT, INSERT, and UPDATE. Use the same credential-prompt pattern as the Alert Service README with `INCIDENTS_DB_USER` and `INCIDENTS_DB_PASSWORD`, then run `mvn spring-boot:run` from this module. The default database address is `jdbc:mysql://127.0.0.1:3306/incident_management`. Set `INCIDENTS_DB_URL` or `ALERTS_BASE_URL` if your local addresses differ. For an existing Incident schema, start one Incident Service instance with ALTER permission for the first startup so it can add the assignment and impact fields.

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

`GET /incidents`, `GET /incidents/{incidentId}/alerts`, and `GET /incidents/{incidentId}/timeline` accept `limit` from 1 to 100, with 50 as the default. For links, use `offset` to page. For a timeline, use the last returned `eventId` as the next `after` value. Shared deployment requires authenticated operator actions and incident access rules.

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

## Run integration tests

Use disposable MySQL schemas for Incident and Alert. Start the Alert Service against its test schema. In the Incident test terminal, set `INCIDENTS_TEST_DB_URL` and `INCIDENTS_TEST_ALERTS_URL`, then provide `INCIDENTS_DB_USER` and `INCIDENTS_DB_PASSWORD` and run `mvn test`. The suite creates fixture incidents and alert episodes in those test schemas. Maven skips it when either test URL is absent.
