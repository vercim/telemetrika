# Telemetrika

Telemetrika is a Java library that sends snapshots of registered fields over HTTPS. The core supports Java 17 and newer and has no runtime dependencies.

## Use in a Java application

Add the built JAR to the application's classpath. Register the values after the application loads its settings, then start the client.

```java
import im.verc.telemetrika.Telemetry;
import java.net.URI;
import java.nio.file.Path;

Telemetry telemetry = Telemetry.builder("example")
    .endpoint(URI.create("https://telemetry.example.com/v1/snapshots"))
    .stateDirectory(Path.of("config"))
    .enabled(settings::isTelemetryEnabled)
    .field("mode", settings::currentMode)
    .group("experimental_features", features -> features
        .field("feature_a", settings::isFeatureAEnabled))
    .build();

telemetry.start();
// Call telemetry.close() when the application shuts down.
```

The default interval is seven days from the last successful response. A field can take a predicate as its third argument. The client skips that field if its predicate returns false or throws. An allowed field whose value is unavailable is sent as JSON `null`. The client checks disabled telemetry, empty snapshots, and temporarily unavailable state again after one minute.

Use `.collectionExecutor(executor)` if the field predicates and suppliers must run on an application thread. The optional `.enabled(...)` predicate can run on both the worker and the collection executor, so it must be thread safe. Without it the client treats telemetry as enabled. A closed client cannot be restarted. Build a new client with the same project ID and state directory to keep the installation ID and schedule.

## Build and verify

Run these commands in PowerShell with a JDK installed. JDK 25 is recommended for building. On Linux and macOS use `sh ./gradlew` in place of `.\gradlew.bat`.

```powershell
.\gradlew.bat build
.\gradlew.bat test -PtestJava=17
.\gradlew.bat test -PtestJava=25
```

The library is written to `build/libs/telemetrika-core-0.1.0-SNAPSHOT.jar`. The tests run against that JAR. Install both JDKs locally to run the tests on both versions.

## Try it locally

```powershell
.\gradlew.bat demo
```

The demo starts an HTTPS receiver on a free loopback port. It prints two JSON requests about three seconds apart. Both reports share an `installation_id`. The value of `mode` changes from `before` to `after`. Each report includes `count: 0`, `off: false` and `unavailable: null`. The disabled `hidden` field is omitted.

Run the demo again to see the same ID after restart. Inspect the `.properties` file under `build/demo-state/telemetrika` for the ID and last success time. The receiver and its TLS fixture are only on the test classpath.

## Receive HandyCam pilot reports

```powershell
.\gradlew.bat jar pilotReceiver
```

The receiver prints its loopback HTTPS URL and each received JSON report. Keep it running while testing HandyCam. Its test certificate is in `src/test/resources/loopback.p12` under the alias `telemetrika-test-loopback` with password `loopback`.

## Cloudflare Worker

The [Worker guide](worker/README.md) covers local checks, an HTTPS pilot using HandyCam and a local substitute for PostHog, and configuration for a PostHog test project.

## PostHog dashboards

Generate the insights from the repository root with Node.js 24.

```powershell
node dashboard/build.mjs
node dashboard/build.mjs dragit
node dashboard/build.mjs ticks
node --test dashboard/queries.test.mjs
```

HandyCam queries are written to `dashboard/build/`. Drag It! and Ticks queries are written to `dashboard/build/dragit/` and `dashboard/build/ticks/`. Each set includes an installation count, a history chart, and distributions by Minecraft version, loader and mod version. HandyCam also has queries for intensity and experimental features.

Save the SQL queries as insights on the dashboard for the corresponding mod. Set the date range to the last 30 days for the overview to show the usual active installation window. The history query counts installs in the 30 days ending at each point and labels windows with insufficient stored history as `partial`.
