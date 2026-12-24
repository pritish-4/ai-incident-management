package com.incidentlab.notifications;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.regex.Pattern;

record NotificationEvent(String id, Type type, String reference, String alertStart, String occurredAt) {
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    enum Type { ALERT_FIRING, COMMANDER_RECOMMENDATION_APPROVED }

    static NotificationEvent parse(byte[] key, JsonNode data) {
        if (data == null || !data.isObject()) {
            throw new IllegalArgumentException();
        }
        String id = text(data, "eventId");
        Type type = Type.valueOf(text(data, "eventType"));
        String occurredAt = instant(data, "occurredAt");
        if (!Arrays.equals(key, id.getBytes(StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException();
        }
        return switch (type) {
            case ALERT_FIRING -> {
                String fingerprint = text(data, "fingerprint");
                if (data.size() != 5 || !id.matches("alert-service:[1-9][0-9]{0,18}")
                        || !fingerprint.matches("[0-9a-f]{16}")) {
                    throw new IllegalArgumentException();
                }
                yield new NotificationEvent(id, type, fingerprint, instant(data, "startsAt"), occurredAt);
            }
            case COMMANDER_RECOMMENDATION_APPROVED -> {
                String incidentId = text(data, "incidentId");
                if (data.size() != 4 || !id.matches("incident-service:[1-9][0-9]{0,18}")
                        || !UUID.matcher(incidentId).matches()) {
                    throw new IllegalArgumentException();
                }
                yield new NotificationEvent(id, type, incidentId, null, occurredAt);
            }
        };
    }

    private static String text(JsonNode data, String field) {
        JsonNode value = data.path(field);
        if (!value.isTextual() || value.textValue().length() > 40) {
            throw new IllegalArgumentException();
        }
        return value.textValue();
    }

    private static String instant(JsonNode data, String field) {
        String value = text(data, field);
        return Instant.parse(value).toString();
    }
}
