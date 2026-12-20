package com.incidentlab.incidents;

import com.incidentlab.incidents.Incident.Creation;
import com.incidentlab.incidents.Incident.EventType;
import com.incidentlab.incidents.Incident.Status;
import com.incidentlab.incidents.Incident.TimelineEntry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class IncidentService {
    private final IncidentRepository repository;
    private final AlertClient alerts;
    private final TransactionTemplate transaction;

    IncidentService(IncidentRepository repository, AlertClient alerts, PlatformTransactionManager transactions) {
        this.repository = repository;
        this.alerts = alerts;
        this.transaction = new TransactionTemplate(transactions);
    }

    Incident create(UUID key, Creation input) {
        var replay = repository.findByRequestKey(key, false);
        if (replay.isPresent()) {
            return match(replay.get(), input);
        }
        if (input.alert() != null) {
            alerts.requireAcknowledged(input.alert());
        }
        return transaction.execute(status -> saveNew(key, input));
    }

    private Incident saveNew(UUID key, Creation input) {
        UUID id = UUID.randomUUID();
        try {
            repository.insert(id, key, input);
        } catch (DuplicateKeyException duplicate) {
            return match(repository.findByRequestKey(key, true).orElseThrow(() -> duplicate), input);
        }
        repository.record(id, EventType.CREATED, null);
        if (input.alert() != null) {
            insertLink(id, input.alert());
        }
        return get(id);
    }

    AlertReference link(UUID id, AlertReference alert) {
        Incident current = get(id);
        if (alreadyLinked(id, alert)) {
            return alert;
        }
        requireOpen(current);
        alerts.requireAcknowledged(alert);
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            if (!alreadyLinked(id, alert)) {
                requireOpen(locked);
                insertLink(id, alert);
            }
            return alert;
        });
    }

    private boolean alreadyLinked(UUID id, AlertReference alert) {
        var owner = repository.linkOwner(alert, false);
        if (owner.isEmpty()) {
            return false;
        }
        requireOwner(id, owner.get());
        return true;
    }

    private void insertLink(UUID id, AlertReference alert) {
        try {
            repository.link(id, alert);
        } catch (DuplicateKeyException duplicate) {
            UUID owner = repository.linkOwner(alert, true).orElseThrow(() -> duplicate);
            requireOwner(id, owner);
            return;
        }
        repository.record(id, EventType.ALERT_LINKED, alert);
    }

    Incident assign(UUID id, String team) {
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            if (team.equals(locked.assignedTeam())) {
                return locked;
            }
            requireOpen(locked, "Only open incidents can change assignment.");
            repository.assign(id, team);
            repository.recordAssignment(id, team);
            return get(id);
        });
    }

    Incident updateImpact(UUID id, String summary) {
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            if (summary.equals(locked.impactSummary())) {
                return locked;
            }
            requireOpen(locked, "Only open incidents can change impact.");
            repository.updateImpact(id, summary);
            repository.recordImpact(id, summary);
            return get(id);
        });
    }

    ResponseItem addResponseItem(UUID id, UUID itemId, ResponseItem.Kind kind, String summary) {
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            var existing = repository.findResponseItem(id, itemId);
            if (existing.isPresent()) {
                ResponseItem current = existing.get();
                if (current.kind() != kind || !current.summary().equals(summary)) {
                    throw new Conflict("This response item already exists with different details.");
                }
                return current;
            }
            requireOpen(locked, "Only open incidents can add response items.");
            var item = new ResponseItem(itemId, kind, summary, ResponseItem.Status.OPEN);
            repository.insertResponseItem(id, item);
            repository.recordResponseItem(id, EventType.RESPONSE_ITEM_ADDED, item);
            return item;
        });
    }

    ResponseItem updateResponseStatus(UUID id, UUID itemId, ResponseItem.Status target) {
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            ResponseItem current = responseItem(id, itemId);
            if (current.status() == target) {
                return current;
            }
            requireOpen(locked, "Only open incidents can change response item status.");
            if (!current.status().canAdvanceTo(target)) {
                throw new Conflict("The response item cannot move to the requested status.");
            }
            var updated = new ResponseItem(itemId, current.kind(), current.summary(), target);
            repository.updateResponseStatus(id, updated);
            repository.recordResponseItem(id, EventType.RESPONSE_ITEM_STATUS_CHANGED, updated);
            return updated;
        });
    }

    ResponseItem responseItem(UUID id, UUID itemId) {
        return repository.findResponseItem(id, itemId).orElseThrow(() -> new NotFound("Response item not found."));
    }

    List<ResponseItem> responseItems(UUID id, int offset, int limit) {
        get(id);
        return repository.responseItems(id, offset, limit);
    }

    Optional<CommanderRecommendation> evaluateCommanderRecommendation(UUID id) {
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            var existing = repository.findCommanderRecommendation(id);
            if (existing.isPresent()) {
                return existing;
            }
            requireOpen(locked, "Only open incidents can receive a commander recommendation.");
            var evidence = repository.commanderEvidence(locked);
            var reason = evidence.recommendationReason();
            if (reason.isEmpty()) {
                return Optional.empty();
            }
            repository.insertCommanderRecommendation(id, evidence, reason.get());
            repository.record(id, EventType.COMMANDER_RECOMMENDED, null);
            return Optional.of(commanderRecommendation(id));
        });
    }

    CommanderRecommendation commanderRecommendation(UUID id) {
        return repository.findCommanderRecommendation(id)
                .orElseThrow(() -> new NotFound("Commander recommendation not found."));
    }

    CommanderRecommendation decideCommanderRecommendation(UUID id, CommanderRecommendation.Decision decision) {
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            var recommendation = commanderRecommendation(id);
            if (recommendation.decision() == decision) {
                return recommendation;
            }
            if (recommendation.decision() != null) {
                throw new Conflict("A decision has already been recorded for this commander recommendation.");
            }
            requireOpen(locked, "Only open incidents can decide a commander recommendation.");
            repository.decideCommanderRecommendation(id, decision);
            var event = decision == CommanderRecommendation.Decision.APPROVED
                    ? EventType.COMMANDER_RECOMMENDATION_APPROVED : EventType.COMMANDER_RECOMMENDATION_DISMISSED;
            repository.record(id, event, null);
            if (decision == CommanderRecommendation.Decision.APPROVED) {
                repository.enqueueCommanderNotification(id);
            }
            return commanderRecommendation(id);
        });
    }

    Incident resolve(UUID id) {
        return transaction.execute(status -> {
            Incident locked = repository.find(id, true).orElseThrow(NotFound::new);
            if (locked.status() == Status.RESOLVED) {
                return locked;
            }
            repository.resolve(id);
            repository.record(id, EventType.RESOLVED, null);
            return get(id);
        });
    }

    Incident get(UUID id) {
        return repository.find(id, false).orElseThrow(NotFound::new);
    }

    List<Incident> recent(int limit) {
        return repository.recent(limit);
    }

    List<AlertReference> linkedAlerts(UUID id, int offset, int limit) {
        get(id);
        return repository.linkedAlerts(id, offset, limit);
    }

    List<TimelineEntry> timeline(UUID id, long after, int limit) {
        get(id);
        return repository.timeline(id, after, limit);
    }

    private Incident match(Incident current, Creation input) {
        if (!input.matches(current)) {
            throw new Conflict("This idempotency key already exists with different incident details.");
        }
        return current;
    }

    private void requireOwner(UUID id, UUID owner) {
        if (!id.equals(owner)) {
            throw new Conflict("The alert episode is already linked to another incident.");
        }
    }

    private void requireOpen(Incident incident) {
        requireOpen(incident, "New alerts can only be linked to open incidents.");
    }

    private void requireOpen(Incident incident, String detail) {
        if (incident.status() != Status.OPEN) {
            throw new Conflict(detail);
        }
    }

    static class InvalidRequest extends RuntimeException {}
    static class NotFound extends RuntimeException {
        NotFound() {
            this("Incident not found.");
        }

        NotFound(String detail) {
            super(detail);
        }
    }

    static class Conflict extends RuntimeException {
        Conflict(String detail) {
            super(detail);
        }
    }
}
