# Run and demo the Incident Management stack on Windows

This runbook uses PowerShell or IntelliJ IDEA's PowerShell terminal, Java 21, MySQL Workbench and native Windows executables. It follows the local setup used for the full demo. Docker and administrator access are unnecessary when the tools are already installed and you have permission to create the demo schemas. Use fictional data throughout.

For the presentation, run **Sections 1–5** before screen sharing, then present **Section 6**. Use **Section 7** to rehearse the 31 core endpoints. The investigation endpoint is exercised in Section 6 when a model backend is configured. The [project brief](PROJECT_CONTEXT.md) explains the architecture.

[Start the stack](#1-check-the-workspace-and-tools) · [Present the live demo](#6-present-the-live-demo) · [Rehearse the core endpoints](#7-rehearse-the-31-core-endpoints) · [Set up Postman](#use-postman-for-the-endpoint-rehearsal-and-selected-demo-steps) · [Run regression tests](#8-run-the-maven-regression-suites-before-demo-day) · [Troubleshoot and shut down](#9-troubleshoot-and-shut-down)

## 1. Check the workspace and tools

Open the project root in IntelliJ. In the Git branch menu, confirm you're on `main` and pull the latest changes if your workspace is clean. The root contains the `incident-management` folder. You can use IntelliJ's Git controls even if Git is unavailable on PATH.

Run this common setup block from the repository root in each new PowerShell tab that uses its variables. Change the tool paths if your installation moved.

```powershell
$repo = (Get-Location).Path
$project = Join-Path $repo 'incident-management'
$downloads = Join-Path $env:USERPROFILE 'Downloads'
$runtime = Join-Path $env:LOCALAPPDATA 'IncidentLabDemo'
New-Item -ItemType Directory -Path $runtime -Force | Out-Null

$env:JAVA_HOME = 'C:\Program Files\OpenLogic\jdk-21.0.3.9-hotspot'
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$mavenOnPath = Get-Command mvn.cmd -ErrorAction SilentlyContinue
$maven = if ($mavenOnPath) {
    $mavenOnPath.Source
} else {
    'C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.3\plugins\maven-plugin\lib\maven3\bin\mvn.cmd'
}

$mysqlPort = 3306
$topic = 'incident-notifications.demo.v1'
$consumerGroup = 'incident-notifications-demo.v1'
```

In the first tab, verify the tools.

```powershell
& $java -version
& $maven -version
node --version
npm.cmd --version
Test-NetConnection 127.0.0.1 -Port $mysqlPort -InformationLevel Quiet
```

- Maven should report Java 21. If IntelliJ's version changed, update the Maven path to the new bundled `mvn.cmd`. Use `npm.cmd` in PowerShell to avoid the `npm.ps1` execution-policy issue. The console requires Node 20.19+ on the Node 20 line or Node 22.12+. Node 22 worked in the local setup.
- MySQL should be listening and reachable using your existing Workbench connection. If you're unable to create schemas or users locally, use six schemas provisioned by your MySQL administrator.
- The known Downloads folders contain Keycloak 26.8.2, Prometheus 3.13.6, Alertmanager 0.35.1 and `kafka_2.13-3.9.0.tgz`. The test used Mailpit's Windows AMD64 executable. Section 3 shows how to use the copy from the completed test if it is still available. If a tool is missing, obtain the Windows distribution through your approved software channel before the demo. First Maven and npm builds may need access to their configured registries.

| Process | Loopback port | Where to check |
| --- | ---: | --- |
| MySQL | 3306 | MySQL Workbench |
| Keycloak | 8080 | `http://127.0.0.1:8080/admin/` |
| Inventory, Payments, Orders | 8081, 8082, 8083 | PowerShell or Postman |
| Alert, Incident | 8084, 8085 | Console or bearer-authenticated HTTP |
| Orders metrics | 9083 | `http://127.0.0.1:9083/actuator/prometheus` |
| Prometheus, Alertmanager | 9090, 9093 | `http://127.0.0.1:9090/targets` and `http://127.0.0.1:9093/` |
| Kafka | 9092, 9094 | Client listener and KRaft controller |
| Mailpit | 8025, 1025 | `http://127.0.0.1:8025/` and local SMTP |
| React console | 5173 | `http://127.0.0.1:5173/` |
| Notification Service | — | Worker terminal and Mailpit inbox |

## 2. Prepare MySQL and Keycloak

### MySQL

Connect in Workbench with an account allowed to create schemas. Use dedicated demo schemas so rehearsals cannot change your existing checkout or incident data. Run the following once.

```sql
CREATE DATABASE IF NOT EXISTS incident_demo_inventory;
CREATE DATABASE IF NOT EXISTS incident_demo_payments;
CREATE DATABASE IF NOT EXISTS incident_demo_orders;
CREATE DATABASE IF NOT EXISTS incident_demo_alerts;
CREATE DATABASE IF NOT EXISTS incident_demo_incidents;
CREATE DATABASE IF NOT EXISTS incident_demo_notifications;
```

Use Workbench's **Users and Privileges** to create or select a local application account, for example `incident_demo` restricted to `127.0.0.1`. Set its password through Workbench. In **Schema Privileges**, grant `SELECT`, `INSERT`, `UPDATE`, `CREATE` and `REFERENCES` on the six demo schemas above. Add `ALTER` for the first run if bringing forward an older schema that needs an upgrade. Spring initializes the tables when each service starts. Keep the application credentials ready for the terminal prompts in Section 4.

### Keycloak

Check whether your local Keycloak is already running.

```powershell
Test-NetConnection 127.0.0.1 -Port 8080 -InformationLevel Quiet
```

If it is stopped, run the following in a dedicated tab. The nested folder matches the observed Downloads layout.

```powershell
$keycloak = Join-Path $downloads 'keycloak-26.8.2\keycloak-26.8.2\bin\kc.bat'
& $keycloak start-dev --http-host=127.0.0.1 --http-port=8080
```

1. Open `http://127.0.0.1:8080/admin/` and sign in with your existing local admin account. On a new Keycloak install, complete its local admin-account setup first.
2. If `incident-lab` does not exist, select **Create realm** and import [incident-lab-realm.json](incident-console/keycloak/incident-lab-realm.json). Reuse an existing compatible realm. The import sets up the public console client, PKCE, the `incident-api` audience and the operator role claim.
3. In that realm, create two enabled test users. Assign the **realm** role `incident-operator` to one and `incident-commander` to the other. Under **Credentials**, set test passwords. Resolve any required actions or temporary-password prompts before screen sharing.
4. In PowerShell, verify that the discovery document returns the exact issuer `http://127.0.0.1:8080/realms/incident-lab`.

```powershell
$issuer = 'http://127.0.0.1:8080/realms/incident-lab'
(Invoke-RestMethod "$issuer/.well-known/openid-configuration").issuer
```

If your existing Keycloak uses a different URL, use its actual issuer for both backend APIs (`INCIDENT_OIDC_ISSUER`), and set `VITE_KEYCLOAK_URL` and, if needed, `VITE_KEYCLOAK_REALM` in the console tab. Use HTTPS for any Keycloak URL or issuer outside loopback. With the imported realm, keep the console URL exactly `http://127.0.0.1:5173/`, including the host. The client redirect registration uses this origin.

## 3. Start Kafka and Mailpit

### Kafka broker

In a tab named **Kafka**, run the common setup block and then the block below. This uses the downloaded 3.9.0 archive and keeps demo Kafka data under your local application data folder. The Java classpath avoids depending on Maven or the Kafka batch scripts being on PATH.

```powershell
$kafkaHome = Join-Path $runtime 'kafka_2.13-3.9.0'
if (!(Test-Path (Join-Path $kafkaHome 'libs'))) {
    tar.exe -xzf (Join-Path $downloads 'kafka_2.13-3.9.0.tgz') -C $runtime
    if ($LASTEXITCODE -ne 0) { throw 'Kafka extraction failed.' }
}

$kafkaClasspath = Join-Path $kafkaHome 'libs\*'
$kafkaConfig = Join-Path $runtime 'kafka-demo.properties'
$kafkaData = Join-Path $runtime 'kafka-data'
$kafkaDataForJava = $kafkaData.Replace('\', '/')
@"
process.roles=broker,controller
node.id=1
controller.quorum.voters=1@127.0.0.1:9094
listeners=PLAINTEXT://127.0.0.1:9092,CONTROLLER://127.0.0.1:9094
advertised.listeners=PLAINTEXT://127.0.0.1:9092
controller.listener.names=CONTROLLER
listener.security.protocol.map=PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT
inter.broker.listener.name=PLAINTEXT
log.dirs=$kafkaDataForJava
num.partitions=1
offsets.topic.replication.factor=1
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
group.initial.rebalance.delay.ms=0
auto.create.topics.enable=false
"@ | Set-Content -LiteralPath $kafkaConfig -Encoding ascii

if (!(Test-Path (Join-Path $kafkaData 'meta.properties'))) {
    $clusterOutput = & $java -cp $kafkaClasspath kafka.tools.StorageTool random-uuid
    if ($LASTEXITCODE -ne 0) { throw 'Could not generate a Kafka cluster ID.' }
    $clusterId = ($clusterOutput | Select-Object -Last 1).Trim()
    & $java -cp $kafkaClasspath kafka.tools.StorageTool format -t $clusterId -c $kafkaConfig
    if ($LASTEXITCODE -ne 0) { throw 'Kafka storage format failed.' }
}

& $java -cp $kafkaClasspath kafka.Kafka $kafkaConfig
```

Leave that tab running. In a separate PowerShell tab with the common setup block, create the topic once. A repeat is safe.

```powershell
$kafkaClasspath = Join-Path $runtime 'kafka_2.13-3.9.0\libs\*'
& $java -cp $kafkaClasspath org.apache.kafka.tools.TopicCommand --bootstrap-server 127.0.0.1:9092 --create --if-not-exists --topic $topic --partitions 1 --replication-factor 1
& $java -cp $kafkaClasspath org.apache.kafka.tools.TopicCommand --bootstrap-server 127.0.0.1:9092 --describe --topic $topic
```

Wait for the description to show a leader and one partition. Keep the topic, consumer group and MySQL schemas together across rehearsals. If you start fresh databases, use a fresh topic and consumer group so event IDs and offsets from an earlier run cannot collide with the new ones.

### Mailpit

In a **Mailpit** tab, run the common setup block. Put the approved extracted `mailpit.exe` in Downloads, or reuse the binary from the verification run if it is still present.

```powershell
$mailpit = Join-Path $downloads 'mailpit.exe'
if (!(Test-Path $mailpit)) {
    $mailpit = Join-Path $env:TEMP 'incident-full-e2e\mailpit.exe'
}
if (!(Test-Path $mailpit)) { throw 'Set $mailpit to the path of your approved Mailpit executable.' }

$env:MP_UI_BIND_ADDR = '127.0.0.1:8025'
$env:MP_SMTP_BIND_ADDR = '127.0.0.1:1025'
$env:MP_DATABASE = Join-Path $runtime 'mailpit.db'
& $mailpit
```

Open `http://127.0.0.1:8025/`. Leave mail relay and forwarding disabled. Notification messages stay in Mailpit and use fictional `.test` recipients.

## 4. Start each Spring Boot service

Use a separate named terminal for each module. Start in the order below and wait for the Spring Boot **Started** log before starting a service that depends on it.

| Start order | Value for `$module` | Required dependencies |
| ---: | --- | --- |
| 1 | `inventory-service` | MySQL |
| 2 | `payments-service` | MySQL |
| 3 | `orders-service` | MySQL, Inventory, Payments |
| 4 | `alert-service` | MySQL, Keycloak for operator requests, Kafka for publishing |
| 5 | `incident-service` | MySQL, Keycloak, Alert Service, Kafka for publishing |
| 6 | `notification-service` | MySQL, Kafka, Mailpit |

In each tab, run the common setup block from Section 1, then paste the block below with the **first line** set to that tab's module. Use the same demo application account and password each time. Leave these processes running in their respective tabs.

```powershell
$module = 'inventory-service' # Change this in each service tab.
$services = @{
    'inventory-service'    = @{ Prefix = 'INVENTORY';     Schema = 'incident_demo_inventory' }
    'payments-service'     = @{ Prefix = 'PAYMENTS';      Schema = 'incident_demo_payments' }
    'orders-service'       = @{ Prefix = 'ORDERS';        Schema = 'incident_demo_orders' }
    'alert-service'        = @{ Prefix = 'ALERTS';        Schema = 'incident_demo_alerts' }
    'incident-service'     = @{ Prefix = 'INCIDENTS';     Schema = 'incident_demo_incidents' }
    'notification-service' = @{ Prefix = 'NOTIFICATIONS'; Schema = 'incident_demo_notifications' }
}
$service = $services[$module]
if (!$service) { throw "Unknown service module $module" }
$prefix = $service.Prefix
$dbUserName = "$($prefix)_DB_USER"
$dbPasswordName = "$($prefix)_DB_PASSWORD"
$dbUrlName = "$($prefix)_DB_URL"

Set-Item -Path "Env:$dbUrlName" -Value "jdbc:mysql://127.0.0.1:$mysqlPort/$($service.Schema)"
Set-Item -Path "Env:$dbUserName" -Value (Read-Host 'MySQL demo application username')
try {
    Set-Item -Path "Env:$dbPasswordName" -Value ([System.Net.NetworkCredential]::new(
        '', (Read-Host 'MySQL demo application password' -AsSecureString)
    ).Password)

    if ($module -in 'alert-service','incident-service','notification-service') {
        $env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
        $env:NOTIFICATIONS_TOPIC = $topic
    }
    if ($module -in 'alert-service','incident-service') {
        $env:NOTIFICATIONS_PUBLISHER_ENABLED = 'true'
    }
    if ($module -eq 'notification-service') {
        $env:NOTIFICATIONS_CONSUMER_GROUP = $consumerGroup
        $env:MAILPIT_HTTP_PORT = '8025'
        $env:NOTIFICATIONS_ENGINEER_EMAIL = 'engineer@example.test'
        $env:NOTIFICATIONS_COMMANDER_EMAIL = 'commander@example.test'
    }

    Push-Location (Join-Path $project $module)
    try {
        & $maven spring-boot:run
    } finally {
        Pop-Location
    }
} finally {
    Remove-Item "Env:$dbUserName","Env:$dbPasswordName" -ErrorAction SilentlyContinue
}
```

If you use a custom Keycloak issuer, set `$env:INCIDENT_OIDC_ISSUER` before running the start block in the Alert and Incident tabs. Keep the default service ports for this demo because the checked-in monitoring and console configurations target them. The Notification Service has no HTTP listener. Its log should show it joining the Kafka consumer group.

## 5. Start monitoring and the React console

Run the common setup block in each new tab before the commands below.

**Alertmanager tab**

```powershell
$amHome = Join-Path $downloads 'alertmanager-0.35.1.windows-amd64\alertmanager-0.35.1.windows-amd64'
Set-Location (Join-Path $project 'monitoring')
& (Join-Path $amHome 'amtool.exe') check-config alertmanager.yml
if ($LASTEXITCODE -ne 0) { throw 'Alertmanager configuration check failed.' }
& (Join-Path $amHome 'alertmanager.exe') --config.file=alertmanager.yml "--storage.path=$(Join-Path $runtime 'alertmanager-data')" --web.listen-address=127.0.0.1:9093 '--cluster.listen-address='
```

**Prometheus tab**

```powershell
$promHome = Join-Path $downloads 'prometheus-3.13.6.windows-amd64\prometheus-3.13.6.windows-amd64'
Set-Location (Join-Path $project 'monitoring')
& (Join-Path $promHome 'promtool.exe') check config prometheus.yml
if ($LASTEXITCODE -ne 0) { throw 'Prometheus configuration check failed.' }
& (Join-Path $promHome 'promtool.exe') test rules orders-alerts.test.yml
if ($LASTEXITCODE -ne 0) { throw 'Prometheus rules test failed.' }
& (Join-Path $promHome 'prometheus.exe') --config.file=prometheus.yml "--storage.tsdb.path=$(Join-Path $runtime 'prometheus-data')" --web.listen-address=127.0.0.1:9090
```

Open `http://127.0.0.1:9090/targets` and wait for `orders` to show **UP**. Open `http://127.0.0.1:9090/alerts` and `http://127.0.0.1:9093/` for the presentation.

**Console tab**

```powershell
Set-Location (Join-Path $project 'incident-console')
npm.cmd ci
if ($LASTEXITCODE -ne 0) { throw 'Console dependency installation failed.' }
npm.cmd run build
if ($LASTEXITCODE -ne 0) { throw 'Console build failed.' }
npm.cmd run preview
```

Open `http://127.0.0.1:5173/`. Sign in as the operator in one browser profile and the commander in another, so signing in as one does not replace the other. Use the console's **Refresh** button to fetch alerts or incidents created since a tab opened.

### Seed stock before the demo

Only after Inventory has started, run this once in Workbench. The fixed IDs let the PowerShell examples work unchanged. Rehearsals consume units, so check the available quantities before presenting. To add a fresh product later, use a new UUID and change the corresponding variable in the HTTP examples.

```sql
USE incident_demo_inventory;

INSERT IGNORE INTO product_stock (product_id, available_quantity) VALUES
    ('c672248b-0a3a-43d6-950a-90f359c47649', 12),
    ('c672248b-0a3a-43d6-950a-90f359c47650', 24);

SELECT product_id, available_quantity FROM product_stock;
```

The first product is for the outage walkthrough. The second is for the endpoint rehearsal. `INSERT IGNORE` preserves the stock count when the seed already exists.

## 6. Present the live demo

You can send the checkout and status requests below from PowerShell or from the **Demo** folder you prepare in [Set up Postman](#use-postman-for-the-endpoint-rehearsal-and-selected-demo-steps).

1. Show **Orders = UP** on Prometheus Targets and the empty or existing alert inbox. In the **Payments** terminal, press Ctrl+C to stop just Payments. If the terminal asks **Terminate batch job (Y/N)?**, enter `Y`. Keep Orders and the other services running.
2. In a separate **Demo requests** tab, submit a checkout using the first seeded product. The request should return HTTP **202**. Save the order ID for the recovery check.

   ```powershell
   $orderBody = @{
       productId = 'c672248b-0a3a-43d6-950a-90f359c47649'
       quantity = 1
       amountMinor = 1999
       currency = 'USD'
       scenario = 'APPROVE'
   }
   $demoOrder = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8083/orders' -ContentType 'application/json' -Headers @{ 'Idempotency-Key' = [guid]::NewGuid().ToString() } -Body ($orderBody | ConvertTo-Json)
   $demoOrderUrl = "http://127.0.0.1:8083/orders/$($demoOrder.orderId)"
   Invoke-RestMethod $demoOrderUrl
   ```

3. Repeat the last GET until the order shows `PENDING` at `AUTHORIZE`. Explain that Orders has reserved stock and will retry the same payment attempt. The alert rule fires once the oldest pending order exceeds 30 seconds for 15 seconds. Allow about a minute for scraping, rule evaluation, and delivery.
4. Show `OrdersCheckoutStalled` firing in Prometheus and Alertmanager. Refresh the operator console and locate the firing alert. Open Mailpit and show **New firing alert** to `engineer@example.test`. This verifies the real Alertmanager webhook, the Alert outbox, Kafka, and the worker.
5. In the operator console, select the alert, click **Acknowledge alert**, and declare a **CRITICAL** incident with a descriptive title. In the incident, click **Evaluate incident** and show the recommendation and timeline. If a model backend is configured, also click **Investigate incident** while Payments is still offline. Show the cited stall alert and available Orders metric, then read the suggested check and the limits on what the evidence verifies. [Investigation setup](incident-service/README.md#investigate-a-checkout-incident)
6. In the commander profile, open **Incidents**, click **Refresh**, select the incident, and click **Approve**. Show **Commander escalation approved** to `commander@example.test` in Mailpit. The backend commander-role denial is covered by the HTTP rehearsal in Section 7.
7. Restart Payments using its Section 4 block. In the request tab, run the following until the order confirms. Both downstream records use the same order ID.

   ```powershell
   Invoke-RestMethod $demoOrderUrl
   Invoke-RestMethod "http://127.0.0.1:8081/reservations/$($demoOrder.orderId)"
   Invoke-RestMethod "http://127.0.0.1:8082/payments/$($demoOrder.orderId)"
   ```

8. Show order `CONFIRMED`, inventory `COMMITTED`, and payment `AUTHORIZED`. Refresh the console and check the same alert episode is `RESOLVED` after the next evaluations and webhook delivery. Return to the incident and choose **Resolve incident** → **Confirm resolution**. End on the timeline showing creation, the alert link, the commander decision, and resolution. You can also show the pending-age gauge returning to zero at the Prometheus UI.

## 7. Rehearse the 31 core endpoints

Run this after the presentation or during a separate rehearsal. Keep all services running, including Payments. The examples create unique IDs, alert episodes and one test incident in the demo data. The two synthetic firing alerts can add engineer messages to Mailpit.

### Prepare the request terminal and authorization

Open a fresh PowerShell tab. Paste the block below once, and keep using that tab for each subsection. `Invoke-DemoApi` checks the HTTP status, prints the method and URL, and returns the parsed body as `.Data`. Expected 4xx responses count as passing checks.

```powershell
$inventory = 'http://127.0.0.1:8081'
$payments = 'http://127.0.0.1:8082'
$orders = 'http://127.0.0.1:8083'
$alerts = 'http://127.0.0.1:8084'
$incidents = 'http://127.0.0.1:8085'
$fixtureProduct = 'c672248b-0a3a-43d6-950a-90f359c47650'

function Invoke-DemoApi {
    param(
        [Parameter(Mandatory)][string]$Method,
        [Parameter(Mandatory)][string]$Uri,
        [int]$Expected = 200,
        [hashtable]$Headers = @{},
        [object]$Json
    )

    $ProgressPreference = 'SilentlyContinue'
    $params = @{
        Method = $Method
        Uri = $Uri
        Headers = $Headers
        UseBasicParsing = $true
        TimeoutSec = 15
        ErrorAction = 'Stop'
    }
    if ($PSBoundParameters.ContainsKey('Json')) {
        $params.ContentType = 'application/json'
        $params.Body = ConvertTo-Json -InputObject $Json -Depth 10 -Compress
    }
    try {
        $response = Invoke-WebRequest @params
    } catch {
        $errorResponse = $_.Exception.Response
        if (!$errorResponse) { throw }
        $status = [int]$errorResponse.StatusCode
        if ($status -ne $Expected) { throw "$Method $Uri returned $status. Expected $Expected." }
        Write-Host "$Method $Uri -> $status"
        return [pscustomobject]@{ Status = $status; Data = $null }
    }
    $status = [int]$response.StatusCode
    if ($status -ne $Expected) { throw "$Method $Uri returned $status. Expected $Expected." }
    Write-Host "$Method $Uri -> $status"
    $data = $null
    if ($response.Content) {
        if ([string]$response.Headers['Content-Type'] -match 'json') {
            $data = ConvertFrom-Json -InputObject $response.Content
        } else {
            $data = $response.Content
        }
    }
    [pscustomobject]@{ Status = $status; Data = $data }
}

function Wait-DemoOrder {
    param([string]$Uri, [string]$Status)
    for ($i = 0; $i -lt 30; $i++) {
        $current = Invoke-DemoApi Get $Uri
        if ($current.Data.status -eq $Status) { return $current.Data }
        Start-Sleep -Seconds 2
    }
    throw "Order did not reach $Status within 60 seconds."
}
```

For the Alert and Incident requests, get fresh access tokens from the two local browser sessions just before those subsections. Before copying a token, make sure clipboard history and clipboard sync are off in **Windows Settings → System → Clipboard**. The prompt helper overwrites the current clipboard immediately after each paste.

1. In the operator profile, open browser Developer Tools → **Network**. Click **Refresh** in the console. Select a completed request to `/api/alerts` and copy the request's **Authorization** header value. Use that access token for the operator prompt below.
2. Repeat in the commander profile and use its token for the commander prompt. Pause screen sharing before opening request headers. Paste directly into the hidden prompts. Avoid storing tokens in Postman collections, terminal commands, README files or screenshots.
3. If a request later returns `401`, refresh that browser session, capture a fresh token and run this token block again. The unauthenticated checks below intentionally expect `401`.

```powershell
function Read-DemoBearer {
    param([string]$Prompt)
    $entry = ([System.Net.NetworkCredential]::new('', (Read-Host $Prompt -AsSecureString))).Password
    Set-Clipboard -Value 'Demo token pasted'
    @{ Authorization = 'Bearer ' + ($entry.Trim() -replace '^Bearer\s+', '') }
}
$operator = Read-DemoBearer 'Operator access token or Bearer header'
$commander = Read-DemoBearer 'Commander access token or Bearer header'
```

### Use Postman for the endpoint rehearsal and selected demo steps

**Use Postman in the live demo for three requests:** submit the checkout, poll the same order before and after restarting Payments, and show that an operator receives HTTP `403` on the commander decision endpoint. Keep the browser console, Prometheus, Alertmanager, and Mailpit open to show the incident workflow and its effects. Save the requests and rehearse them before screen sharing. The full endpoint checklist below is useful during rehearsal or for technical questions.

#### Install and connect to the loopback services

1. Open the approved Windows **Postman desktop app**. If you use Postman in a browser, install and select the approved **Desktop Agent** so requests reach `127.0.0.1` on your computer. Use the PowerShell examples in this runbook if local policy blocks both options. [Postman installation](https://learning.postman.com/docs/getting-started/installation/install-app) · [Desktop Agent setup](https://learning.postman.com/docs/getting-started/basics/about-postman-agent/)
2. Start the stack and seed the two products as described above. In Postman, create a collection named **Incident Management Demo**. Add folders named **Checkout**, **Alerts**, **Incidents**, and **Demo**. You can save the three presenter requests in **Demo** for fast access.
3. In **Environments**, create and select **Incident Management Local**. Add the values below. Save the environment and confirm it is active in the request toolbar. Keep rehearsal values local. [Postman environments](https://learning.postman.com/latest-v-12/docs/use/send-requests/variables/managing-environments)

| Variable | Local value |
| --- | --- |
| `inventoryUrl` | `http://127.0.0.1:8081` |
| `paymentsUrl` | `http://127.0.0.1:8082` |
| `ordersUrl` | `http://127.0.0.1:8083` |
| `alertsUrl` | `http://127.0.0.1:8084` |
| `incidentsUrl` | `http://127.0.0.1:8085` |
| `metricsUrl` | `http://127.0.0.1:9083` |
| `productId` | `c672248b-0a3a-43d6-950a-90f359c47650` for rehearsal, or `c672248b-0a3a-43d6-950a-90f359c47649` for the live outage |
| `orderKey`, `incidentKey` | A new UUID for each new checkout or incident. Keep the same key and identical body when testing a retry. |
| `orderId`, `incidentId` | Leave empty initially. Copy the corresponding field from each creation response into the environment. |
| `reserveId`, `releaseId`, `paymentId`, `itemId` | A different new UUID for each direct reservation, payment attempt, and response item. |
| `fp1`, `fp2`, `fp3`, `startsAt` | Set these when preparing the alert fixture below. |
| `afterEventId` | Copy an `eventId` from the first timeline page when testing pagination. |

Generate UUIDs in PowerShell with `[guid]::NewGuid().ToString()`. If a URL variable appears unresolved, check the selected environment and spelling before clicking **Send**.

#### Configure the operator and commander requests

1. Sign in to the console with the operator and commander profiles from Section 5. Follow the browser **Network** steps in [Prepare the request terminal and authorization](#prepare-the-request-terminal-and-authorization) to get fresh access tokens. Pause screen sharing, turn off Windows clipboard history and sync before copying, and overwrite the clipboard with non-sensitive text after pasting.
2. In Postman, open your **local Vault** and add secrets named `incident-operator-token` and `incident-commander-token`. Paste only the token value, without the `Bearer ` prefix. You can also enter the secret reference in the Token field, hover over it, and choose **Add secret**. Use the local Vault so the saved requests contain secret references. If your managed setup does not allow the local Vault, use the PowerShell authorization flow for protected requests. [Postman Vault](https://learning.postman.com/docs/use/postman-vault/use-vault-secrets/)
3. In **Authorization → Bearer Token**, use `{{vault:incident-operator-token}}` for alert and incident operator requests. Save two separate decision requests with the same URL and body. Give the first the operator token and the second `{{vault:incident-commander-token}}`. Set authorization to **No Auth** for the checkout services, metrics, the direct Alertmanager webhook, and any intentional unauthenticated check.
4. Send `GET {{alertsUrl}}/alerts` as the operator. Expect `200`. An expired or missing token returns `401`. Refresh the corresponding browser session, capture a fresh token, and replace the Vault secret. A `403` on the operator's commander decision request is the expected role check. Delete the demo token secrets after the session.

#### Build, save, and send the requests

Click **New → HTTP** or open a new request tab. Set the method and URL from the checklist. Open **Body → raw → JSON** for rows that show a JSON body. Add headers in **Headers** and enter query values in **Params**. Use **Body → none** for bodyless requests. Click **Send**, compare the HTTP status and response fields with the checklist, then **Save** the request in the appropriate folder. Copy response IDs into the local environment before dependent requests.

**Checkout and metrics · 10 endpoints**

| Method and Postman URL | Setup and expected result |
| --- | --- |
| `POST {{ordersUrl}}/orders` | Header `Idempotency-Key: {{orderKey}}`. JSON `{"productId":"{{productId}}","quantity":1,"amountMinor":1999,"currency":"USD","scenario":"APPROVE"}`. Expect `202` and save `orderId`. |
| `GET {{ordersUrl}}/orders/{{orderId}}` | `200`. During the outage, show `PENDING` at `AUTHORIZE`. Send again after recovery and show `CONFIRMED`. |
| `PUT {{inventoryUrl}}/reservations/{{reserveId}}` | JSON `{"productId":"{{productId}}","quantity":1}`. Expect `200 RESERVED`. Repeat with `releaseId` before testing release. |
| `GET {{inventoryUrl}}/reservations/{{reserveId}}` | `200` and the current state. To verify the live checkout after recovery, use `orderId` in place of `reserveId`. |
| `PUT {{inventoryUrl}}/reservations/{{reserveId}}/commit` | Empty body, `200 COMMITTED`. |
| `PUT {{inventoryUrl}}/reservations/{{releaseId}}/release` | Empty body, `200 RELEASED`. Trying to release the committed `reserveId` returns `409`. |
| `PUT {{paymentsUrl}}/payments/{{paymentId}}` | JSON `{"amountMinor":1999,"currency":"USD","scenario":"APPROVE"}`. Expect `200 AUTHORIZED`. |
| `GET {{paymentsUrl}}/payments/{{paymentId}}` | `200`. Use `orderId` in place of `paymentId` to verify the live checkout payment. |
| `PUT {{paymentsUrl}}/payments/{{paymentId}}/void` | Empty body, `200 VOIDED`. Use the direct test attempt so the live checkout's payment record stays intact. |
| `GET {{metricsUrl}}/actuator/prometheus` | `200` and text metrics. Find `checkout_orders_pending_oldest_seconds`. |

**Alerts · 5 endpoints**

For rehearsal, generate three distinct 16-character lowercase hexadecimal fingerprints with `[guid]::NewGuid().ToString('N').Substring(0,16)` and save them as `fp1`–`fp3`. Set `startsAt` to a fresh UTC ISO 8601 timestamp, for example `[DateTime]::UtcNow.ToString('o')`. Use the same exact value for the webhook, alert lookups, and incident links. Paste this raw JSON for the webhook:

```json
{
  "version": "4",
  "alerts": [
    {"fingerprint":"{{fp1}}","startsAt":"{{startsAt}}","status":"firing","labels":{"alertname":"DemoCheckFirst","service":"orders","severity":"warning"}},
    {"fingerprint":"{{fp2}}","startsAt":"{{startsAt}}","status":"firing","labels":{"alertname":"DemoCheckSecond","service":"orders","severity":"warning"}},
    {"fingerprint":"{{fp3}}","startsAt":"{{startsAt}}","endsAt":"{{startsAt}}","status":"resolved","labels":{"alertname":"DemoCheckDismissal","service":"orders","severity":"warning"}}
  ]
}
```

| Method and Postman URL | Setup and expected result |
| --- | --- |
| `POST {{alertsUrl}}/webhooks/alertmanager` | No Auth. Send the fixture above, expect `204`. Use the real monitoring alert in the live demo. |
| `GET {{alertsUrl}}/alerts` | Operator token, `200`. Optionally add `status=FIRING` and `triageStatus=NEW` in Params. |
| `GET {{alertsUrl}}/alerts/{{fp1}}` | Operator token and `startsAt={{startsAt}}` in Params, `200`. |
| `PUT {{alertsUrl}}/alerts/{{fp1}}/acknowledgement` | Operator token, `startsAt` in Params, empty body, `200 ACKNOWLEDGED`. Repeat with `fp2` and `fp3`. |
| `PUT {{alertsUrl}}/alerts/{{fp3}}/dismissal` | Operator token, `startsAt` and `reason=EXPECTED` in Params, empty body, `200 DISMISSED`. |

**Incidents · 16 endpoints**

Use the operator token unless a row says otherwise. For the demo denial, copy the actual incident ID from the console URL if visible, or find the incident in `GET /incidents` and copy its `incidentId`. Evaluate the recommendation in the console before sending that denial request, then approve from the commander profile. Use the separate rehearsal incident below to exercise the entire API sequence.

| Method and Postman URL | Setup and expected result |
| --- | --- |
| `POST {{incidentsUrl}}/incidents` | Header `Idempotency-Key: {{incidentKey}}`. JSON `{"title":"Checkout endpoint rehearsal","severity":"CRITICAL","alert":{"fingerprint":"{{fp1}}","startsAt":"{{startsAt}}"}}`. Expect `201` and save `incidentId`. |
| `GET {{incidentsUrl}}/incidents` | `200`. Optionally set `limit=20` in Params. |
| `GET {{incidentsUrl}}/incidents/{{incidentId}}` | `200 OPEN` before resolution. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/alerts/{{fp2}}` | Empty body and `startsAt={{startsAt}}` in Params. Expect `200`. |
| `GET {{incidentsUrl}}/incidents/{{incidentId}}/alerts` | `200` with both linked episodes. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/assignment` | JSON `{"team":"checkout"}`, `200`. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/impact` | JSON `{"summary":"Checkout was delayed during a simulated Payments outage."}`, `200`. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/response-items/{{itemId}}` | JSON `{"kind":"MITIGATION","summary":"Restore Payments and verify checkout recovery."}`, `200 OPEN`. |
| `GET {{incidentsUrl}}/incidents/{{incidentId}}/response-items` | `200` with the mitigation. |
| `GET {{incidentsUrl}}/incidents/{{incidentId}}/response-items/{{itemId}}` | `200` and the current item state. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/response-items/{{itemId}}/status` | JSON `{"status":"IN_PROGRESS"}`, then `{"status":"COMPLETED"}`. Both return `200`. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/commander-recommendation` | Empty body, `200` with recommendation evidence for this critical incident. |
| `GET {{incidentsUrl}}/incidents/{{incidentId}}/commander-recommendation` | `200` after evaluation. Expect `404` if sent before evaluation. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/commander-recommendation/decision` | JSON `{"decision":"APPROVED"}`. Send the operator request first and show `403`. Send the commander request and expect `200 APPROVED`. Check Mailpit for the commander email. |
| `PUT {{incidentsUrl}}/incidents/{{incidentId}}/resolution` | Empty body, `200 RESOLVED`. |
| `GET {{incidentsUrl}}/incidents/{{incidentId}}/timeline` | `200`. Set `limit=1` and copy the event's ID, then set `limit=100` and `after={{afterEventId}}`. Show the approval and resolution events. |

### Inventory, Payments and Orders (10 endpoints including metrics)

Paste in order. The first reservation is committed. A different reservation is released. The success responses carry `RESERVED`, `COMMITTED`, and `RELEASED` as the state changes.

```powershell
$commitId = [guid]::NewGuid().ToString()
$releaseId = [guid]::NewGuid().ToString()
$reserveBody = @{ productId = $fixtureProduct; quantity = 1 }
Invoke-DemoApi Put "$inventory/reservations/$commitId" -Json $reserveBody
Invoke-DemoApi Get "$inventory/reservations/$commitId"
Invoke-DemoApi Put "$inventory/reservations/$commitId/commit"
Invoke-DemoApi Put "$inventory/reservations/$commitId/release" -Expected 409
Invoke-DemoApi Put "$inventory/reservations/$releaseId" -Json $reserveBody
Invoke-DemoApi Put "$inventory/reservations/$releaseId/release"
Invoke-DemoApi Get "$inventory/reservations/$releaseId"
```

Authorize a payment, read it, and void it. A timeout scenario returns `504` on the initial simulated request and `AUTHORIZED` on lookup or identical replay.

```powershell
$attempt = [guid]::NewGuid().ToString()
$timeoutAttempt = [guid]::NewGuid().ToString()
$paymentBody = @{ amountMinor = 1999; currency = 'USD'; scenario = 'APPROVE' }
Invoke-DemoApi Put "$payments/payments/$attempt" -Json $paymentBody
Invoke-DemoApi Get "$payments/payments/$attempt"
Invoke-DemoApi Put "$payments/payments/$attempt/void"
$timeoutBody = @{ amountMinor = 1999; currency = 'USD'; scenario = 'TIMEOUT_AFTER_APPROVAL' }
Invoke-DemoApi Put "$payments/payments/$timeoutAttempt" -Json $timeoutBody -Expected 504
Invoke-DemoApi Get "$payments/payments/$timeoutAttempt"
Invoke-DemoApi Put "$payments/payments/$timeoutAttempt" -Json $timeoutBody
```

Submit and poll checkouts. Replaying the first POST with the same body and key returns the same order ID. Decline ends in `CANCELLED` with `PAYMENT_DECLINED` and released stock. Timeout recovery ends in `CONFIRMED` with committed stock.

```powershell
$checkout = @{ productId = $fixtureProduct; quantity = 1; amountMinor = 1999; currency = 'USD'; scenario = 'APPROVE' }
$orderKey = @{ 'Idempotency-Key' = [guid]::NewGuid().ToString() }
$created = (Invoke-DemoApi Post "$orders/orders" -Headers $orderKey -Json $checkout -Expected 202).Data
$replay = (Invoke-DemoApi Post "$orders/orders" -Headers $orderKey -Json $checkout -Expected 202).Data
if ($created.orderId -ne $replay.orderId) { throw 'Checkout replay created a second order.' }
Wait-DemoOrder "$orders/orders/$($created.orderId)" 'CONFIRMED'

foreach ($scenario in 'DECLINE','TIMEOUT_AFTER_APPROVAL') {
    $checkout.scenario = $scenario
    $nextKey = @{ 'Idempotency-Key' = [guid]::NewGuid().ToString() }
    $next = (Invoke-DemoApi Post "$orders/orders" -Headers $nextKey -Json $checkout -Expected 202).Data
    $expectedOrderStatus = if ($scenario -eq 'DECLINE') { 'CANCELLED' } else { 'CONFIRMED' }
    Wait-DemoOrder "$orders/orders/$($next.orderId)" $expectedOrderStatus
    Invoke-DemoApi Get "$inventory/reservations/$($next.orderId)"
}

$metrics = Invoke-DemoApi Get 'http://127.0.0.1:9083/actuator/prometheus'
$metrics.Data -split "\r?\n" | Select-String 'checkout_orders_pending_oldest_seconds|checkout_orders_retries_total'
```

### Alert Service (5 endpoints)

Create three synthetic alert episodes. Two are for the incident links and one is for dismissal. The extra episode is sent as resolved first to avoid a third engineer notification. Acknowledge it before dismissal. The invalid label check uses a separate request and expects `400`. The valid batch expects `204`.

```powershell
$start = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ss.fff'Z'", [Globalization.CultureInfo]::InvariantCulture)
$startParam = [uri]::EscapeDataString($start)
$fp1 = [guid]::NewGuid().ToString('N').Substring(0, 16)
$fp2 = [guid]::NewGuid().ToString('N').Substring(0, 16)
$fp3 = [guid]::NewGuid().ToString('N').Substring(0, 16)

$invalid = @{ version = '4'; alerts = @(
    @{ fingerprint = $fp1; startsAt = $start; status = 'firing'; labels = @{ alertname = 'Invalid label with spaces' } }
) }
Invoke-DemoApi Post "$alerts/webhooks/alertmanager" -Json $invalid -Expected 400

$batch = @{ version = '4'; alerts = @(
    @{ fingerprint = $fp1; startsAt = $start; status = 'firing'; labels = @{ alertname = 'DemoCheckFirst'; service = 'orders'; severity = 'warning' } }
    @{ fingerprint = $fp2; startsAt = $start; status = 'firing'; labels = @{ alertname = 'DemoCheckSecond'; service = 'orders'; severity = 'warning' } }
    @{ fingerprint = $fp3; startsAt = $start; endsAt = $start; status = 'resolved'; labels = @{ alertname = 'DemoCheckDismissal'; service = 'orders'; severity = 'warning' } }
) }
Invoke-DemoApi Post "$alerts/webhooks/alertmanager" -Json $batch -Expected 204

Invoke-DemoApi Get "$alerts/alerts" -Expected 401
Invoke-DemoApi Get "$alerts/alerts?status=FIRING&triageStatus=NEW&limit=20" -Headers $operator
Invoke-DemoApi Get "$alerts/alerts/$($fp1)?startsAt=$startParam" -Headers $operator
Invoke-DemoApi Put "$alerts/alerts/$fp3/dismissal?startsAt=$startParam&reason=EXPECTED" -Headers $operator -Expected 409
foreach ($fingerprint in $fp1,$fp2,$fp3) {
    Invoke-DemoApi Put "$alerts/alerts/$fingerprint/acknowledgement?startsAt=$startParam" -Headers $operator
}
Invoke-DemoApi Put "$alerts/alerts/$fp3/dismissal?startsAt=$startParam&reason=EXPECTED" -Headers $operator
```

### Incident Service (16 endpoints)

Use the same request terminal and alert IDs from above. Incident creation expects `201`. The list, detail, linking, assignment and impact requests expect `200`.

```powershell
Invoke-DemoApi Get "$incidents/incidents" -Expected 401
$createHeaders = @{
    Authorization = $operator.Authorization
    'Idempotency-Key' = [guid]::NewGuid().ToString()
}
$incidentBody = @{
    title = 'Checkout endpoint rehearsal'
    severity = 'CRITICAL'
    alert = @{ fingerprint = $fp1; startsAt = $start }
}
$incident = (Invoke-DemoApi Post "$incidents/incidents" -Headers $createHeaders -Json $incidentBody -Expected 201).Data
$incidentUrl = "$incidents/incidents/$($incident.incidentId)"

Invoke-DemoApi Get "$incidents/incidents?limit=20" -Headers $operator
Invoke-DemoApi Get $incidentUrl -Headers $operator
Invoke-DemoApi Put "$incidentUrl/alerts/$($fp2)?startsAt=$startParam" -Headers $operator
Invoke-DemoApi Get "$incidentUrl/alerts?limit=10&offset=0" -Headers $operator
Invoke-DemoApi Put "$incidentUrl/assignment" -Headers $operator -Json @{ team = 'checkout' }
Invoke-DemoApi Put "$incidentUrl/impact" -Headers $operator -Json @{ summary = 'Checkout was delayed during a simulated Payments outage.' }
```

Create a mitigation and move it from `OPEN` through `IN_PROGRESS` to `COMPLETED`. Then evaluate the commander recommendation. The operator decision should return `403`. The same request as commander should return `200` and record `APPROVED`.

```powershell
$itemId = [guid]::NewGuid().ToString()
$itemUrl = "$incidentUrl/response-items/$itemId"
Invoke-DemoApi Put $itemUrl -Headers $operator -Json @{ kind = 'MITIGATION'; summary = 'Restore Payments and verify checkout recovery.' }
Invoke-DemoApi Get "$incidentUrl/response-items?limit=10&offset=0" -Headers $operator
Invoke-DemoApi Get $itemUrl -Headers $operator
Invoke-DemoApi Put "$itemUrl/status" -Headers $operator -Json @{ status = 'IN_PROGRESS' }
Invoke-DemoApi Put "$itemUrl/status" -Headers $operator -Json @{ status = 'COMPLETED' }

$recommendation = "$incidentUrl/commander-recommendation"
Invoke-DemoApi Get $recommendation -Headers $operator -Expected 404
Invoke-DemoApi Put $recommendation -Headers $operator
Invoke-DemoApi Get $recommendation -Headers $operator
Invoke-DemoApi Put "$recommendation/decision" -Headers $operator -Json @{ decision = 'APPROVED' } -Expected 403
Invoke-DemoApi Put "$recommendation/decision" -Headers $commander -Json @{ decision = 'APPROVED' }
```

Check the commander Mailpit email for this incident ID. Resolve the incident and show how to page its timeline. The remaining page should contain assignment, impact, response-item changes, recommendation, approval, and `RESOLVED`.

```powershell
Invoke-DemoApi Put "$incidentUrl/resolution" -Headers $operator
$firstPage = @((Invoke-DemoApi Get "$incidentUrl/timeline?limit=1" -Headers $operator).Data)
$lastId = $firstPage[0].eventId
(Invoke-DemoApi Get "$incidentUrl/timeline?after=$lastId&limit=100" -Headers $operator).Data |
    Select-Object eventId,type,occurredAt

Remove-Variable operator,commander,createHeaders -ErrorAction SilentlyContinue
```

Coverage for this section is 4 Inventory, 3 Payments, 2 Orders, 1 Orders metrics, 5 Alert and 16 Incident endpoints. The Notification Service is verified by the real engineer and commander messages in Mailpit in Section 6.

## 8. Run the Maven regression suites before demo day

Use separate disposable schemas. Each service suite starts its own HTTP server when needed. The Orders suite also needs running Inventory and Payments fixtures, and the Incident suite needs a running Alert fixture. Use the module README instructions for test-specific credentials and URL variables.

| Module | Expected tests | Test prerequisites |
| --- | ---: | --- |
| [Inventory](inventory-service/README.md#run-the-inventory-integration-tests) | 4 | `INVENTORY_TEST_DB_URL` |
| [Payments](payments-service/README.md#run-integration-tests) | 4 | `PAYMENTS_TEST_DB_URL` |
| [Orders](orders-service/README.md#run-integration-tests) | 8 | `ORDERS_TEST_DB_URL` plus Inventory and Payments fixture HTTP and JDBC URLs |
| [Alert](alert-service/README.md#run-integration-tests) | 9 | `ALERTS_TEST_DB_URL` and a fresh `INCIDENT_TEST_ACCESS_TOKEN` |
| [Incident](incident-service/README.md#run-integration-tests) | 27 | `INCIDENTS_TEST_DB_URL`, `INCIDENTS_TEST_ALERTS_URL`, and a fresh commander `INCIDENT_TEST_ACCESS_TOKEN` |
| [Notification](notification-service/README.md#run-the-integration-test) | 1 | `NOTIFICATIONS_TEST_DB_URL`. The suite starts embedded Kafka and a simulated Mailpit HTTP endpoint. |

Give the fixture account `DELETE` in its disposable schemas for test cleanup. Start fixture instances with `SERVER_PORT` overrides such as `8181` for Inventory, `8182` for Payments and `8184` for Alert, using their own JDBC URLs. Run `& $maven test` from the relevant module after setting its test variables. Check the Maven summary for **53 tests, 0 failures, 0 errors and 0 skipped** across the six modules when all fixtures are configured. Missing database URLs or tokens can cause integration suites to skip.

## 9. Troubleshoot and shut down

| Symptom | What to check |
| --- | --- |
| Maven or Java fails to start | Run `& $maven -version` and verify Java 21. In IntelliJ, check the project SDK and Maven runner JRE. If a registry is unreachable, use the approved Maven or npm configuration and resolve dependencies before demo day. |
| MySQL returns access denied or an unknown database | Confirm port, exact schema name, local account host and grants in Workbench. Verify each Java tab uses the correct `*_DB_URL`. |
| A service reports an occupied port | Run `Get-NetTCPConnection -State Listen -LocalPort <port>` to identify the owning PID. Reuse a known matching local process or stop it from its own terminal if you started it. |
| Login fails or an API returns `401` | Check the exact `127.0.0.1` URL, realm issuer, audience mapper, and expiry. Refresh and copy a fresh access token. For `403`, also check the user's assigned realm role. |
| No alert or incident appears in an already-open console tab | Click **Refresh**. Check that the Orders target is **UP**, the order is `PENDING` at `AUTHORIZE`, and the pending-age rule has had time to fire. The alert and incident services retain separate states. |
| Alert fires but email is missing | Check both publishers' `NOTIFICATIONS_PUBLISHER_ENABLED`, shared topic and broker, worker consumer group, and Mailpit port. In Workbench, check `alert_notification_outbox` or `incident_notification_outbox` for `published_at`, then `notification` and `notification_attempt` in the worker schema. A failed send is eligible for retry after 30 seconds. |
| A stock or replay check returns `409` unexpectedly | Verify stock in the demo Inventory schema. Use fresh UUIDs for new operations. For an intentional replay, keep the original ID and identical body. |

Restart Payments if it is still stopped and let the demo order finish before cleanup. In your own terminals, stop the console, Prometheus, Alertmanager, the Notification worker, the five HTTP services, Kafka, and Mailpit with Ctrl+C. If you started Keycloak for this run, stop that instance as well. Keep the existing MySQL service and any pre-existing shared local processes running. Sign out of both browser profiles and close the request terminal to clear session data. Demo schemas and Kafka/Mailpit data can be kept for rehearsal.
