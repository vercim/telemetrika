# Development, Testing, and Release

Use JDK 25 to build and install JDK 17 to test the minimum supported version. Use Node.js 24 for the Worker and dashboard.

## Build and test

Run from the repository root. On macOS and Linux, use `./gradlew` in place of `.\gradlew.bat`.

```powershell
.\gradlew.bat build
.\gradlew.bat test -PtestJava=17
.\gradlew.bat test -PtestJava=25
```

The tests run against the JAR in `build/libs/`.

## Run locally

Run the client against a local HTTPS receiver. This checks the actual POST and saved delivery state.

```powershell
.\gradlew.bat test --tests dev.vercim.telemetrika.HttpTransportTest
```

To try the library in another application, publish it to a local Maven directory.

```powershell
$mavenRepo = Join-Path $PWD 'build/local-maven'
.\gradlew.bat "-Dmaven.repo.local=$mavenRepo" publishToMavenLocal
```

On macOS and Linux, run `./gradlew "-Dmaven.repo.local=$PWD/build/local-maven" publishToMavenLocal`.

In the consumer, use the dependency from [Install](../README.md#install) with a file repository pointing to `build/local-maven` in this checkout. For a manual run, use a test HTTPS endpoint and a fresh state directory.

```kotlin
repositories {
    maven { url = uri("/absolute/path/to/telemetrika/build/local-maven") }
}
```

### Worker and dashboard

From the repository root, install dependencies, test the Worker and start it locally.

```sh
cd worker
npm ci
npm test
npm run check:worker
npm run dev -- --local
```

From another terminal, send an empty snapshot. Expect HTTP `400` with `invalid_snapshot`. On macOS and Linux, use `curl`.

```powershell
curl.exe -i -H 'Content-Type: application/json' --data-binary '{}' http://127.0.0.1:8787/v1/snapshots
```

Run dashboard checks and generate the SQL from the repository root.

```sh
node --test dashboard/queries.test.mjs
node dashboard/build.mjs
```

For local HTTPS with Handycam, run `npm run dev:https` in `worker/` and `.\gradlew.bat runActiveClient -Ptelemetry` in Handycam. See the [receiver guide](../worker/README.md) for TLS setup, PostHog destination and deployment.

## Release

Update `version` in `gradle.properties` and the dependency example in `README.md`. Run the Java build and both test commands above, then commit the release to `main`.

Substitute your version for `0.1.1`. If the tag already exists locally, check its commit with `git show --no-patch v0.1.1` and check GitHub with `git ls-remote --tags origin refs/tags/v0.1.1`. For a stale tag that exists only locally, run `git tag -d v0.1.1` before recreating it. For a published version, use a new version and tag.

```sh
git push origin main
git tag -a v0.1.1 -m "Telemetrika 0.1.1"
```

Check that `git log -1 --oneline v0.1.1` shows the release commit, then publish.

```sh
git push origin v0.1.1
```

The [publish workflow](../.github/workflows/publish.yml) tests both JDKs and publishes to GitHub Packages. Wait for the [GitHub Actions run](https://github.com/vercim/telemetrika/actions/workflows/publish.yml) to succeed, check the package visibility, then resolve the version from an authenticated consumer using the [install instructions](../README.md#install).
