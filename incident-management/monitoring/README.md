# Local checkout monitoring

Orders exposes a read-only Prometheus endpoint on `http://127.0.0.1:9083/actuator/prometheus`. Port 8083 continues to serve checkout. If you set `ORDERS_METRICS_PORT`, update the Orders target in `prometheus.yml` to match.

Start a single Orders instance when upgrading the original Orders schema. Its application account needs ALTER permission during that startup to add the creation timestamp. Existing pending orders start aging from that first startup. New orders age from acceptance.

## Start Prometheus and Alertmanager

Start the three checkout services and the [Alert Service](../alert-service/README.md), then open two PowerShell terminals in `incident-management/monitoring`. Set the executable variables to match your local installations.

In the Alertmanager terminal:

```powershell
$alertmanager = 'C:\path\to\alertmanager.exe'
& $alertmanager --config.file=alertmanager.yml --storage.path=alertmanager-data --web.listen-address=127.0.0.1:9093 '--cluster.listen-address='
```

In the Prometheus terminal:

```powershell
$prometheus = 'C:\path\to\prometheus.exe'
& $prometheus --config.file=prometheus.yml --storage.tsdb.path=prometheus-data --web.listen-address=127.0.0.1:9090
```

Open `http://127.0.0.1:9090/targets` and check that the Orders target is up. Use the local Alertmanager UI at `http://127.0.0.1:9093` to inspect alerts. Its receiver delivers firing and resolved notifications to the loopback Alert Service.

## Check timeout recovery

In Postman, submit an order with `TIMEOUT_AFTER_APPROVAL` and follow its status URL until it confirms. In Prometheus, inspect these expressions after the next scrape.

| Expression | Expected signal |
| --- | --- |
| `checkout_orders_retries_total{job="orders",step="authorize"}` | The counter increases when Orders reschedules a payment authorization. |
| `checkout_orders_duration_seconds_count{job="orders",outcome="confirmed"}` | The count increases when the checkout confirms. |
| `checkout_orders_pending_oldest_seconds{job="orders"}` | Returns to zero when no checkout is pending. |

Retry counters and duration histograms are per Orders process. The pending gauges come from MySQL and report an unavailable sample if the database query fails or its last result is stale. The separate `OrdersPendingTelemetryUnavailable` alert fires when the scrape or pending-age sample is unavailable for 15 seconds.

## Check alert firing and recovery

1. Stop the local Payments service and submit an order for an in-stock product with scenario `APPROVE`.
2. Poll the order status in Postman. It should stay `PENDING` at `AUTHORIZE`.
3. Once the pending age exceeds 30 seconds for 15 seconds, `OrdersCheckoutStalled` fires. Allow for the five-second scrape and evaluation intervals, then check both the Prometheus Alerts page and the Alertmanager UI.
4. Restart Payments. Orders retries the same attempt and confirms the order. Verify that the pending age drops and the alert clears on a later evaluation.

## Check the configuration

From this directory, run `promtool check config prometheus.yml`, `promtool test rules orders-alerts.test.yml`, and `amtool check-config alertmanager.yml` using the executables bundled with your local installations.
