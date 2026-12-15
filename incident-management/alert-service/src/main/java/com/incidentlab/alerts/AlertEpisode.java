package com.incidentlab.alerts;

import java.time.Instant;

record AlertEpisode(String fingerprint, Instant startsAt, String alertName, String service, String severity,
                    Status status, Instant resolvedAt) {
    enum Status { FIRING, RESOLVED }
}
