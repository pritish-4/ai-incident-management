package com.incidentlab.alerts;

import com.incidentlab.alerts.AlertEpisode.Status;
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

    List<AlertEpisode> recent(Status status, int limit) {
        return repository.recent(status, limit);
    }
}
