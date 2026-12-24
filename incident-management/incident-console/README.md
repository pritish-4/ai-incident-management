# Incident API access

The Alert and Incident APIs accept Keycloak bearer access tokens. Both validate the configured issuer and the `incident-api` audience.

| Realm role | Actions |
| --- | --- |
| `incident-operator` | Triage alerts and manage incidents. |
| `incident-commander` | All operator actions plus approval or dismissal of commander recommendations. |

1. In the local Keycloak Admin Console, import [incident-lab-realm.json](keycloak/incident-lab-realm.json). Create your own test users and assign one of the realm roles to each.
2. Start the [Alert Service](../alert-service/README.md) and [Incident Service](../incident-service/README.md) with their MySQL schemas. By default the issuer is `http://127.0.0.1:8080/realms/incident-lab`. Set `INCIDENT_OIDC_ISSUER` in both service terminals if your issuer differs.
3. Include the access token as a bearer token for operator API requests. Alertmanager continues to deliver to the direct loopback webhook.

Use HTTPS for Keycloak outside loopback. Configure `ALERTS_BASE_URL` only for a trusted Alert Service. It receives the caller's access token for eligibility checks. The Incident Service requires HTTPS for non-loopback destinations.
