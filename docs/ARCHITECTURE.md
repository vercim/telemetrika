# How a snapshot travels

[Integrate the client](INTEGRATION.md) · [Build and test](WORKFLOW.md)

A snapshot answers a question about current state. For example, how many installations use a dark theme? Each app supplies a way to read its settings. Telemetrika reads them when a snapshot is due, sends one JSON document and remembers when the receiver accepted it.

```mermaid
flowchart LR
    App[Java app] -->|Registers fields| Client[Telemetrika]
    Client <-->|ID and deadlines| State[(Local state)]
    Client -->|HTTPS POST| Receiver[Your receiver]
    Receiver -->|HTTP status| Client
    Receiver -.->|Handycam integration| PostHog[PostHog]
```

The library runs on Java 17 and uses the JDK for scheduling, files and HTTPS. The receiver defines the schema. The [Worker](../worker/README.md) and [dashboard queries](../dashboard/README.md) in this repository implement the server side for Handycam.

## The demo

Run `./gradlew demo` or `.\gradlew.bat demo` on Windows from the repository root with JDK 25. The [demo](../src/test/java/dev/vercim/telemetrika/HttpTransportTest.java) advances a test clock while a real HTTPS server listens on `127.0.0.1`.

| Day | What happens |
| --- | --- |
| 0 | The client sends `"theme":"light"`. The server responds with `204`. |
| 6 | The theme changes to dark. No request is due yet. |
| 7 | The client reads the setting again and sends `"theme":"dark"`. |

Compare the two `installation_id` values. They match. Counting requests would give each theme one vote. Taking the latest snapshot per installation gives one installation using dark mode. The [Handycam overview](../dashboard/README.md) uses the same approach.

Each demo run starts with a fresh temporary directory. In your app, reuse the state directory to preserve the ID and schedule across restarts.

## Follow one delivery

1. **Register.** [Telemetry](../src/main/java/dev/vercim/telemetrika/Telemetry.java) freezes field names, suppliers and settings at `build()`. The app keeps ownership of the values. `start()` queues the first check on a [daemon thread](../src/main/java/dev/vercim/telemetrika/Worker.java) and returns. Calling it twice leaves one schedule.
2. **Check permission and timing.** [Delivery](../src/main/java/dev/vercim/telemetrika/Delivery.java) checks `enabled` before touching disk. If allowed, it locks the project state and checks the latest applicable deadline. If the deadline is in the future, the worker releases the lock and schedules a wake-up for that time. A month offline results in one current snapshot when the app returns.
3. **Collect.** When due, the client checks permission again and [reads the fields](../src/main/java/dev/vercim/telemetrika/Fields.java). An app executor can run this step on the game or UI thread. The worker waits for the result. A disallowed field disappears, a failed read produces `null` and an empty group disappears.
4. **Send.** The worker saves a new installation ID before the first POST. [SnapshotJson](../src/main/java/dev/vercim/telemetrika/SnapshotJson.java) encodes the registered values. [HttpTransport](../src/main/java/dev/vercim/telemetrika/HttpTransport.java) sends UTF-8 JSON with a five-second connect timeout, a ten-second request timeout and redirects disabled.
5. **Reschedule.** The status and any applicable `Retry-After` determine the next check. The worker releases the lock before sleeping. `close()` cancels queued work. A request already handed to the transport may still arrive.

## Delivery outcomes

| Result | Next step |
| --- | --- |
| Disabled or permission check failed | Check again in one minute. A failed initial check skips disk, fields and network. |
| State locked or unavailable, empty snapshot or rejected collection task | Recheck in one minute. No HTTP attempt spent. |
| Any `2xx` | Save `last_success`, reset the retry count and wait the configured interval (seven days by default). |
| Network error, timeout, `408`, `429` or `5xx` | Retry after five minutes, then thirty minutes. On `429` a later [Retry-After](../src/main/java/dev/vercim/telemetrika/RetryAfter.java) takes precedence. |
| Third consecutive failed HTTP attempt or any other status | Stop scheduling for this client. A new client checks saved deadlines again. |

Each attempt reads fresh values and checks permission again. There is no queue of past snapshots. A lost response or a failed state write after acceptance can cause a duplicate. This makes periodic snapshots useful for estimating usage and unsuitable for counting every action.

## What survives a restart

[StateStore](../src/main/java/dev/vercim/telemetrika/StateStore.java) uses `<stateDirectory>/telemetrika/<hash-of-project-id>.properties`. The file holds a format version, a random UUID v4, the last success and any outstanding per-endpoint rate limits. Ordinary retry delays and attempt counts live in memory.

- Changing the endpoint preserves the installation ID and the last success. Each endpoint has its own `429` deadline.
- Changing the project or starting with an empty directory creates a separate installation. Copying a profile with its state copies its ID.
- A separate `.lock` file coordinates competing processes during collection and delivery. A temporary file and atomic replacement protect the state during writes.
- If the initial ID cannot be saved, the client skips the POST. If a later success cannot be saved, the running client still observes the interval.

## How Handycam uses it

Handycam embeds the library under its own package name. Fabric, Forge and NeoForge supply loader metadata to the same client initialization code. After config migration, the first client tick starts telemetry. The game executor reads camera settings through `.collectionExecutor(client::execute)`. Disk and HTTP work stay on the Telemetrika thread.

The integration reads `telemetryEnabled` from `config/handycam.json` and defaults to enabled when the key is missing. The mod controls this default and explains collection on its download page. For a Modrinth project, review the [content disclosures](https://support.modrinth.com/en/articles/16567675-content-disclosures) when changing the fields, recipients or opt-out behavior.

The [shared fixture](../src/test/resources/test.json) shows the data. The [Java contract test](../src/test/java/dev/vercim/telemetrika/WireContractTest.java) checks the serialized JSON. The [Worker runtime test](../worker/test/runtime.test.mjs) substitutes `handycam` for the fixture project `test` and checks the resulting event against a local PostHog substitute.

Keep three versions separate. The URL (`/v1/snapshots`) identifies the protocol, `mod_version` identifies the release and `config_version` tells analysts how to interpret settings. A migration can change the meaning of the same slider value. The dashboard therefore groups intensity by config version. Extend the receiver before shipping clients with new fields and retain validation for supported older clients.
