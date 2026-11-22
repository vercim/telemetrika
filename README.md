# Telemetrika

Telemetrika is a Java library that sends snapshots of registered fields over HTTPS. The core supports Java 17 and newer and has no runtime dependencies.

## Use in a Java application

Resolve the published package from the GitHub Packages Maven registry attached to `vercim/handycam`.

```kotlin
repositories {
    maven {
        name = "githubPackages"
        url = uri("https://maven.pkg.github.com/vercim/handycam")
        content { includeModule("im.verc.telemetrika", "telemetrika") }
        credentials(PasswordCredentials::class)
    }
}

dependencies {
    implementation("im.verc.telemetrika:telemetrika:0.1.0")
}
```

For local builds, set `githubPackagesUsername` and `githubPackagesPassword` in `~/.gradle/gradle.properties` to your GitHub login and a classic token with `read:packages` and access to Handycam. [GitHub Packages authentication](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry#authenticating-to-github-packages)

Register the values after the application loads its settings, then start the client.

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

The library is written to `build/libs/telemetrika-0.1.0.jar`. The tests run against that JAR. Install both JDKs locally to run the tests on both versions.

## Publish to GitHub Packages

1. Set `PACKAGES_PUBLISH_USERNAME` as an Actions variable in `vercim/telemetrika` and `PACKAGES_PUBLISH_TOKEN` as an Actions secret. Use the token owner's GitHub login and a classic token with `write:packages` and write access to `vercim/handycam`. [GitHub Packages permissions](https://docs.github.com/en/packages/learn-github-packages/about-permissions-for-github-packages#about-scopes-and-permissions-for-package-registries)
2. Push the tag matching `version` in `gradle.properties`, such as `v0.1.0`. The workflow tests the JAR on Java 17 and 25 and publishes it to the Maven registry for `vercim/handycam`.
3. Check that the version appears in Handycam's GitHub Packages. The Handycam workflows download the version pinned in the mod's `gradle.properties` using their built-in `GITHUB_TOKEN`.

## Cloudflare Worker

The [Worker guide](worker/README.md) covers automated checks and production deployment with a separate PostHog project.

## PostHog dashboard

Generate the Handycam insights from the repository root with Node.js 24.

```powershell
node dashboard/build.mjs
node --test dashboard/queries.test.mjs
```

The queries are written to `dashboard/build/`. They cover installation counts and history, distributions by Minecraft version, loader and mod version, overall intensity, and experimental features.

Save the SQL queries as insights on the Handycam dashboard. Set the date range to the last 30 days for the overview to show the usual active installation window. The history query counts installs in the 30 days ending at each point and labels windows with insufficient stored history as `partial`.
