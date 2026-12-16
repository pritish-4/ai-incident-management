package com.incidentlab.incidents;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.regex.Pattern;

record AlertReference(String fingerprint, Instant startsAt) {
    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{16}");

    static AlertReference parse(String fingerprint, String startsAt) {
        if (fingerprint == null || !FINGERPRINT.matcher(fingerprint).matches()
                || startsAt == null || startsAt.length() > 35) {
            throw new IncidentService.InvalidRequest();
        }
        try {
            Instant instant = OffsetDateTime.parse(startsAt).toInstant();
            int year = instant.atOffset(ZoneOffset.UTC).getYear();
            if (year >= 1 && year <= 9999) {
                return new AlertReference(fingerprint, instant);
            }
        } catch (DateTimeException invalid) {
            throw new IncidentService.InvalidRequest();
        }
        throw new IncidentService.InvalidRequest();
    }
}
