package com.incidentlab.incidents;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.util.DefaultUriBuilderFactory;

@Component
class AlertClient {
    private final BoundedHttp http = new BoundedHttp(false);
    private final DefaultUriBuilderFactory urls;
    private final ObjectMapper json;

    AlertClient(ObjectMapper json, @Value("${incidents.alerts-url}") String baseUrl) {
        this.json = json;
        urls = new DefaultUriBuilderFactory(trustedEndpoint(baseUrl).toString());
    }

    private static URI trustedEndpoint(String baseUrl) {
        URI endpoint;
        try {
            endpoint = new URI(baseUrl);
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException("Invalid Alert Service URL.");
        }
        String host = endpoint.getHost();
        boolean loopback = "127.0.0.1".equals(host) || "[::1]".equals(host) || "localhost".equalsIgnoreCase(host);
        boolean supportedScheme = "https".equalsIgnoreCase(endpoint.getScheme())
                || (loopback && "http".equalsIgnoreCase(endpoint.getScheme()));
        if (host == null || !supportedScheme || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("Use HTTPS or a loopback HTTP URL for the Alert Service.");
        }
        return endpoint;
    }

    void requireAcknowledged(AlertReference reference) {
        Reply reply = episode(reference);
        if (reply == null) {
            throw new IncidentService.Conflict("The alert episode was not found.");
        }
        if (reply.triage() == null || reply.triage().status() == null) {
            throw new Unavailable();
        }
        if (!"ACKNOWLEDGED".equals(reply.triage().status())) {
            throw new IncidentService.Conflict("The alert must be acknowledged before linking it.");
        }
    }

    Reply episode(AlertReference reference) {
        Reply reply;
        var uri = urls.builder().path("/alerts/{fingerprint}").queryParam("startsAt", "{startsAt}")
                .build(reference.fingerprint(), reference.startsAt());
        var request = HttpRequest.newBuilder(uri).GET();
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken jwt) {
            request.header("Authorization", "Bearer " + jwt.getToken().getTokenValue());
        }
        try {
            var response = http.send(request.build(), Duration.ofSeconds(2));
            if (response.status() == 404) {
                return null;
            }
            if (!response.successful()) {
                throw new Unavailable();
            }
            reply = json.readValue(response.body(), Reply.class);
        } catch (BoundedHttp.Unavailable | IOException unavailable) {
            throw new Unavailable();
        }
        if (reply == null || !reference.fingerprint().equals(reply.fingerprint())
                || !reference.startsAt().equals(reply.startsAt())) {
            throw new Unavailable();
        }
        return reply;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Reply(String fingerprint, Instant startsAt, Triage triage, String alertName, String service, String status) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Triage(String status) {}

    static class Unavailable extends RuntimeException {}
}
