package com.incidentlab.alerts;

import com.incidentlab.alerts.AlertEpisode.Status;
import com.incidentlab.alerts.AlertTriage.DismissalReason;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AlertService {
    private final AlertRepository repository;

    AlertService(AlertRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void receive(List<AlertEpisode> alerts) {
        // Use the same key order for overlapping batches.
        alerts.stream().sorted(Comparator.comparing(AlertEpisode::fingerprint).thenComparing(AlertEpisode::startsAt))
                .forEachOrdered(repository::save);
    }

    List<AlertEpisode> recent(Status status, AlertTriage.Status triageStatus, int limit) {
        return repository.recent(status, triageStatus, limit);
    }

    AlertEpisode get(String fingerprint, Instant startsAt) {
        return repository.find(fingerprint, startsAt).orElseThrow(NotFound::new);
    }

    @Transactional
    public AlertEpisode acknowledge(String fingerprint, Instant startsAt) {
        AlertEpisode alert = lock(fingerprint, startsAt);
        if (alert.triage().status() == AlertTriage.Status.NEW) {
            repository.acknowledge(fingerprint, startsAt);
            return get(fingerprint, startsAt);
        }
        return alert;
    }

    @Transactional
    public AlertEpisode dismiss(String fingerprint, Instant startsAt, DismissalReason reason) {
        AlertEpisode alert = lock(fingerprint, startsAt);
        return switch (alert.triage().status()) {
            case NEW -> throw new TriageConflict("Acknowledge the alert before dismissing it.");
            case ACKNOWLEDGED -> {
                repository.dismiss(fingerprint, startsAt, reason);
                yield get(fingerprint, startsAt);
            }
            case DISMISSED -> {
                if (alert.triage().dismissalReason() != reason) {
                    throw new TriageConflict("The alert was already dismissed with a different reason.");
                }
                yield alert;
            }
        };
    }

    private AlertEpisode lock(String fingerprint, Instant startsAt) {
        // The episode row serializes triage actions even before their own row exists.
        if (!repository.lockEpisode(fingerprint, startsAt)) {
            throw new NotFound();
        }
        return get(fingerprint, startsAt);
    }

    static class NotFound extends RuntimeException {}

    static class TriageConflict extends RuntimeException {
        TriageConflict(String message) {
            super(message);
        }
    }
}
