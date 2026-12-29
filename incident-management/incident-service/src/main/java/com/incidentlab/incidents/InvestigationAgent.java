package com.incidentlab.incidents;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;

@Service
class InvestigationAgent {
    private static final int TIMELINE_LIMIT = 25;
    private static final int ALERT_LIMIT = 5;
    private static final String STALLED = "OrdersCheckoutStalled";
    private static final String TELEMETRY = "OrdersPendingTelemetryUnavailable";
    private final IncidentService incidents;
    private final AlertClient alerts;
    private final InvestigationSources sources;
    private final Semaphore capacity = new Semaphore(1);

    InvestigationAgent(IncidentService incidents, AlertClient alerts, InvestigationSources sources) {
        this.incidents = incidents;
        this.alerts = alerts;
        this.sources = sources;
    }

    Report investigate(UUID incidentId) {
        if (!sources.enabled()) {
            throw new Unavailable("Investigation requires a configured model backend.");
        }
        if (!capacity.tryAcquire()) {
            throw new Unavailable("An investigation is already running. Try again shortly.");
        }
        try {
            return collect(incidentId);
        } finally {
            capacity.release();
        }
    }

    private Report collect(UUID incidentId) {
        var incident = incidents.get(incidentId);
        var evidence = new ArrayList<Evidence>();
        var gaps = new ArrayList<String>();
        var timeline = incidents.timeline(incidentId, 0, TIMELINE_LIMIT + 1);
        timeline.stream().limit(TIMELINE_LIMIT).forEach(event ->
                evidence.add(new Evidence("timeline-" + event.eventId(), "Timeline", event.type().name(),
                        event.occurredAt(), null)));
        if (timeline.size() > TIMELINE_LIMIT) {
            gaps.add("Only the first " + TIMELINE_LIMIT + " timeline events were checked.");
        }
        var links = incidents.linkedAlerts(incidentId, 0, ALERT_LIMIT + 1);
        if (links.size() > ALERT_LIMIT) {
            gaps.add("Only " + ALERT_LIMIT + " linked alerts were checked.");
        }
        for (var link : links.stream().limit(ALERT_LIMIT).toList()) {
            readAlert(link, evidence, gaps);
        }
        Instant now = Instant.now();
        Instant metricsAt = incident.resolvedAt() == null ? now : incident.resolvedAt();
        List<InvestigationSources.Metric> metrics = List.of();
        if (evidence.stream().anyMatch(InvestigationAgent::checkoutAlert)) {
            metrics = sources.checkoutMetrics(metricsAt);
            for (var metric : metrics) {
                evidence.add(new Evidence(metric.name(), "Prometheus", metric.name() + " = " + metric.value(),
                        metricsAt, null));
            }
            if (metrics.size() < 2) {
                gaps.add("One or more Orders metrics were unavailable at the selected time.");
            }
            gaps.add("Orders metrics cover all checkouts on a single scrape target.");
        } else {
            gaps.add("No recognized Orders checkout alert was found in the checked links.");
        }
        gaps.add("The underlying cause remains unverified. Dependency health, per-order progress, logs, and deployments were outside this investigation.");
        return summarize(incidentId, incident.status(), now, evidence, gaps, metrics);
    }

    private void readAlert(AlertReference link, List<Evidence> evidence, List<String> gaps) {
        String id = "alert-" + (evidence.size() + 1);
        String observation = "Linked alert outside the checkout rules";
        String name = "Other alert";
        try {
            var reply = alerts.episode(link);
            if (reply == null) {
                gaps.add(id + " was unavailable in the Alert Service.");
                observation = "Linked alert reference";
            } else if ("orders".equals(reply.service()) && (STALLED.equals(reply.alertName())
                    || TELEMETRY.equals(reply.alertName())) && ("FIRING".equals(reply.status())
                    || "RESOLVED".equals(reply.status()))) {
                name = reply.alertName();
                observation = name + " reported as " + reply.status() + " in the Alert Service";
            }
        } catch (AlertClient.Unavailable ignored) {
            gaps.add(id + " was unavailable in the Alert Service.");
            observation = "Linked alert reference";
        }
        evidence.add(new Evidence(id, name, observation, link.startsAt(), link));
    }

    Report summarize(UUID id, Incident.Status status, Instant now, List<Evidence> evidence, List<String> gaps,
                     List<InvestigationSources.Metric> metrics) {
        var options = new ArrayList<Option>();
        var stall = evidence.stream().filter(entry -> STALLED.equals(entry.source())).findFirst();
        var telemetry = evidence.stream().filter(entry -> TELEMETRY.equals(entry.source())).findFirst();
        var oldest = metrics.stream().filter(InvestigationSources.Metric::oldestPending).findFirst();
        stall.ifPresent(alert -> {
            options.add(new Option("STALL_REPORTED", "A linked alert reported an Orders checkout stall.",
                    "Inspect the affected order's last recorded checkout step to identify the dependency to check.",
                    List.of(alert.id())));
            oldest.filter(metric -> metric.value().compareTo(BigDecimal.valueOf(30)) > 0).ifPresent(metric ->
                    options.add(new Option("STALL_MEASURED", "Orders had a checkout pending for over 30 seconds at the metric evaluation time.",
                            "Inspect the pending order's checkout step and verify Payments reachability if it is waiting at authorization.",
                            List.of(alert.id(), metric.name()))));
            if (metrics.size() == 2 && metrics.stream().allMatch(metric -> metric.value().signum() == 0)) {
                options.add(new Option("NO_BACKLOG_MEASURED", "The sampled Orders target reported no pending checkout backlog at the metric evaluation time.",
                        "Verify the affected checkout completed successfully.",
                        metrics.stream().map(InvestigationSources.Metric::name).toList()));
            }
        });
        telemetry.ifPresent(alert -> options.add(new Option("TELEMETRY_GAP",
                "A linked alert reported a gap in Orders pending-checkout telemetry.",
                "Inspect the Orders scrape target and confirm it supplies a pending-age sample.", List.of(alert.id()))));

        Option selected;
        if (options.isEmpty()) {
            selected = new Option("INSUFFICIENT_EVIDENCE", "The checked evidence does not support a checkout hypothesis.",
                    "Compare the incident timeline with a directly observed service symptom.", List.of());
        } else {
            var prompt = new Prompt(status, evidence.stream().map(entry ->
                    new Observation(entry.id(), entry.observation())).toList(), List.copyOf(options));
            String selection;
            try {
                selection = sources.choose(prompt);
            } catch (InvestigationSources.Unavailable unavailable) {
                throw new Unavailable("The configured model did not return a usable investigation.");
            }
            selected = options.stream().filter(option -> option.id().equals(selection)).findFirst()
                    .orElseThrow(() -> new Unavailable("The configured model selected an unsupported hypothesis."));
        }
        return new Report(id, now, selected.hypothesis(), selected.nextAction(), selected.citations(),
                List.copyOf(evidence), List.copyOf(gaps));
    }

    private static boolean checkoutAlert(Evidence entry) {
        return STALLED.equals(entry.source()) || TELEMETRY.equals(entry.source());
    }

    record Evidence(String id, String source, String observation, Instant at, AlertReference alert) {}
    record Observation(String id, String observation) {}
    record Option(String id, String hypothesis, String nextAction, List<String> citations) {}
    record Prompt(Incident.Status status, List<Observation> observations, List<Option> options) {}
    record Report(UUID incidentId, Instant generatedAt, String hypothesis, String nextAction, List<String> citations,
                  List<Evidence> evidence, List<String> limitations) {}

    static class Unavailable extends RuntimeException {
        Unavailable(String message) {
            super(message);
        }
    }
}
