package com.incidentlab.incidents;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodySubscribers;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

class BoundedHttp {
    private static final int MAX_BYTES = 64 * 1024;
    private final HttpClient client;

    BoundedHttp(boolean loopbackOnly) {
        var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
                .followRedirects(HttpClient.Redirect.NEVER);
        if (loopbackOnly) {
            builder.proxy(HttpClient.Builder.NO_PROXY);
        }
        client = builder.build();
    }

    Reply send(HttpRequest request, Duration deadline) {
        var body = new ByteArrayOutputStream();
        var pending = client.sendAsync(request, response -> BodySubscribers.ofByteArrayConsumer(chunk ->
                chunk.ifPresent(bytes -> {
                    if (bytes.length > MAX_BYTES - body.size()) {
                        throw new Unavailable();
                    }
                    body.writeBytes(bytes);
                })));
        try {
            int status = pending.get(deadline.toMillis(), TimeUnit.MILLISECONDS).statusCode();
            return new Reply(status, body.toByteArray());
        } catch (TimeoutException timeout) {
            pending.cancel(true);
            throw new Unavailable();
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new Unavailable();
        } catch (ExecutionException failed) {
            throw new Unavailable();
        }
    }

    record Reply(int status, byte[] body) {
        boolean successful() {
            return status >= 200 && status < 300;
        }
    }

    static class Unavailable extends RuntimeException {}
}
