# Trackunit – Bulk device configuration

GraphQL service for bulk device configuration and revert. It validates requests per device, persists accepted and rejected rows, dispatches commands asynchronously through the supplied simulator, and tracks acknowledgements and timeouts. Clients can poll progress and request a linked revert for eligible devices.

## Run locally

Prerequisites: Java 21 and the included Maven Wrapper. Spring Boot 3.5.8, Spring for GraphQL, Spring Data JPA, H2 and Flyway.

On Windows:

```powershell
.\mvnw.cmd clean verify
.\mvnw.cmd spring-boot:run
```

On Linux/macOS:

```bash
sh ./mvnw clean verify
sh ./mvnw spring-boot:run
```

GraphQL endpoint: `http://localhost:8080/graphql`. Send `X-Account-Id: acc_nordbyg` with each request. A missing or blank header produces a GraphQL error with code `ACCOUNT_ID_REQUIRED`. Authentication is assumed to have happened upstream, as specified in the case. Local runs use `jdbc:h2:file:./bulk-update`, which stores data in `bulk-update.mv.db` relative to the application's working directory. Flyway applies migrations at startup. Tests use an in-memory H2 database.

The dispatch worker processes at most 50 pending devices per run (`bulk-update.dispatch.batch-size`) and waits one second after each run (`bulk-update.dispatch.delay`, default `PT1S`). Set `bulk-update.scheduling.enabled=false` to disable scheduled runs.

The acknowledgement timeout defaults to two minutes from dispatch start (`bulk-update.dispatch.timeout`, default `PT2M`). The timeout sweep waits one second after each run (`bulk-update.dispatch.timeout-sweep-delay`, default `PT1S`).

## Example GraphQL requests

Send each request to `POST /graphql` with the account header above and `Content-Type: application/json`. Device `3456281` belongs to `acc_nordbyg` and starts in `ALWAYS_ON` in a fresh simulator instance. You can add other device serials to the same mutation.

### Create a bulk update

```graphql
mutation {
  createBulkUpdate(input: {
    settingKey: "operatingMode"
    value: "POWER_SAVE"
    serialNumbers: ["3456281"]
  }) {
    bulkUpdate { id status }
    errors { code message serialNumber }
  }
}
```

The creation payload contains the committed operation ID, its current status, and any per-device rejection errors. Use the ID in the polling query to see all counts and device outcomes. The input fields are nullable in the schema so omitted fields can produce payload errors such as `INVALID_SETTING_KEY`, `INVALID_SETTING_VALUE`, and `SERIAL_NUMBERS_REQUIRED`. An invalid request has a null `bulkUpdate` and creates no operation.

### Poll an existing operation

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

Use `{"id":"<operation ID>"}` as the GraphQL variables. The query returns `null` for foreign, missing, or malformed IDs.

### Revert a completed operation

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

## Data model

Flyway creates two tables. See [DESIGN.md](DESIGN.md) for the design and state machine.

- `bulk_update`: operation ID, account, setting key, requested value (nullable for reverts), creation timestamp and optional reference to the original operation.
- `device_update`: parent operation, serial number, previous/requested/reported values, command ID, state, reason, dispatch and completion timestamps, timeout timestamp and optimistic locking version.

Each device has its own requested value because a revert can restore different values across the fleet. Aggregate counts and status are derived from device records. Device metadata is obtained from the supplied directory, not duplicated in a local fleet table.

## States and transitions

```mermaid
stateDiagram-v2
    [*] --> PENDING : Device accepted
    [*] --> REJECTED : Device rejected during creation
    [*] --> SKIPPED : Device ineligible during revert creation

    PENDING --> DISPATCHING : Worker claims row
    DISPATCHING --> SENT : Command ID committed
    DISPATCHING --> FAILED : Known pre-send failure
    DISPATCHING --> SKIPPED : Revert fails pre-send checks

    SENT --> SUCCEEDED : Applied acknowledgement
    SENT --> FAILED : Rejected acknowledgement
    SENT --> TIMED_OUT : Acknowledgement deadline passes
    TIMED_OUT --> SUCCEEDED : Late applied acknowledgement
    TIMED_OUT --> FAILED : Late rejected acknowledgement
```

An uncertain send stays in `DISPATCHING`. Late acknowledgements preserve the recorded timeout timestamp.

The parent operation is `IN_PROGRESS` while any device is `PENDING`, `DISPATCHING`, or `SENT`. It becomes `COMPLETED` once every device is terminal, even if some failed. Late acknowledgements can change the counts without reopening the operation.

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
- **Schema:** the API implements the sketch's three operations and both operation links. It exposes counts for all eight device states and includes `timedOutAt` in device details.

### Differences from the design

- **Creation lock.** The design proposed serializing validation and insertion under one lock. Device lookups and snapshot reads run before the lock so they do not hold the write transaction open. The lock protects the database conflict check and insertion through commit. Revert creation also rechecks competing history under the lock, and the worker checks the device again before sending.
- **Revert history.** A competing successful command counts as older only if its acknowledgement predates the original dispatch start. Overlapping or missing timestamps leave the order uncertain, so the revert skips the device. An unresolved timeout also blocks the revert because that command could still apply.
- **Stale dispatch recovery.** The design left automatic cleanup of stale `DISPATCHING` rows optional. I deferred it because the gateway returns the command ID only after sending. Following a crash, the service may have no way to tell whether the command reached the gateway. Keeping the claim prevents an automatic resend and can block later updates to that device and setting.
- **GraphQL input.** The sketch used non-null fields for the setting key, value, and serial list. The implemented schema allows those fields to be omitted so the validator can return a specific error in the creation payload. A request missing any of them creates no operation.
- **Acknowledgement and timeout handling.** The design offered several mechanisms. I used an in-process lock so an early callback waits for the command ID to commit, and conditional database updates so acknowledgement and timeout transitions check the row's current state. The optional injected `Clock` was omitted because the H2 tests can control the stored dispatch and processing timestamps directly.
- **Test coverage.** The full GraphQL workflow uses one TU600 with the real simulator. A controlled gateway test supplies an acknowledgement with an applied value different from the target so that behavior can be verified deterministically.

### Known limitations

- **Single application instance.** Creation and revert share an in-process lock through commit. Early acknowledgement correlation also relies on an in-process lock. The service uses H2 and polling, with distributed workers, a message broker, and subscriptions outside the case scope.
- **Crash recovery.** The gateway assigns a command ID during send. A crash after the claim or before the command ID is committed can leave a row in `DISPATCHING`, blocking later updates to that device and setting. The worker claims only `PENDING` rows. The simulator keeps reported values and pending acknowledgements in memory, so a restart can leave database history ahead of simulator state.
- **Uncertain outcomes.** Commands have no automatic retry. A timeout ends the local wait and releases the active conflict restriction. A delayed command can still apply after a later operation starts. A matching late acknowledgement can change counts on a completed operation and preserves the timeout timestamp.
- **Revert safety.** Revert checks local history and the last reported value again before sending. External changes that return to the same value (ABA) can go undetected. A device can also change between the final check and applying the revert because the gateway has no conditional update operation.
- **Account identity.** The app scopes data by the `X-Account-Id` header and assumes upstream authentication, as specified by the case. A deployment needs a trusted upstream to supply that header.

## What I cut, and why
Given the four-hour timebox, I chose to prioritise the core business requirements, reliable state management and safe revert behaviour over building a production-ready platform.

- Automatic retries: I initially considered retrying failed and timed-out commands to improve the success rate of bulk operations. However, a timeout does not necessarily mean that a command failed to reach the device. Retrying could introduce additional uncertainty and potentially overwrite subsequent changes. Retrying known gateway failures would be a reasonable extension, but I chose to keep the dispatch lifecycle simple for this case.

- Automatic recovery of uncertain dispatches: After a restart, the worker picks up persisted `PENDING` rows through its normal polling loop. A row left in `DISPATCHING` stays there because its command may already have been sent. Without caller-generated command IDs or gateway-side idempotency, automatically resending it could result in duplicate or unintended changes.

- Queuing conflicting operations: I considered queuing updates targeting devices that already had an active update for the same setting. This would provide greater flexibility for the fleet manager, but would introduce additional complexity around scheduling, ordering and previous-value snapshots. Rejecting individual conflicting devices was a simpler and more predictable solution.

- Immutable completion reports: I considered preserving the original timeout outcome and recording late acknowledgements separately. Instead, I chose to reconcile late acknowledgements directly with the original operation while retaining the timeout timestamp. I would want customer input before deciding which reporting behaviour is preferable in production.

- Real-time progress notifications: GraphQL subscriptions would allow the fleet manager to receive progress updates without polling. However, polling provides the information required by the case without introducing additional infrastructure or connection management.

- Distributed processing and production infrastructure: I deliberately kept the solution as a single application instance with H2 and scheduled background processing rather than introducing a message broker, distributed workers or a production database. This allowed me to focus on the business logic and concurrency challenges without spending time setting up infrastructure that was not necessary to demonstrate the solution.

- Production-scale performance testing: While the implementation processes devices in configurable batches, I did not attempt to validate its performance against a fleet of 1.25 million devices. I prioritised testing functional correctness, asynchronous behaviour, concurrency, account isolation and revert safety.

- I also identified limitations that could not be fully resolved through the supplied gateway, particularly detecting external changes that return a setting to its previous value (the ABA problem) and preventing changes between revert validation and command application. Rather than modifying the simulator or introducing guarantees that the gateway cannot support, I chose to document these limitations and describe how I would address them in production.

## Things that surprised me
I was surprised with how difficult it ended up being for me to feel comfortable about the code when not writing it. Having mostly worked with agentic coding for personal projects, having to stand by something I technically didn't write was difficult for me. It caused me to spend a lot of time trying to understand, in detail, what was going on which really put constraints on my time. Having to present the code the day after certainly made me anxious about not really having the time to go through it and understand it.

One thing that surprised me was how difficult it is to guarantee a safe revert with the information available through the supplied gateway. My initial expectation was that we could determine whether a device's configuration had changed since the original operation. However, the gateway only exposes the last reported value, meaning that intermediate external changes can go undetected (the ABA problem).

This led me to consider device-side configuration revisions and conditional updates as a potential solution. Without support for these in the gateway, I had to settle for a best-effort approach using our own operation history and the current reported value.

I found this particularly interesting because it highlighted how the guarantees we can provide through our business logic are ultimately constrained by the capabilities of the systems we integrate with.

## Testing

### Automated tests

`.\mvnw.cmd clean verify` passed from the Windows repository root on Java 21.0.13.1 and Maven 3.10.2. **120 tests passed with 0 failures, errors, or skips.**

- Unit tests cover request validation, setting and model compatibility, per-device ownership, reported-value snapshots, and revert candidates.
- Flyway-managed H2 tests cover schema constraints, commit and rollback, concurrent conflict checks and claims, early and duplicate acknowledgements, timeout races, and timestamp preservation.
- Revert tests cover history and current-value checks, concurrent and repeat requests, and dispatch-time revalidation.
- MockMvc tests cover account isolation, API errors, operation links, counts, and a scheduled update and revert with the real simulator. That automated workflow uses a fixed seed, accelerated timing, and random failures disabled.

### Manual GraphQL smoke test

After building the JAR, run this from the repository root in one PowerShell terminal. The temporary working directory gives the application a fresh file-backed H2 database.

```powershell
$jar = (Resolve-Path .\target\devicemanagementcasechn-0.0.1-SNAPSHOT.jar).Path
$smokeDir = Join-Path ([System.IO.Path]::GetTempPath()) ("trackunit-smoke-" + [guid]::NewGuid())
New-Item -ItemType Directory -Path $smokeDir | Out-Null
Set-Location -LiteralPath $smokeDir
java -jar $jar --server.address=127.0.0.1 --server.port=0
```

Keep the application running and note the port from the Tomcat startup log. In a second PowerShell terminal, set `$port` to that number. For each of the GraphQL examples above, set `$document` to the GraphQL text and `$variables` to `@{}` for creation or `@{ id = '<operation ID>' }` for polling and revert.

```powershell
$request = @{
    Uri = "http://127.0.0.1:$port/graphql"
    Method = 'Post'
    ContentType = 'application/json'
    Headers = @{ 'X-Account-Id' = 'acc_nordbyg' }
    Body = (@{ query = $document; variables = $variables } | ConvertTo-Json -Depth 8)
}
Invoke-RestMethod @request
```

Poll the original ID until it completes, then request the revert and poll the returned revert ID. To check account isolation, change the header to `acc_alpenrent` and poll both IDs again. Press Ctrl+C in the first terminal when finished.

| Check | Observed result |
| --- | --- |
| Create and poll device `3456281` | `IN_PROGRESS` at creation, then `COMPLETED` with one `SUCCEEDED` device. The captured previous value was `ALWAYS_ON` and the acknowledgement reported `POWER_SAVE`. |
| Revert and poll | `IN_PROGRESS` at creation, then `COMPLETED` with one `SUCCEEDED` device and acknowledged value `ALWAYS_ON`. |
| Repeat revert and follow links | The repeat returned the same revert ID. `reverts` and `revertedBy` resolved to the expected operations. |
| Poll both IDs as `acc_alpenrent` | Both requests returned `data.bulkUpdate: null`. |

On the first run, creation succeeded and the revert recorded `FAILED` with `GATEWAY_UNAVAILABLE`. The table records the second run, which passed with a fresh process and database using the simulator's default configuration. Both temporary application processes were stopped.

## How I used AI

I used ChatGPT to help set up the Java and Spring Boot project, discuss the architecture, and draft `README.md`, `DESIGN.md`, and `AGENTS.md`. Those discussions helped me settle decisions such as persisting before dispatch, capturing previous values at request time, rejecting active conflicts, and reconciling late acknowledgements.

I used Codex in IntelliJ IDEA to implement the case in small revisions. I kept implementation and review in separate agent contexts, guided by `AGENTS.md` and `REVIEW.md` respectively. When the review agent raised a finding, I discussed it with the implementation agent and decided whether to approve a fix. For example, the reviewer caught that Java accepted shortened UUIDs as aliases for valid operation IDs. I approved a canonical UUID check and a regression test for that case.

I wanted to better understand Java and Spring as well as deliver the case. I asked the agents to explain unfamiliar concepts using parallels to C# and .NET where helpful. Codex also helped keep the README aligned with the implementation and test results. I reviewed the changes and made the decisions about scope and what to accept.

## If this went to production: what I'd do next

- Device-side revisions and conditional application of commands to prevent ABA and check-to-apply races; last reported values alone cannot guarantee safe revert.
- Caller-generated command IDs, gateway idempotency, durable acknowledgement ingestion and transactional outbox/recovery. An outbox alone does not ensure exactly-once hardware effects.
- Command expiry or cancellation, ordering guarantees and safe retry policies; a timed-out command may still arrive after a later operation.
- Clarify snapshot semantics and late acknowledgement reporting with customers.
- Production database, bounded workers, batching, backpressure, pagination, monitoring and load testing for the fleet scale; stronger authentication/authorisation and audit logging.
- Reconcile uncertain dispatch outcomes and pending work after restart. The in-process simulator is not durable hardware infrastructure.

## Time spent
I spent around an hour/an hour and a half to set up my working environment and getting a feel for the tools and understanding how the things worked together. As this was my first time working with many of these tools/concepts I took this time out of the total 4 hours, as this would've been significantly faster with experience.

I did this while setting up the project and moving the starter kit into the project and getting it running for the fist time. I did not track exactly what time was spent on what doing the setup.

Once the setup was complete, I started tracking my time more specifically and worked with Codex to set up my initial files, as well as my agent files and the design. I kept tracking my time actively working with/waiting for the agent, and paused the timer for a few breaks such as food and a walk.

In the end, the timer was stopped at 3 hours and 56 minutes, but I acknowledge that I obviously spent some time thinking about the process while cooking, eating, and walking. So I for sure did not manage to stay within the expected time. 

I think I spent too much time early on trying to deeply understand how the java syntax and code was structured, which didn't help much in the end anyway.
