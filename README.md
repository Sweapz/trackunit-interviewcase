# Trackunit – Bulk device configuration

> Working draft: the design below is agreed or proposed, but the business functionality is not yet implemented. Update this document against the final code and test results before submission.

## How to run it (and tests)

Prerequisites: Java 21 and the included Maven Wrapper. Spring Boot 3.5.8, Spring for GraphQL, Spring Data JPA, H2 and Flyway.

On Windows:

```powershell
.\mvnw.cmd clean verify
.\mvnw.cmd spring-boot:run
```

On Linux/macOS:

```bash
./mvnw clean verify
./mvnw spring-boot:run
```

GraphQL endpoint: `http://localhost:8080/graphql`. Send `X-Account-Id: acc_nordbyg` with each request. A missing or blank header produces a GraphQL error with code `ACCOUNT_ID_REQUIRED`. Authentication is assumed to have happened upstream, as specified in the case. Local runs use `jdbc:h2:file:./bulk-update`, which stores data in `bulk-update.mv.db` relative to the application's working directory. Flyway applies migrations at startup. Tests use an in-memory H2 database.

The dispatch worker processes at most 50 pending devices per run (`bulk-update.dispatch.batch-size`) and waits one second after each run (`bulk-update.dispatch.delay`, default `PT1S`). Set `bulk-update.scheduling.enabled=false` to disable scheduled runs.

The acknowledgement timeout defaults to two minutes from dispatch start (`bulk-update.dispatch.timeout`, default `PT2M`). The timeout sweep waits one second after each run (`bulk-update.dispatch.timeout-sweep-delay`, default `PT1S`).

## Example GraphQL requests

All three GraphQL operations are verified through MockMvc. The `bulkUpdate` query returns `null` for foreign, missing, or malformed IDs. All requests use the account header above and `Content-Type: application/json` when sent over HTTP. The example serial numbers exist in the supplied CSV under `acc_nordbyg`.

Create a bulk update:

```graphql
mutation {
  createBulkUpdate(input: {
    settingKey: "operatingMode"
    value: "POWER_SAVE"
    serialNumbers: ["3456281", "3458520", "3416459"]
  }) {
    bulkUpdate { id status counts { total pending succeeded failed timedOut rejected } }
    errors { code message serialNumber }
  }
}
```

The creation payload contains the committed operation and any per-device rejection errors. The input fields are nullable in the schema so omitted fields can produce payload errors such as `INVALID_SETTING_KEY`, `INVALID_SETTING_VALUE`, and `SERIAL_NUMBERS_REQUIRED`. An invalid request has a null `bulkUpdate` and creates no operation.

Poll an existing operation using its ID:

```graphql
query GetBulkUpdate($id: ID!) {
  bulkUpdate(id: $id) {
    id kind status settingKey value
    counts { total pending dispatching sent succeeded failed timedOut rejected skipped }
    devices { serialNumber state previousValue requestedValue reportedValue reason updatedAt timedOutAt }
    reverts { id }
    revertedBy { id }
  }
}
```

Use `{"id":"<operation ID>"}` as the GraphQL variables.

Revert a completed operation:

```graphql
mutation Revert($id: ID!) {
  revertBulkUpdate(id: $id) {
    bulkUpdate {
      id status kind
      reverts { id }
      devices { serialNumber state requestedValue reason }
    }
    errors { code message serialNumber }
  }
}
```

Use the original operation ID after it has completed. Poll the returned revert ID in the same way. The revert links back to the original through `reverts`, and the original exposes the revert through `revertedBy`. Both links are scoped to the requesting account.

A repeat request returns the existing revert ID and its persisted device results. The revert payload includes a reason and serial number for each skipped device. Missing, foreign, or malformed IDs return `BULK_UPDATE_NOT_FOUND`. Requests for an active original or a revert operation return `ORIGINAL_IN_PROGRESS` or `REVERT_OF_REVERT`.

## What I built

The GraphQL backend accepts bulk configuration requests, validates each device, persists the operation in H2 through JPA, dispatches commands asynchronously through the simulator, and tracks acknowledgements and timeouts. Clients can poll progress and individual outcomes, and request a linked revert operation for eligible devices.

The provided simulator remains unchanged. No frontend is required.

## Data model

Initial Flyway schema (see DESIGN.md for details):

- `bulk_update`: operation ID, account, setting key, requested value (nullable for reverts), creation timestamp and optional reference to the original operation.
- `device_update`: parent operation, serial number, previous/requested/reported values, command ID, state, reason, dispatch and completion timestamps, timeout timestamp and optimistic locking version.

Each device has its own requested value because a revert can restore different values across the fleet. Aggregate counts and status are derived from device records. Device metadata is obtained from the supplied directory, not duplicated in a local fleet table.

## States and transitions

Proposed device states: `PENDING`, `DISPATCHING`, `SENT`, `SUCCEEDED`, `FAILED`, `TIMED_OUT`, `REJECTED`, `SKIPPED`.

Normal flow: PENDING → DISPATCHING → SENT → SUCCEEDED / FAILED / TIMED_OUT. Validation failures become REJECTED; ineligible revert devices become SKIPPED. Dispatch failures become FAILED when known not to have been sent. Late acknowledgements reconcile TIMED_OUT to SUCCEEDED or FAILED. Duplicate acknowledgements do not change the result.

The parent operation is IN_PROGRESS while any device is pending, dispatching or sent; otherwise it is COMPLETED. Completion does not imply success. Late acknowledgements can change counts without reopening the operation.

## Decisions I made and why

- **Layered monolith:** a thin GraphQL layer, business services, persistence and the supplied gateway/directory. This keeps the solution manageable within the timebox.
- **Persist before dispatch:** return an operation ID after committing the request, then process independently. DISPATCHING distinguishes unattempted work from uncertain dispatch outcomes; it does not eliminate the external-call crash window.
- **Partial acceptance:** invalid setting/value rejects the request; invalid individual devices are rejected without blocking valid devices. Deduplicate serial numbers. Do not disclose another account's ownership or settings.
- **Request-time snapshots:** capture last reported values when the operation is created, so the fleet manager can see the baseline immediately. I would clarify with customers whether revert should restore the submission-time baseline or undo the exact dispatch-time change. The snapshot can be stale and is not proof of the physical device state.
- **Timeouts and retries:** configurable timeout, default two minutes. No automatic retries in the MVP. GatewayUnavailableException is documented as safe to retry, unlike an ambiguous device timeout.
- **Late acknowledgements:** reconcile TIMED_OUT to SUCCEEDED or FAILED and retain the original timeout timestamp. Completed counts may change. I chose this for simplicity and eventual accuracy; in production I would ask users whether they prefer eventual outcomes or fixed deadline reports. Existing revert operations are not expanded automatically.
- **Overlapping operations:** first accepted active update wins for a device/setting combination. Reject conflicting devices in the later request only; other devices/settings can proceed. Apply this to reverts too. Conflict checking must be concurrency-safe.
- **Revert:** create a new operation. Only confirmed changes with known previous values are eligible. Compare current reported value with the actually applied value, not the requested value, and check for known later changes. Skip uncertain outcomes and no-ops. Reject a revert of an active operation or of another revert; repeated requests return the existing revert.
- **Account isolation:** scope all operations, queries and reverts by the supplied account header and validate ownership through the directory.
- **Schema:** retain the sketch's three operations and fill in states and counts; propose exposing timedOutAt. Record actual schema changes here after implementation.

## What I cut, and why

Planned scope cuts to confirm against the final implementation: no automatic retries, external message broker, frontend, GraphQL subscriptions, distributed workers or comprehensive crash recovery. Polling is sufficient for progress. These cuts prioritise the core workflow, safe handling of known outcomes and meaningful tests within four hours.

## Things that surprised me

- The gateway returns a command ID only after sending, so a fast acknowledgement can race with database persistence.
- A device can acknowledge an applied value different from the requested value (GW200 reporting interval adjustment).
- A timeout is an unknown outcome, not proof that the command failed.
- A setting can change away and back to the same value (ABA), making value equality insufficient to establish unchanged history.
- Checking a value before sending a revert cannot guarantee that it remains unchanged until the device applies the command.

## Testing: what I tested and why

Persistence verification: Maven 3.10.2 `clean verify` passed on Java 21 in a temporary project copy using cached dependencies (3 tests, 0 failures). The Windows wrapper failed to start Maven in the agent environment, so the cached distribution was invoked directly. Spring Boot applied the Flyway migration to in-memory H2 and Hibernate validated the JPA mappings. The tests cover the unique serial constraint within an operation, the JPA round-trip, and repository writes and account-scoped reads. The repository test confirms the owning account can load the operation and both device rows, and a different account gets empty results from both repositories.

Request validation verification: Maven 3.10.2 `clean verify` passed using the same fallback (32 tests, 0 failures). The 29 validator cases cover required inputs, setting keys, numeric boundaries and normalization, invalid values, and serial deduplication in input order.

Per-device validation verification: Maven 3.10.2 `clean verify` passed using the same fallback (42 tests, 0 failures). The 10 new cases cover all nine setting/model combinations and a mixed request with eligible, incompatible, unknown, and foreign devices. The mixed request test checks that foreign and unknown devices receive the same reason and that the foreign device's model is never read.

Snapshot verification: Maven 3.10.2 `clean verify` passed using the same fallback (43 tests, 0 failures). The new mixed-request test checks that the gateway gets exactly one settings read per eligible device, that the previous value comes from the gateway, and that a missing setting stays unknown.

Creation verification: Maven 3.10.2 `clean verify` passed using the same fallback (46 tests, 0 failures). Three H2 integration tests verify committed snapshots and partial acceptance, rollback of both tables after a device insert failure, and conflict rejection for the shared device in two concurrent requests. The creation lock is local to one application instance and is held through transaction completion.

Dispatch claim verification: Maven 3.10.2 `clean verify` passed using the same fallback (48 tests, 0 failures). Two H2 integration tests verify that the claim commits `DISPATCHING` with its timestamps and incremented version, that a repeat leaves the row unchanged, and that only one concurrent caller succeeds.

Single-device dispatch verification: Maven 3.10.2 `clean verify` passed using the same fallback (53 tests, 0 failures). Five H2 integration tests use a controlled gateway to exercise an acknowledgement arriving before `send` returns, a reported value different from the target, mismatched and duplicate acknowledgements, ownership revalidation, and known and uncertain dispatch failures. The correlation lock holds callbacks until the command ID commits within the same process. A crash between sending and recording that ID can leave the row in `DISPATCHING`. Subsequent dispatch calls skip those rows.

Scheduled dispatch verification: Maven 3.10.2 `clean verify` passed using the same fallback (55 tests, 0 failures). Two H2 integration tests cover the batch limit, oldest-first order with a UUID tie-breaker, skipping claimed rows, and automatic pickup of a committed pending row. The batch test verifies that a directory exception records `FAILED` with `DEVICE_DIRECTORY_LOOKUP_FAILED`, skips the gateway send for that row, and continues processing the batch.

Timeout verification: Maven 3.10.2 `clean verify` passed using the same fallback (59 tests, 0 failures). H2 tests cover the scheduled sweep, both timeout/acknowledgement update orders, a concurrent race, late success and rejection, and duplicate delivery. Late reconciliation preserves `timed_out_at`. A timeout releases the active conflict restriction, and a delayed command can still apply on the device after a later update starts.

Revert candidate verification: Maven 3.10.2 `clean verify` passed using the same fallback (71 tests, 0 failures). The 12 new unit cases cover all original device states, missing previous or applied values, no-op changes, and use of the original previous value as the restore target after a confirmed change.

Acknowledgement timestamp verification: Maven 3.10.2 `clean verify` passed using the same fallback (72 tests, 0 failures). The H2 regression test supplies an acknowledgement processing time earlier than the recorded timeout and verifies that completion and update timestamps stay at the timeout while the gateway receipt time is preserved.

Read-only revert eligibility verification: Maven 3.10.2 `clean verify` passed using the same fallback (79 tests, 0 failures). Seven H2 cases cover the required account ID, identical results for missing and foreign operations, rejection of active originals and revert-of-revert requests, and comparison of the current reported value against the original acknowledgement's applied value. The mixed-device test verifies that ownership and model checks gate settings reads.

Revert history verification: Maven 3.10.2 `clean verify` passed using the same fallback (84 tests, 0 failures). Five additional H2 cases cover active conflicts, unresolved timeouts, account and setting scope, and conservative history ordering. A competing success is treated as older only when its acknowledgement predates the original dispatch start. History-blocked devices trigger no settings read.

Revert persistence verification: Maven 3.10.2 `clean verify` passed using the same fallback (89 tests, 0 failures). Five H2 cases cover per-device targets, skipped rows, conflicts and completed updates detected at write time, concurrent duplicate requests, and a repeat request after a late acknowledgement. Creation and revert share one application-instance lock through commit. The live settings check occurs before the write transaction, so the value can still change before dispatch.

Revert dispatch verification: Maven 3.10.2 `clean verify` passed using the same fallback (98 tests, 0 failures). Nine H2 cases verify that a claimed revert sends its stored restore target only after ownership, model, history, and current-value checks pass. An unsafe revert is marked `SKIPPED` and a failed directory or settings read is marked `FAILED`. The current-value check narrows the interval before sending. The device can still change before applying the command.

Revert history lookup failure verification: Maven 3.10.2 `clean verify` passed using the same fallback (99 tests, 0 failures). The regression test injects a repository read failure after a revert is claimed and verifies that H2 records `FAILED` with `REVERT_HISTORY_LOOKUP_FAILED` before any settings read or gateway send.

GraphQL query verification: Maven 3.10.2 `clean verify` passed using the same fallback (106 tests, 0 failures). Seven MockMvc cases against Flyway-managed H2 cover the required account header, account-scoped lookup, case-insensitive canonical UUIDs and shortened UUID rejection, device details, counts across all eight states, and completion with terminal failures.

GraphQL creation verification: Maven 3.10.2 `clean verify` passed using the same fallback (115 tests, 0 failures). Nine additional MockMvc cases cover mixed-device creation, owner-only polling of the result, validation errors with no database writes, and account header enforcement.

GraphQL revert verification: Maven 3.10.2 `clean verify` passed using the same fallback (119 tests, 0 failures). Four additional MockMvc cases cover per-device targets and skip errors, repeat requests preserving the same operation and device rows after the original outcome changes, request errors with no writes, and account-scoped operation links.

Scheduled GraphQL workflow verification: Maven 3.10.2 `clean verify` passed using the same fallback (120 tests, 0 failures). The end-to-end MockMvc test uses Flyway-managed H2 and the real simulator with a fixed seed, accelerated timing, and random failures disabled. It creates an update, polls through the simulator acknowledgement, requests a revert, and verifies both completed operations, their links, and the restored simulator value.

Use deterministic simulator seeds and accelerated timing where appropriate; avoid arbitrary sleeps. Record actual tests, commands and results before submission, and explicitly list omitted coverage.

## How I used AI

I used ChatGPT to help configure the Java/Spring Boot project, discuss architecture, challenge assumptions and draft README.md, DESIGN.md and AGENTS.md. I made the decisions on persistence order, request-time snapshots, conflict rejection and late acknowledgement reconciliation through discussion. I intend to use Codex for incremental implementation, reviewing changes and running tests after each milestone.

I deliberately separated AI-assisted implementation and code review into two independent agent contexts. The implementation agent worked in small, focused revisions, while the reviewing agent independently assessed the changes for correctness, architectural consistency and potential improvements.

Beyond accelerating development, I used this approach to refresh my Java knowledge and strengthen my understanding of the Spring ecosystem. The reviewing agent was instructed to explain relevant Java and Spring concepts, drawing parallels to my existing experience with C# and .NET where appropriate.

I retained ownership of architectural decisions, implementation scope and approval of changes throughout the process.

TODO: record actual Codex prompts/tasks, generated changes, corrections, rejected suggestions and verification. Do not claim review or testing that has not happened.

## If this went to production: what I'd do next

- Device-side revisions and conditional application of commands to prevent ABA and check-to-apply races; last reported values alone cannot guarantee safe revert.
- Caller-generated command IDs, gateway idempotency, durable acknowledgement ingestion and transactional outbox/recovery. An outbox alone does not ensure exactly-once hardware effects.
- Command expiry or cancellation, ordering guarantees and safe retry policies; a timed-out command may still arrive after a later operation.
- Clarify snapshot semantics and late acknowledgement reporting with customers.
- Production database, bounded workers, batching, backpressure, pagination, monitoring and load testing for the fleet scale; stronger authentication/authorisation and audit logging.
- Reconcile uncertain dispatch outcomes and pending work after restart. The in-process simulator is not durable hardware infrastructure.

## Time spent

TODO: enter actual time spent on setup, design, implementation, testing and documentation, including AI-assisted work as appropriate. Do not substitute estimates for actual time. The case timebox is four hours; document any work omitted to stay within it.
