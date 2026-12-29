package com.incidentlab.incidents;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

@Component
class InvestigationSources {
    private static final String OLDEST = "checkout_orders_pending_oldest_seconds";
    private static final String PENDING = "checkout_orders_pending";
    private static final String QUERY = "{__name__=~\"" + OLDEST + "|" + PENDING + "\",job=\"orders\"}";
    private static final String INSTRUCTIONS = """
            Select the best supported investigation option from the supplied options. Use only the
            supplied observations. Prefer direct measurements over alerts alone and prefer current
            conditions over historical symptoms. If several options remain, select the one most
            directly supported by the Orders evidence. Never infer that Payments caused the issue.
            Reply with exactly one JSON field called "selection", containing the option ID.
            """;

    private final BoundedHttp loopback = new BoundedHttp(true);
    private final ObjectMapper json;
    private final ObjectReader metricsJson;
    private final ObjectReader selectionJson;
    private final CodexInvestigation codex;
    private final String model;
    private final int ollamaPort;
    private final int prometheusPort;

    InvestigationSources(ObjectMapper json, @Value("${incidents.investigation.model}") String model,
                         @Value("${incidents.investigation.ollama-port}") int ollamaPort,
                         @Value("${incidents.investigation.prometheus-port}") int prometheusPort,
                         CodexInvestigation codex) {
        this.json = json;
        metricsJson = json.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        selectionJson = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.codex = codex;
        this.model = model.strip();
        this.ollamaPort = ollamaPort;
        this.prometheusPort = prometheusPort;
    }

    boolean enabled() {
        return codex.configured() || !model.isEmpty();
    }

    List<Metric> checkoutMetrics(Instant at) {
        var uri = UriComponentsBuilder.fromUriString("http://127.0.0.1:" + prometheusPort)
                .path("/api/v1/query").queryParam("query", "{query}")
                .queryParam("time", "{at}").queryParam("timeout", "1s")
                .encode().buildAndExpand(QUERY, at.toString()).toUri();
        try {
            var response = loopback.send(HttpRequest.newBuilder(uri).GET().build(), Duration.ofSeconds(2));
            var result = metricsJson.readTree(payload(response));
            if (!"success".equals(result.path("status").asText()) || result.path("warnings").size() > 0) {
                return List.of();
            }
            return readMetrics(result.path("data"), at);
        } catch (BoundedHttp.Unavailable | IOException | Unavailable ignored) {
            return List.of();
        }
    }

    private List<Metric> readMetrics(JsonNode data, Instant at) {
        var rows = data.path("result");
        if (!"vector".equals(data.path("resultType").asText()) || !rows.isArray() || rows.size() > 2) {
            return List.of();
        }
        var evaluationTime = BigDecimal.valueOf(at.toEpochMilli(), 3);
        List<Metric> metrics = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        ObjectNode target = null;
        for (var row : rows) {
            if (!(row.path("metric") instanceof ObjectNode labels) || labels.path("instance").asText().isBlank()
                    || labels.properties().stream().anyMatch(label -> !label.getValue().isTextual())) {
                return List.of();
            }
            String name = labels.path("__name__").asText();
            if ((!OLDEST.equals(name) && !PENDING.equals(name))
                    || !"orders".equals(labels.path("job").asText()) || !seen.add(name)) {
                return List.of();
            }
            var currentTarget = labels.deepCopy();
            currentTarget.remove("__name__");
            if (target != null && !target.equals(currentTarget)) {
                return List.of();
            }
            target = currentTarget;
            var sample = row.path("value");
            if (!sample.isArray() || sample.size() != 2 || !sample.get(0).isNumber()
                    || !Double.isFinite(sample.get(0).doubleValue())
                    || sample.get(0).decimalValue().compareTo(evaluationTime) != 0
                    || !sample.get(1).isTextual()) {
                continue;
            }
            String raw = sample.get(1).textValue();
            if (raw.length() > 32 || !raw.matches("[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]{1,3})?")) {
                continue;
            }
            metrics.add(new Metric(name, new BigDecimal(raw)));
        }
        return List.copyOf(metrics);
    }

    String choose(InvestigationAgent.Prompt prompt) {
        try {
            String answer = codex.configured() ? chooseWithCodex(prompt) : chooseWithOllama(json.writeValueAsString(prompt));
            var choice = selectionJson.readTree(answer);
            if (choice == null || !choice.isObject() || choice.size() != 1 || !choice.path("selection").isTextual()) {
                throw new Unavailable();
            }
            return choice.path("selection").textValue();
        } catch (BoundedHttp.Unavailable | IOException invalid) {
            throw new Unavailable();
        }
    }

    private String chooseWithCodex(InvestigationAgent.Prompt prompt) throws IOException {
        var observations = prompt.observations().stream().map(InvestigationAgent.Observation::observation).toList();
        var options = prompt.options().stream().map(option -> new HostedOption(option.id(), option.hypothesis())).toList();
        var input = new HostedPrompt(observations, options);
        return codex.choose(INSTRUCTIONS + "\nEvidence and options:\n" + json.writeValueAsString(input));
    }

    private String chooseWithOllama(String evidence) throws IOException {
        var body = new ChatRequest(model, false, "json", List.of(
                new Message("system", INSTRUCTIONS), new Message("user", evidence)), new Options(0, 128));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ollamaPort + "/api/chat"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        var reply = json.readTree(payload(loopback.send(request, Duration.ofSeconds(25))));
        var content = reply.path("message").path("content");
        if (!reply.path("done").asBoolean() || !content.isTextual() || content.textValue().length() > 256) {
            throw new Unavailable();
        }
        return content.textValue();
    }

    private static byte[] payload(BoundedHttp.Reply response) {
        if (!response.successful() || response.body().length == 0) {
            throw new Unavailable();
        }
        return response.body();
    }

    record Metric(String name, BigDecimal value) {
        boolean oldestPending() {
            return OLDEST.equals(name);
        }
    }

    private record ChatRequest(String model, boolean stream, String format, List<Message> messages, Options options) {}
    private record Message(String role, String content) {}
    private record Options(int temperature, int num_predict) {}
    private record HostedPrompt(List<String> observations, List<HostedOption> options) {}
    private record HostedOption(String id, String hypothesis) {}

    static class Unavailable extends RuntimeException {}
}
