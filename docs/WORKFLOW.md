# Develop and release Telemetrika

For an application using the library, follow the [integration guide](INTEGRATION.md). To trace a snapshot through the code, see [architecture](ARCHITECTURE.md).

## Build and test

Use JDK 25 for Gradle. Install JDK 17 as well to test the minimum runtime. The optional Worker and dashboard use Node.js 24.

Run from the repository root. On macOS and Linux, replace `.\gradlew.bat` with `./gradlew`.

```powershell
.\gradlew.bat demo
.\gradlew.bat build -PtestJava=17
.\gradlew.bat test -PtestJava=25
```

`demo` sends two snapshots over local HTTPS using a temporary profile and a simulated clock. `build` compiles with `--release 17` and produces the runtime and sources JARs in `build/libs/`. Tests run against the packaged library. Open `build/reports/tests/test/index.html` to inspect the last test run.

For a focused check, append `--tests` and a test class to `test`. For example, `.\gradlew.bat test --tests dev.vercim.telemetrika.HttpTransportTest` runs the local HTTPS checks.

| Change | Tests to read |
| --- | --- |
| Field registration and JSON | [SnapshotTest](../src/test/java/dev/vercim/telemetrika/SnapshotTest.java) and [WireContractTest](../src/test/java/dev/vercim/telemetrika/WireContractTest.java) |
| Scheduling and shutdown | [DeliveryTest](../src/test/java/dev/vercim/telemetrika/DeliveryTest.java) |
| Backoff, concurrent access and HTTP | [RetryTest](../src/test/java/dev/vercim/telemetrika/RetryTest.java), [StateLockTest](../src/test/java/dev/vercim/telemetrika/StateLockTest.java) and [HttpTransportTest](../src/test/java/dev/vercim/telemetrika/HttpTransportTest.java) |

## Run locally

For a single app, use the [local JAR](INTEGRATION.md#local-jar). To check Maven resolution and the sources artifact, publish to an isolated directory in this checkout.

```powershell
$mavenRepo = Join-Path $PWD 'build/local-maven'
.\gradlew.bat "-Dmaven.repo.local=$mavenRepo" publishToMavenLocal
```

On macOS and Linux, run `./gradlew "-Dmaven.repo.local=$PWD/build/local-maven" publishToMavenLocal`.

In the consumer, keep the [published dependency coordinates](INTEGRATION.md#github-packages) and replace the GitHub Packages repository with the local one for this test.

```kotlin
repositories {
    maven { url = uri("/absolute/path/to/telemetrika/build/local-maven") }
}
```

For Handycam, pass `-PtelemetrikaJar=/absolute/path/to/telemetrika-0.1.1.jar` to the [local launch command](../worker/README.md#run-handycam-locally). Without the override, Handycam resolves its pinned package. Use the runtime JAR, which has no `-sources` suffix.

When changing how Handycam embeds the library, run `verifyTelemetry` in Handycam across the build matrix. It checks the relocated classes, license and endpoint in the final JARs. Smoke-test the oldest supported Fabric and Forge clients, both NeoForge event registration paths around Minecraft 1.21.10 and the latest Fabric client.

## Production Worker deployments

[Deploy Worker](../.github/workflows/deploy-worker.yml) runs on pushes to `main` that change `worker/**`, including documentation. It tests and bundles the production receiver before deploying with the Git SHA in the deployment message. Deployments run one at a time. To deploy the current revision manually, run **Deploy Worker** on `main` in Actions.

Set the Actions variable `CLOUDFLARE_ACCOUNT_ID` and secret `CLOUDFLARE_API_TOKEN` (Workers Scripts Edit for the production account). Keep `POSTHOG_PROJECT_TOKEN` on the [production Worker](../worker/README.md#deploy-the-handycam-production-receiver). CI reuses that secret.

## Worker and dashboard

Run these checks from the repository root. The Worker test uses a local PostHog substitute and the bundle command runs in dry-run mode.

```sh
npm --prefix worker ci
npm --prefix worker test
npm --prefix worker run check:worker
node --test dashboard/queries.test.mjs
node dashboard/build.mjs
```

When changing the wire format, check [the shared fixture](../src/test/resources/test.json) with project ID `test`. Keep validation in [worker/src/schema.mjs](../worker/src/schema.mjs) and analytics in [dashboard/queries.mjs](../dashboard/queries.mjs). Verify old payloads before releasing a new client.

- [Check an HTTP request with curl](../worker/README.md#verify-locally)
- [Run Handycam against a local HTTPS Worker](../worker/README.md#run-handycam-locally)
- [Generate and interpret the dashboard SQL](../dashboard/README.md)

## Continuous integration

[Build](../.github/workflows/build.yml) runs on pull requests and pushes to `main`. Markdown and `docs/` changes alone skip automatic checks. Use **Actions → Build → Run workflow** to check a branch manually. A new push cancels an unfinished build for that branch or pull request.

The [Java workflow](../.github/workflows/test-java.yml) runs the packaged tests on Java 17 and 25. Two parallel jobs check the Worker and dashboard. The demo scenario runs as part of the Java tests.

## Release

1. Set a new version in [gradle.properties](../gradle.properties). Update the JAR names and dependency examples in [INTEGRATION.md](INTEGRATION.md) and this guide.
2. Run the Java, Worker and dashboard checks above. Merge the reviewed release commit into `main`.
3. On the release commit, verify the version and confirm the tag is unused locally and on the remote. Replace `0.1.1` throughout with the new version.

   ```sh
   git log -1 --oneline
   git tag --list v0.1.1
   git ls-remote --tags origin refs/tags/v0.1.1
   ```

4. If both tag checks are empty, create an annotated tag. Check that it points to the release commit before pushing it.

   ```sh
   git tag -a v0.1.1 -m "Telemetrika 0.1.1"
   git log -1 --oneline v0.1.1
   git push origin v0.1.1
   ```

5. Watch the [Release run](https://github.com/vercim/telemetrika/actions/workflows/release.yml), check package access and resolve the new version from an authenticated consumer without local overrides.

The [release workflow](../.github/workflows/release.yml) rejects snapshot versions and mismatched tags. It reruns the shared Java checks before publishing to GitHub Packages. Only the publishing job has package write access. Worker deployment and updating saved PostHog queries are separate operations.
