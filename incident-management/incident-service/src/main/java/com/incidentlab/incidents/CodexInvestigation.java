package com.incidentlab.incidents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class CodexInvestigation {
    private static final Duration DEADLINE = Duration.ofSeconds(60);
    private static final int MAX_PROMPT_BYTES = 16 * 1024;
    private static final int MAX_REPLY_BYTES = 1024;
    private static final Set<String> RUNTIME_ENV = Set.of(
            "SYSTEMROOT", "SYSTEMDRIVE", "WINDIR", "OS", "USERPROFILE", "USERNAME", "HOMEDRIVE", "HOMEPATH",
            "APPDATA", "LOCALAPPDATA", "PROGRAMDATA", "TEMP", "TMP", "HOME", "LANG");
    private static final String SELECTION_SCHEMA = """
            {"type":"object","properties":{"selection":{"type":"string"}},
             "required":["selection"],"additionalProperties":false}
            """;

    private final String executable;
    private final String home;

    CodexInvestigation(@Value("${incidents.investigation.codex-executable}") String executable,
                       @Value("${incidents.investigation.codex-home}") String home) {
        this.executable = executable.strip();
        this.home = home.strip();
    }

    boolean configured() {
        return !executable.isEmpty();
    }

    String choose(String prompt) throws IOException {
        byte[] input = prompt.getBytes(StandardCharsets.UTF_8);
        if (input.length > MAX_PROMPT_BYTES) {
            throw new IOException("Investigation prompt exceeds the Codex input limit.");
        }
        Path binary;
        Path codexHome;
        try {
            binary = Path.of(executable);
            codexHome = Path.of(home);
        } catch (InvalidPathException invalid) {
            throw new IOException("Invalid Codex configuration.");
        }
        if (!binary.isAbsolute() || binary.getFileName() == null
                || !"codex.exe".equalsIgnoreCase(binary.getFileName().toString())
                || !Files.isRegularFile(binary) || !codexHome.isAbsolute() || !Files.isDirectory(codexHome)) {
            throw new IOException("Codex requires the native Windows executable and a dedicated home directory.");
        }
        if (!Files.notExists(codexHome.resolve("AGENTS.md"), LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(codexHome.resolve("AGENTS.override.md"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The dedicated Codex home must not contain agent instructions.");
        }
        Path work = Files.createTempDirectory("incident-codex-");
        Path schema = work.resolve("selection.json");
        try {
            Files.writeString(schema, SELECTION_SCHEMA);
            return run(command(binary, codexHome, work, schema), input, DEADLINE);
        } finally {
            Files.deleteIfExists(schema);
            Files.deleteIfExists(work);
        }
    }

    static ProcessBuilder command(Path binary, Path codexHome, Path work, Path schema) {
        var builder = new ProcessBuilder(binary.toString(), "exec", "-c", "approval_policy=\"never\"",
                "-c", "project_doc_max_bytes=0",
                "--ignore-user-config", "--ephemeral", "--skip-git-repo-check", "--sandbox", "read-only",
                "--web-search", "disabled", "--no-subagents", "--disable", "shell_tool",
                "--disable", "multi_agent", "--disable", "multi_agent_v2", "--disable", "apps",
                "--disable", "plugins", "--disable", "goals", "--disable", "hooks",
                "--disable", "memories", "--disable", "external_agent_memory_import",
                "-c", "mcp_servers={}", "--output-schema", schema.toString(), "-")
                .directory(work.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var environment = builder.environment();
        environment.keySet().removeIf(key -> !RUNTIME_ENV.contains(key.toUpperCase(Locale.ROOT)));
        environment.put("CODEX_HOME", codexHome.toString());
        return builder;
    }

    static String run(ProcessBuilder builder, byte[] prompt, Duration timeout) throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        Process child = builder.start();
        var io = new FutureTask<>(() -> {
            try (var input = child.getOutputStream()) {
                input.write(prompt);
            }
            try (var output = child.getInputStream()) {
                return output.readNBytes(MAX_REPLY_BYTES + 1);
            }
        });
        Thread bridge = Thread.startVirtualThread(io);
        Set<ProcessHandle> descendants = new HashSet<>();
        try {
            while (child.isAlive() && remaining(deadline) > 0) {
                child.descendants().filter(ProcessHandle::isAlive).forEach(descendants::add);
                if (io.isDone() && io.get().length > MAX_REPLY_BYTES) {
                    throw new IOException("Codex exceeded the output limit.");
                }
                child.waitFor(Math.min(remaining(deadline), TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
            }
            byte[] reply = io.get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (reply.length == 0 || reply.length > MAX_REPLY_BYTES || child.isAlive() || child.exitValue() != 0) {
                throw new IOException("Codex did not return a usable response.");
            }
            return new String(reply, StandardCharsets.UTF_8);
        } catch (ExecutionException | TimeoutException failed) {
            throw new IOException("Codex did not complete its response.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Codex investigation was interrupted.");
        } finally {
            if (child.isAlive()) {
                child.descendants().forEach(descendants::add);
                child.destroyForcibly();
            }
            descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
            io.cancel(true);
            try {
                child.waitFor(1, TimeUnit.SECONDS);
                bridge.join(Duration.ofMillis(250));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static long remaining(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }
}
