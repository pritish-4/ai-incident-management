# Implementation and security review

Follow this workflow for tasks that generate or change code, including changes to dependencies, application configuration, CI, or deployment files. For code delivered only in chat, give the reviewer the draft and the relevant project context before sending the final code.

## 1. Implement and verify

- The main Codex agent owns implementation and fixes. Identify any existing user changes before editing, preserve them, and keep the patch focused on the task.
- Run the relevant project tests and checks. Record which checks ran, whether they passed, and any checks that were skipped or blocked.
- The inventory service is a Java 21 Maven project under `incident-management/inventory-service`. Run `mvn test` from that directory when applicable. Its reservation integration test requires the dedicated MySQL test schema and the environment variables documented in the service README. Report the test as skipped if its prerequisites are unavailable. Keep credentials out of files, logs, and review findings.

## 2. Delegate security review

- After implementation and its initial checks, spawn a separate security-review subagent. Use a built-in Codex subagent for this role. Give it the task requirements, the task-owned diff (including new files), and any relevant verification results. Ask it to inspect the changed code and any surrounding code needed to verify a finding. Wait for its findings before finalizing.
- The reviewer leaves files untouched and reports findings based on code inspection. Check authorization and resource ownership, unsafe handling of untrusted input, secrets and sensitive data in storage or logs, dependency and configuration risks, and security-sensitive error paths as applicable.
- For inventory changes, check transaction boundaries, concurrent reservations, and idempotency. For AI features, check how untrusted prompts, retrieved content, and model output cross trust boundaries. Check tool permissions, approval for sensitive actions, and exposure of private data in prompts, traces, retrieval results, or tool responses where relevant.
- For each finding, give its severity, file and line, observed behavior, impact, and a suggested fix. Flag uncertainty explicitly. If there are no findings, summarize the scope reviewed and any gaps.

## 3. Fix and report

- Address confirmed findings within the task scope, rerun the affected checks, and ask the reviewer to inspect the updated diff before finalizing. Report any remaining findings with their severity and why they remain open.
- Summarize what changed, which verification checks ran, and the result of the separate review. If subagents are unavailable, perform a security pass yourself and state that a separate review could not run.
