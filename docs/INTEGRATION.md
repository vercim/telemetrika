# Add Telemetrika to a Java app

Use Telemetrika when you want to know the current state of an installation, such as its app version or theme. A setting can change several times between snapshots. Only its value at collection time goes into the next request.

**Want to see the JSON first?** From this checkout with JDK 25, run `./gradlew demo` or `.\gradlew.bat demo` on Windows. A temporary HTTPS server receives two snapshots for project `test`. The clock advances seven days in seconds. The demo needs no credentials.

[Install](#install) · [Start](#start-the-client) · [Choose fields](#choose-fields) · [Receive JSON](#receive-a-snapshot) · [Troubleshoot](#verify-the-first-send)

## Install

Your app needs Java 17 or newer. Pick one way to add the library.

### Local JAR

Copy `telemetrika-0.1.1.jar` to your app's `libs/` directory. To build it from source, run `./gradlew jar` or `.\gradlew.bat jar` in Telemetrika and look in `build/libs/`.

Add the JAR to your app's `build.gradle.kts`.

```kotlin
dependencies {
    implementation(files("libs/telemetrika-0.1.1.jar"))
}
```

There are no transitive dependencies. If you distribute a single executable or mod JAR, include Telemetrika in your packaging step and keep `META-INF/LICENSE-Telemetrika`. Check the final artifact on a clean installation.

### GitHub Packages

You need read access to the package and a [GitHub personal access token (classic) with `read:packages`](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry#authenticating-to-github-packages). Keep credentials outside your project.

For Gradle, put these properties in your user file `~/.gradle/gradle.properties`.

```properties
githubPackagesUsername=YOUR_GITHUB_USERNAME
githubPackagesPassword=YOUR_CLASSIC_TOKEN
```

Add the following to `build.gradle.kts`. If your build centralizes repositories, put the `maven { ... }` block in `dependencyResolutionManagement.repositories` in `settings.gradle.kts`.

```kotlin
repositories {
    maven {
        name = "githubPackages"
        url = uri("https://maven.pkg.github.com/vercim/telemetrika")
        content { includeModule("dev.vercim", "telemetrika") }
        credentials(PasswordCredentials::class)
    }
}

dependencies {
    implementation("dev.vercim:telemetrika:0.1.1")
}
```

<details>
<summary>Maven configuration</summary>

Add this server to `<servers>` in `~/.m2/settings.xml`. Set `GITHUB_USERNAME` and `GITHUB_PACKAGES_TOKEN` in your environment.

```xml
<server>
    <id>telemetrika</id>
    <username>${env.GITHUB_USERNAME}</username>
    <password>${env.GITHUB_PACKAGES_TOKEN}</password>
</server>
```

Merge the repository and dependency into your `pom.xml`. The server and repository IDs must match. [GitHub Packages for Maven](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry)

```xml
<repositories>
    <repository>
        <id>telemetrika</id>
        <url>https://maven.pkg.github.com/vercim/telemetrika</url>
    </repository>
</repositories>
<dependencies>
    <dependency>
        <groupId>dev.vercim</groupId>
        <artifactId>telemetrika</artifactId>
        <version>0.1.1</version>
    </dependency>
</dependencies>
```

</details>

## Start the client

Choose a stable project ID and a writable directory that survives app updates. Supply the final HTTPS URL of [your receiver](#receive-a-snapshot). Explain the fields, installation ID, destination and frequency to users. The app supplies the switch. If you omit `enabled`, the client assumes collection is on.

Save this as `AppTelemetry.java`. Change `my-app` to the ID your receiver accepts.

```java
import dev.vercim.telemetrika.Telemetry;
import java.net.URI;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class AppTelemetry {
    public static Telemetry start(URI endpoint, Path configDir,
                                  BooleanSupplier enabled, Supplier<String> theme) {
        var client = Telemetry.builder("my-app")
            .endpoint(endpoint)
            .stateDirectory(configDir)
            .enabled(enabled)
            .field("theme", theme)
            .build();

        client.start();
        return client;
    }
}
```

Call it once after loading settings. Replace the example URL, path and settings accessors with yours.

```java
var telemetry = AppTelemetry.start(
    URI.create("https://telemetry.example.com/v1/snapshots"),
    Path.of("config"), settings::telemetryEnabled, settings::theme);
```

Keep the returned client for the lifetime of your app. Call `telemetry.close()` from your shutdown hook. `start()` returns immediately, so closing the client on the next line can cancel the first send. Closing never flushes a final snapshot.

## Choose fields

Add calls before `.build()`. A supplier reads the current value each time a request is due. Registering a group defines its structure once. This example assumes you pass your app's `settings` object into the method that builds the client.

```java
.field("app_version", () -> "1.2.0")
.group("display", display -> display
    .field("compact", settings::compact)
    .field("scale", settings::scale, settings::shareScale))
```

| What the app supplies | What arrives in `fields` |
| --- | --- |
| String, boolean, byte, short, int, long, finite float or double | The value, including `false` and `0` |
| `null`, an exception, NaN, infinity or an unsupported type | The key with JSON `null` |
| A field predicate that returns `false` or throws an exception | No key. The supplier never runs |
| A group with no included children | No group |

Use stable strings for enum values and `group` for nested objects. Keys must be nonblank and unique within each object. If all keys disappear the client skips the POST. A key with `null` still counts.

**Threading.** By default the client reads values on a background thread. For UI or game state, pass your app's executor with `.collectionExecutor(appExecutor)`. Field predicates and suppliers then run there. The global `enabled` flag is checked on both threads, so make it safe to read from either one. Keep callbacks short.

**Frequency.** To change the default seven days, add `.interval(java.time.Duration.ofDays(1))`. The interval must be positive. The client remembers the last success across restarts.

## Receive a snapshot

For the single-field example your server receives an HTTPS `POST` with `Content-Type: application/json` and a UTF-8 body like this.

```json
{
  "project_id": "my-app",
  "installation_id": "701c5de9-0753-4cb5-a26a-32817bbcb017",
  "fields": { "theme": "dark" }
}
```

The path is part of the URL you supply. The client adds a random UUID v4 and sends only the fields you register. The ID links snapshots from the same installation. Avoid names, account IDs, paths, free text and secrets.

- **Your server** can validate the project, ID and allowed fields and return `204` after acceptance. Any `2xx` counts as success. The client ignores the response body and never follows redirects.
- **The [included Worker](../worker/README.md)** accepts only `handycam`. To use it for this example, [register your schema](../worker/README.md#add-a-project) in your own deployment. Keep the PostHog token on the server.

## Verify the first send

1. Use a test endpoint and a fresh test directory. Enable telemetry and keep the app running.
2. Check the request at the receiver. After a `2xx`, look for `installation_id` and `last_success` in `<configDir>/telemetrika/*.properties`. The ID alone only proves the client prepared a request.
3. Restart with the same directory. Expect no immediate second POST. Changing the URL alone preserves the ID and schedule.

| Symptom | First check |
| --- | --- |
| Dependency resolution fails with `401` or `403` | Check account access, token scope and the credential names. The local JAR works independently of the registry. |
| No request | Check `enabled`, at least one included field, the collection executor and `last_success`. A disabled client checks again in one minute. |
| `STATE_UNAVAILABLE` or `STATE_WRITE_FAILED` | Check directory permissions, the state format and support for atomic file replacement. |
| `HTTP_IO_FAILED` or `HTTP_TIMEOUT` | Check HTTPS, the certificate trusted by the app JVM and receiver availability. |
| `HTTP_PERMANENT` | Check the status, final URL and receiver schema. After fixing them, start a new client. |
| `HTTP_RETRYABLE` or `RETRIES_EXHAUSTED` | See the [retry schedule](ARCHITECTURE.md#delivery-outcomes). |
| Worker returned `204` but a chart is empty | Check the event in the intended PostHog project. Local and test events are excluded from [production counts](../dashboard/README.md). |

The Java logger is `dev.vercim.telemetrika`. Success (`HTTP_ACCEPTED`) and lock contention (`STATE_BUSY`) use debug level. Failures use warning level.
