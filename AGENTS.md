# Agent instructions – Trackunit backend case

## Goal and workflow

Implement the bulk configuration and revert case incrementally within the four-hour timebox. Read DESIGN.md and README.md before changes. The supplied case description takes precedence; ask the developer if requirements conflict or are ambiguous. Do not silently change agreed business decisions. The developer reviews each milestone before proceeding.

- Inspect existing files and actual gateway interfaces before coding. Do not change simulator behaviour or regenerate the project.
- Work only on the requested milestone. Explain the approach, files changed, tradeoffs, tests run and remaining risks. Ask before adding libraries or changing architecture.
- Prefer simple, idiomatic Java 21 and Spring Boot 3 code. Use existing Maven dependencies; explain any proposed new dependency. No Lombok, extra frameworks, external brokers or frontend by default.
- Keep commits small and descriptive; do not squash, rewrite history, push or commit without developer instruction. Never commit secrets, local database files, build output or macOS metadata.
- Run `./mvnw clean verify` (Windows: `.\mvnw.cmd clean verify`) after each milestone where feasible. Report actual results; never claim unrun tests passed. Keep README examples and AI-use notes aligned with actual work.

## Incremental revisions and learning

The developer has substantial C#/.NET experience and is refreshing Java and learning Spring. Understanding and owning the implementation is a goal alongside delivering the case.

- Before editing, propose one small, cohesive revision with its purpose, expected files and verification plan. Split larger milestones into independently understandable, preferably buildable revisions. Ask before expanding scope.
- Implement only the approved revision. Avoid unrelated refactoring, speculative abstractions and large multi-layer changes. Stop after the revision and wait for developer approval before continuing.
- Summarise what changed and why, the execution flow, important Java/Spring/JPA concepts introduced (with C#/.NET equivalents where helpful), actual verification results and remaining risks. Focus on new concepts rather than explaining every line.
- Leave the diff available for independent review. Do not commit or push without instruction. Address reviewer findings only after the developer approves them; do not treat reviewer suggestions as requirements.
- REVIEW.md defines a separate, read-only review workflow. Do not perform that role unless explicitly asked. Keep implementation and review within the overall timebox; prefer meaningful review checkpoints over unnecessary ceremony.

## Architecture and conventions

Application package `com.trackunit.devicemanagementcasechn`; supplied `com.trackunit.devicecase.gateway` remains unchanged. Thin GraphQL controllers, business services, repositories and explicit DTOs. Constructor injection; one simulator bean for both interfaces. Flyway migrations under `src/main/resources/db/migration`; Hibernate validates schema, not auto-creates it. Use enums as strings, UUIDs, UTC Instants and explicit transaction boundaries. Prefer readable names, small methods, focused tests and comments explaining non-obvious decisions. Avoid exposing JPA entities directly through the API. Avoid N+1 queries and unnecessary loading, without premature optimisation.

## Non-negotiable business rules

- Require X-Account-Id and scope every operation/query/revert to it. Validate device ownership before reading settings or dispatching. Do not disclose foreign device metadata.
- Validate global setting/value; partially accept valid devices, reject invalid individual devices; deduplicate serials. See DESIGN.md for model/range matrix.
- Capture last reported previous values at request creation; missing is unknown. Persist operation and device rows before dispatch; return ID without waiting for hardware.
- Async dispatch with PENDING, DISPATCHING, SENT and terminal states. No automatic retries. Default configurable timeout PT2M. Reconcile late acknowledgements from TIMED_OUT to SUCCEEDED/FAILED; retain timeout timestamp. Duplicate acks are idempotent. Persist actual applied value.
- Address early ack correlation race and concurrent ack/timeout updates. Do not hold creation transaction open during gateway calls. Do not automatically resend uncertain dispatches after restart.
- Reject conflicting active device/setting updates in later operations only, including reverts; concurrency-safe check plus insertion. Other settings/devices may proceed.
- Revert creates a new operation with per-device targets. Only confirmed changes with known previous/applied values and no detectable subsequent change are eligible. Compare current reported value to actual applied value; skip uncertain/no-op/changed devices with reasons. Reject active original or revert-of-revert; repeated revert returns existing operation. Do not expand existing revert after late ack.
- Derive counts/status from device states. COMPLETED means no active devices, not all successful. Counts may change after completion due to late reconciliation.
- Do not claim external ABA, check-to-apply races or crash windows are solved by local database locking. Document limitations.

## Testing and documentation

Use deterministic simulator configuration and bounded asynchronous waits. Test validation, ownership, async end-to-end flow, duplicates, timeouts/late acks, conflicts and revert safety. Use isolated test DB and actual migrations. Prioritise core requirements over optional polish. Keep a factual record of AI assistance and actual test results in README.md; leave unknowns as TODO. If time runs short, identify cuts rather than silently weakening correctness.
