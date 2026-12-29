package com.incidentlab.incidents;

import com.incidentlab.incidents.Incident.Creation;
import com.incidentlab.incidents.Incident.Severity;
import com.incidentlab.incidents.Incident.TimelineEntry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
class IncidentController {
    private final IncidentService incidents;
    private final InvestigationAgent investigation;

    IncidentController(IncidentService incidents, InvestigationAgent investigation) {
        this.incidents = incidents;
        this.investigation = investigation;
    }

    @PostMapping("/incidents")
    ResponseEntity<Incident> create(@RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Request request) {
        AlertReference alert = request.alert() == null ? null
                : AlertReference.parse(request.alert().fingerprint(), request.alert().startsAt());
        var incident = incidents.create(key, new Creation(request.title().strip(), request.severity(), alert));
        return ResponseEntity.created(URI.create("/incidents/" + incident.incidentId()))
                .cacheControl(CacheControl.noStore()).body(incident);
    }

    @GetMapping("/incidents")
    ResponseEntity<List<Incident>> recent(@RequestParam(defaultValue = "50") int limit) {
        checkLimit(limit);
        return response(incidents.recent(limit));
    }

    @GetMapping("/incidents/{incidentId}")
    ResponseEntity<Incident> get(@PathVariable UUID incidentId) {
        return response(incidents.get(incidentId));
    }

    @PostMapping("/incidents/{incidentId}/investigation")
    ResponseEntity<InvestigationAgent.Report> investigate(@PathVariable UUID incidentId) {
        return response(investigation.investigate(incidentId));
    }

    @ExceptionHandler(InvestigationAgent.Unavailable.class)
    ProblemDetail investigationUnavailable(InvestigationAgent.Unavailable unavailable) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, unavailable.getMessage());
    }

    @GetMapping("/incidents/{incidentId}/alerts")
    ResponseEntity<List<AlertReference>> linkedAlerts(@PathVariable UUID incidentId,
                                                       @RequestParam(defaultValue = "0") int offset,
                                                       @RequestParam(defaultValue = "50") int limit) {
        checkLimit(limit);
        if (offset < 0) {
            throw new IncidentService.InvalidRequest();
        }
        return response(incidents.linkedAlerts(incidentId, offset, limit));
    }

    @PutMapping("/incidents/{incidentId}/alerts/{fingerprint}")
    ResponseEntity<AlertReference> link(@PathVariable UUID incidentId, @PathVariable String fingerprint,
                                        @RequestParam String startsAt) {
        return response(incidents.link(incidentId, AlertReference.parse(fingerprint, startsAt)));
    }

    @PutMapping("/incidents/{incidentId}/assignment")
    ResponseEntity<Incident> assign(@PathVariable UUID incidentId, @Valid @RequestBody Assignment request) {
        return response(incidents.assign(incidentId, request.team()));
    }

    @PutMapping("/incidents/{incidentId}/impact")
    ResponseEntity<Incident> updateImpact(@PathVariable UUID incidentId, @Valid @RequestBody Impact request) {
        return response(incidents.updateImpact(incidentId, request.summary().strip()));
    }

    @PutMapping("/incidents/{incidentId}/response-items/{itemId}")
    ResponseEntity<ResponseItem> addResponseItem(@PathVariable UUID incidentId, @PathVariable UUID itemId,
                                                  @Valid @RequestBody ResponseRequest request) {
        return response(incidents.addResponseItem(incidentId, itemId, request.kind(), request.summary().strip()));
    }

    @GetMapping("/incidents/{incidentId}/response-items")
    ResponseEntity<List<ResponseItem>> responseItems(@PathVariable UUID incidentId,
                                                      @RequestParam(defaultValue = "0") int offset,
                                                      @RequestParam(defaultValue = "50") int limit) {
        checkLimit(limit);
        if (offset < 0) {
            throw new IncidentService.InvalidRequest();
        }
        return response(incidents.responseItems(incidentId, offset, limit));
    }

    @GetMapping("/incidents/{incidentId}/response-items/{itemId}")
    ResponseEntity<ResponseItem> responseItem(@PathVariable UUID incidentId, @PathVariable UUID itemId) {
        return response(incidents.responseItem(incidentId, itemId));
    }

    @PutMapping("/incidents/{incidentId}/response-items/{itemId}/status")
    ResponseEntity<ResponseItem> updateResponseStatus(@PathVariable UUID incidentId, @PathVariable UUID itemId,
                                                       @Valid @RequestBody ResponseStatus request) {
        return response(incidents.updateResponseStatus(incidentId, itemId, request.status()));
    }

    @GetMapping("/incidents/{incidentId}/commander-recommendation")
    ResponseEntity<CommanderRecommendation> commanderRecommendation(@PathVariable UUID incidentId) {
        return response(incidents.commanderRecommendation(incidentId));
    }

    @PutMapping("/incidents/{incidentId}/commander-recommendation")
    ResponseEntity<CommanderRecommendation> evaluateCommanderRecommendation(@PathVariable UUID incidentId) {
        return incidents.evaluateCommanderRecommendation(incidentId).map(this::response)
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    @PutMapping("/incidents/{incidentId}/commander-recommendation/decision")
    ResponseEntity<CommanderRecommendation> decideCommanderRecommendation(@PathVariable UUID incidentId,
                                                                           @Valid @RequestBody CommanderDecision request) {
        return response(incidents.decideCommanderRecommendation(incidentId, request.decision()));
    }

    @PutMapping("/incidents/{incidentId}/resolution")
    ResponseEntity<Incident> resolve(@PathVariable UUID incidentId) {
        return response(incidents.resolve(incidentId));
    }

    @GetMapping("/incidents/{incidentId}/timeline")
    ResponseEntity<List<TimelineEntry>> timeline(@PathVariable UUID incidentId,
                                                 @RequestParam(defaultValue = "0") long after,
                                                 @RequestParam(defaultValue = "50") int limit) {
        checkLimit(limit);
        if (after < 0) {
            throw new IncidentService.InvalidRequest();
        }
        return response(incidents.timeline(incidentId, after, limit));
    }

    @ExceptionHandler({IncidentService.InvalidRequest.class, HttpMessageNotReadableException.class,
            MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            MissingRequestHeaderException.class, MissingServletRequestParameterException.class})
    ProblemDetail invalid() {
        return problem(HttpStatus.BAD_REQUEST, "Invalid incident request.");
    }

    @ExceptionHandler(IncidentService.NotFound.class)
    ProblemDetail notFound(IncidentService.NotFound missing) {
        return problem(HttpStatus.NOT_FOUND, missing.getMessage());
    }

    @ExceptionHandler(IncidentService.Conflict.class)
    ProblemDetail conflict(IncidentService.Conflict conflict) {
        return problem(HttpStatus.CONFLICT, conflict.getMessage());
    }

    @ExceptionHandler(AlertClient.Unavailable.class)
    ProblemDetail alertUnavailable() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Alert Service is unavailable.");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ProblemDetail storageUnavailable() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Incident storage is unavailable.");
    }

    private void checkLimit(int limit) {
        if (limit < 1 || limit > 100) {
            throw new IncidentService.InvalidRequest();
        }
    }

    private <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private ProblemDetail problem(HttpStatus status, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setInstance(URI.create("/incidents"));
        return problem;
    }

    record Request(@NotBlank @Size(max = 120) String title, @NotNull Severity severity, AlertInput alert) {}

    record AlertInput(String fingerprint, String startsAt) {}

    record Assignment(@NotBlank @Size(max = 64) @Pattern(regexp = "[a-z0-9]++(?:-[a-z0-9]++)*+") String team) {}

    record Impact(@NotBlank @Size(max = 500) String summary) {}

    record ResponseRequest(@NotNull ResponseItem.Kind kind, @NotBlank @Size(max = 500) String summary) {}

    record ResponseStatus(@NotNull ResponseItem.Status status) {}

    record CommanderDecision(@NotNull CommanderRecommendation.Decision decision) {}
}
