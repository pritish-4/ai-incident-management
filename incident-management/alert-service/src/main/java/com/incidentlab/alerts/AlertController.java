package com.incidentlab.alerts;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import java.io.IOException;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
class AlertController {
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{16}");
    private final AlertService alerts;
    private final Validator validator;
    private final ObjectReader reader;

    AlertController(AlertService alerts, Validator validator, ObjectMapper mapper) {
        this.alerts = alerts;
        this.validator = validator;
        this.reader = mapper.readerFor(AlertmanagerPayload.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    @PostMapping(path = "/webhooks/alertmanager", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> receive(HttpServletRequest request) {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new BodyTooLarge();
        }
        AlertmanagerPayload payload;
        try {
            byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                throw new BodyTooLarge();
            }
            payload = reader.readValue(body);
        } catch (IOException invalid) {
            throw new InvalidRequest();
        }
        if (payload == null || !validator.validate(payload).isEmpty()) {
            throw new InvalidRequest();
        }
        var episodes = payload.alerts().stream().map(this::episode).toList();
        alerts.receive(episodes);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/alerts")
    ResponseEntity<List<AlertEpisode>> recent(@RequestParam(required = false) AlertEpisode.Status status,
                                             @RequestParam(required = false) AlertTriage.Status triageStatus,
                                             @RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > 100) {
            throw new InvalidRequest();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(alerts.recent(status, triageStatus, limit));
    }

    @GetMapping("/alerts/{fingerprint}")
    ResponseEntity<AlertEpisode> get(@PathVariable String fingerprint, @RequestParam String startsAt) {
        return respond(alerts.get(fingerprint(fingerprint), timestamp(startsAt)));
    }

    @PutMapping("/alerts/{fingerprint}/acknowledgement")
    ResponseEntity<AlertEpisode> acknowledge(@PathVariable String fingerprint, @RequestParam String startsAt) {
        return respond(alerts.acknowledge(fingerprint(fingerprint), timestamp(startsAt)));
    }

    @PutMapping("/alerts/{fingerprint}/dismissal")
    ResponseEntity<AlertEpisode> dismiss(@PathVariable String fingerprint, @RequestParam String startsAt,
                                         @RequestParam AlertTriage.DismissalReason reason) {
        return respond(alerts.dismiss(fingerprint(fingerprint), timestamp(startsAt), reason));
    }

    private ResponseEntity<AlertEpisode> respond(AlertEpisode alert) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(alert);
    }

    private String fingerprint(String value) {
        if (!FINGERPRINT.matcher(value).matches()) {
            throw new InvalidRequest();
        }
        return value;
    }

    private AlertEpisode episode(AlertmanagerPayload.Notification notification) {
        Instant start = timestamp(notification.startsAt());
        boolean resolved = "resolved".equals(notification.status());
        if (resolved && notification.endsAt() == null) {
            throw new InvalidRequest();
        }
        Instant end = resolved ? timestamp(notification.endsAt()) : null;
        if (end != null && end.isBefore(start)) {
            throw new InvalidRequest();
        }
        var labels = notification.labels();
        return new AlertEpisode(notification.fingerprint(), start, labels.name(), labels.service(), labels.severity(),
                resolved ? AlertEpisode.Status.RESOLVED : AlertEpisode.Status.FIRING, end, AlertTriage.NEW);
    }

    private Instant timestamp(String value) {
        if (value.length() > 35) {
            throw new InvalidRequest();
        }
        try {
            Instant time = OffsetDateTime.parse(value).toInstant();
            int year = time.atOffset(ZoneOffset.UTC).getYear();
            if (year >= 1 && year <= 9999) {
                return time;
            }
        } catch (DateTimeException invalid) {
            throw new InvalidRequest();
        }
        throw new InvalidRequest();
    }

    @ExceptionHandler({InvalidRequest.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    ProblemDetail invalidRequest() {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid alert request.");
        problem.setInstance(URI.create("/alerts"));
        return problem;
    }

    @ExceptionHandler(AlertService.NotFound.class)
    ProblemDetail notFound() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Alert episode not found.");
    }

    @ExceptionHandler(AlertService.TriageConflict.class)
    ProblemDetail triageConflict(AlertService.TriageConflict failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, failure.getMessage());
    }

    @ExceptionHandler(BodyTooLarge.class)
    ProblemDetail bodyTooLarge() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.PAYLOAD_TOO_LARGE, "Alert notification is too large.");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ProblemDetail unavailable() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Alert storage is unavailable.");
    }

    static class InvalidRequest extends RuntimeException {}
    static class BodyTooLarge extends RuntimeException {}
}
