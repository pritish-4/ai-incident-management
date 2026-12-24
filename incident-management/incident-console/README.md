# Incident Console

The local React console connects to Alert Service on port 8084 and Incident Service on port 8085. It uses Keycloak Authorization Code with PKCE and sends access tokens only to the same-origin API proxy. The Spring APIs independently validate the token issuer and the `incident-api` audience.

| Realm role | Actions |
| --- | --- |
| `incident-operator` | Read alerts and incidents, acknowledge and dismiss alerts, declare and link incidents, resolve incidents, and evaluate commander recommendations. |
| `incident-commander` | All operator actions plus approval or dismissal of commander recommendations. |

Both roles apply across the local demo's incidents. Team assignment is incident data. The console and both APIs are intended for the loopback development setup.

## Configure Keycloak and start the console

1. In the local Keycloak Admin Console, create a realm by importing [incident-lab-realm.json](keycloak/incident-lab-realm.json). The import adds a public client, an API audience mapper, a realm role mapper, and exact loopback redirect URLs. Create your own test users and assign one of the realm roles to each. Give them passwords using the Admin Console.
2. Start the [Alert Service](../alert-service/README.md) and [Incident Service](../incident-service/README.md) with their MySQL schemas. They expect the issuer `http://127.0.0.1:8080/realms/incident-lab` by default. If your Keycloak URL differs, set `INCIDENT_OIDC_ISSUER` in both service terminals to the exact issuer used in the access token. Set `VITE_KEYCLOAK_URL` and, if needed, `VITE_KEYCLOAK_REALM` in the console terminal to match. Configure `ALERTS_BASE_URL` only for a trusted Alert Service, which receives the caller's access token for eligibility checks. The Incident Service requires HTTPS for non-loopback destinations.
3. From this directory run `npm ci`, then `npm run dev`. Open `http://127.0.0.1:5173/`. Use that exact origin for login and logout. To verify a production bundle locally run `npm run build` and `npm run preview` with the development server stopped.

The Vite proxy exposes only the alert and incident API paths. Alertmanager continues to send its webhook directly to the loopback Alert Service. The two APIs require a bearer token for operator routes, including direct Postman calls.

Use HTTPS for a Keycloak server outside loopback.

## Try the operator workflow

1. Generate an alert using the [monitoring walkthrough](../monitoring/README.md) and select it in the inbox. Acknowledge it.
2. Declare a critical incident from that episode. Acknowledge another episode and link it to the open incident.
3. Evaluate the commander recommendation. As a commander, approve or dismiss it. The Incident Service records the decision in the timeline. With Kafka and the Notification Service enabled, approval also queues the existing commander email.
4. Verify recovery, resolve the incident, and check the timeline. Sign in as an operator to confirm the decision controls are unavailable. A direct decision request with an operator token should return HTTP 403.

The inbox and incident list show up to 100 recent records per query. The timeline can load additional pages.
