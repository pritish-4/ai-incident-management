package com.incidentlab.incidents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CodexInvestigationTest {
    static final byte[] INPUT = "synthetic evidence".getBytes(StandardCharsets.UTF_8);

    @Test
    void constrainsCliInvocationAndUsesDedicatedHome(@TempDir Path directory) {
        Path executable = directory.resolve("codex.exe");
        Path schema = directory.resolve("selection.json");
        var builder = CodexInvestigation.command(executable, directory, directory, schema);

        assertThat(builder.command()).startsWith(executable.toString(), "exec", "-c", "approval_policy=\"never\"")
                .contains("--ephemeral", "--ignore-user-config", "--sandbox", "read-only", "--web-search",
                        "disabled", "--no-subagents", "shell_tool", "hooks", "project_doc_max_bytes=0",
                        "--output-schema", schema.toString())
                .endsWith("-");
        assertThat(builder.directory()).isEqualTo(directory.toFile());
        assertThat(builder.environment()).containsEntry("CODEX_HOME", directory.toString())
                .doesNotContainKeys("INCIDENTS_DB_PASSWORD", "OPENAI_API_KEY", "CODEX_ACCESS_TOKEN");
        assertThat(builder.redirectError()).isEqualTo(ProcessBuilder.Redirect.DISCARD);
    }

    @Test
    void rejectsAProfileWithGlobalAgentInstructions(@TempDir Path directory) throws IOException {
        Path binary = Files.createFile(directory.resolve("codex.exe"));
        Files.writeString(directory.resolve("AGENTS.override.md"), "Fixture instructions");
        var codex = new CodexInvestigation(binary.toString(), directory.toString());

        assertThatThrownBy(() -> codex.choose("synthetic evidence")).isInstanceOf(IOException.class)
                .hasMessageContaining("agent instructions");
    }

    @Test
    void sendsPromptThroughStdinAndReadsFinalStdout() throws Exception {
        assertThat(CodexInvestigation.run(fixture("echo"), INPUT, Duration.ofSeconds(10)))
                .isEqualTo("synthetic evidence");
    }

    @Test
    void rejectsOversizedAndFailedReplies() throws Exception {
        var oversized = fixture("oversized");
        var failed = fixture("failed");
        assertThatThrownBy(() -> CodexInvestigation.run(oversized, INPUT, Duration.ofSeconds(10)))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> CodexInvestigation.run(failed, INPUT, Duration.ofSeconds(10)))
                .isInstanceOf(IOException.class);
    }

    @Test
    void enforcesDeadlineWithAStalledProcess() throws Exception {
        var stalled = fixture("stall");
        long start = System.nanoTime();
        assertThatThrownBy(() -> CodexInvestigation.run(stalled, INPUT, Duration.ofMillis(500)))
                .isInstanceOf(IOException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void prefersConfiguredCodexAndValidatesTheSameSelectionContract() throws IOException {
        var captured = new AtomicReference<String>();
        var output = new AtomicReference<>("{\"selection\":\"STALL_REPORTED\"}");
        var codex = new CodexInvestigation("configured", "") {
            @Override
            String choose(String prompt) {
                captured.set(prompt);
                return output.get();
            }
        };
        var json = new ObjectMapper();
        var sources = new InvestigationSources(json, "also-configured", 1, 1, codex);
        var prompt = new InvestigationAgent.Prompt(Incident.Status.OPEN,
                List.of(new InvestigationAgent.Observation("alert-1", "Orders checkout stall"),
                        new InvestigationAgent.Observation("timeline-94", "IMPACT_UPDATED")),
                List.of(new InvestigationAgent.Option("STALL_REPORTED", "A checkout stall was reported.",
                        "Check the pending checkout step.", List.of("alert-1"))));

        assertThat(sources.enabled()).isTrue();
        assertThat(sources.choose(prompt)).isEqualTo("STALL_REPORTED");
        assertThat(captured.get()).contains("Orders checkout stall", "IMPACT_UPDATED", "STALL_REPORTED")
                .doesNotContain("alert-1", "timeline-94", "Check the pending checkout step.");
        var payload = json.readTree(captured.get().substring(captured.get().indexOf('{')));
        assertThat(payload.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder("observations", "options");
        assertThat(payload.path("options").get(0).properties()).extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("id", "hypothesis");
        output.set("{\"selection\":\"OTHER\",\"selection\":\"STALL_REPORTED\"}");
        assertThatThrownBy(() -> sources.choose(prompt)).isInstanceOf(InvestigationSources.Unavailable.class);
        output.set("{\"selection\":\"STALL_REPORTED\"} {}");
        assertThatThrownBy(() -> sources.choose(prompt)).isInstanceOf(InvestigationSources.Unavailable.class);
    }

    private static ProcessBuilder fixture(String mode) throws Exception {
        String name = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var bin = Path.of(System.getProperty("java.home"), "bin", name);
        var testClasses = Path.of(Fixture.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return new ProcessBuilder(bin.toString(), "-cp", testClasses.toString(), Fixture.class.getName(), mode)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            byte[] input = System.in.readAllBytes();
            switch (args[0]) {
                case "echo" -> System.out.write(input);
                case "oversized" -> System.out.print("x".repeat(2048));
                case "failed" -> {
                    System.out.print("{\"selection\":\"STALL_REPORTED\"}");
                    System.exit(1);
                }
                case "stall" -> Thread.sleep(15_000);
                default -> throw new IllegalArgumentException();
            }
        }
    }
}
