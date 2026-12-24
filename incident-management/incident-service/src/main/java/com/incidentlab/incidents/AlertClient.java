package com.incidentlab.incidents;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class AlertClient {
    private final RestClient alerts;

    AlertClient(RestClient.Builder builder, @Value("${incidents.alerts-url}") String baseUrl) {
        var endpoint = trustedEndpoint(baseUrl);
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(Duration.ofSeconds(2));
        alerts = builder.baseUrl(endpoint.toString()).requestFactory(requests)
                .requestInterceptor((request, body, execution) -> {
                    if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken jwt) {
                        request.getHeaders().setBearerAuth(jwt.getToken().getTokenValue());
                    }
                    return execution.execute(request, body);
                }).build();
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
        Reply reply;
        try {
            var response = alerts.get().uri(uri -> uri.path("/alerts/{fingerprint}")
                            .queryParam("startsAt", reference.startsAt()).build(reference.fingerprint()))
                    .retrieve().toEntity(Reply.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new Unavailable();
            }
            reply = response.getBody();
        } catch (HttpClientErrorException.NotFound notFound) {
            throw new IncidentService.Conflict("The alert episode was not found.");
        } catch (RestClientException unavailable) {
            throw new Unavailable();
        }
        if (reply == null || !reference.fingerprint().equals(reply.fingerprint())
                || !reference.startsAt().equals(reply.startsAt()) || reply.triage() == null
                || reply.triage().status() == null) {
            throw new Unavailable();
        }
        if (!"ACKNOWLEDGED".equals(reply.triage().status())) {
            throw new IncidentService.Conflict("The alert must be acknowledged before linking it.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Reply(String fingerprint, Instant startsAt, Triage triage) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Triage(String status) {}

    static class Unavailable extends RuntimeException {}
}
