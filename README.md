# Telemetrika

Telemetrika takes snapshots of values you register and sends them over HTTPS. It runs on Java 17 and newer without runtime dependencies.

## Install

Add the GitHub Packages registry and dependency to `build.gradle.kts`.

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

Set `githubPackagesUsername` and `githubPackagesPassword` in `~/.gradle/gradle.properties`. Use your GitHub username and a [classic token with `read:packages`](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry#authenticating-to-github-packages) from an account with access to this repository.

## Use

Start the client after your app loads its settings.

```java
import dev.vercim.telemetrika.Telemetry;
import java.net.URI;
import java.nio.file.Path;

var telemetry = Telemetry.builder("my-app")
    .endpoint(URI.create("https://telemetry.example.com/v1/snapshots"))
    .stateDirectory(Path.of("config"))
    .enabled(settings::telemetryEnabled)
    .field("mode", settings::mode)
    .build();

telemetry.start();
```

Call `telemetry.close()` on shutdown. The default interval is seven days from the last successful response. Pass `.collectionExecutor(executor)` if field values must be read on your app thread.

The endpoint receives a JSON POST with `project_id`, `installation_id`, and `fields`. The [receiver guide](worker/README.md) shows the Handycam setup.

## Local Handycam testing

For the game, use [the HTTPS Worker and Gradle shortcut](worker/README.md#run-handycam-locally). For HTTP validation with curl, use [the standalone Worker](worker/README.md#verify-locally).

## Build

Run `./gradlew build`, or `.\gradlew.bat build` on Windows, to build and test the JAR. [Development workflow](docs/WORKFLOW.md)

Found a bug? [Open an issue](https://github.com/vercim/telemetrika/issues).
