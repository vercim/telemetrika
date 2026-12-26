# Development, Testing, and Release

Use JDK 25 to build and install JDK 17 to test the minimum supported version. Use Node.js 24 for the Worker and dashboard.

## Build and test

The [Build workflow](../.github/workflows/build.yml) runs on pull requests and pushes to `main` unless all changes are under `docs/` or in Markdown files. To run all checks manually, open **Actions → Build → Run workflow** and select a branch. A new push cancels an unfinished build for the same pull request or branch.

Build runs three jobs in parallel. The [shared Java workflow](../.github/workflows/test-java.yml) builds with JDK 25 and tests the packaged JAR on Java 17 and 25. The other jobs test and bundle the Worker in dry-run mode and test and generate the dashboard queries.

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

For a standalone HTTP check, run the following from the repository root. For Minecraft, use [the HTTPS instructions](../worker/README.md#run-handycam-locally) instead.

```sh
cd worker
npm ci
npm test
npm run check:worker
npm run dev
```

From another terminal, send an empty snapshot to the address Wrangler prints after `Ready on`. Adjust the example port if needed. Expect HTTP `400` with `invalid_snapshot`. On macOS and Linux, use `curl`.

```powershell
curl.exe -i -H 'Content-Type: application/json' --data-binary '{}' http://127.0.0.1:8787/v1/snapshots
```

Run dashboard checks and generate the SQL from the repository root.

```sh
node --test dashboard/queries.test.mjs
node dashboard/build.mjs
```

To test local Java changes in Handycam, build the JAR first and add `-PtelemetrikaJar=/absolute/path/to/telemetrika-0.1.1.jar` to the Handycam launch command. Otherwise Handycam uses its pinned package.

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

The [Release workflow](../.github/workflows/release.yml) checks the tag against `gradle.properties`, calls the shared Java workflow on the tagged commit, then publishes to GitHub Packages only if both checks pass. Only the publishing job has package write access.

Wait for the [GitHub Actions run](https://github.com/vercim/telemetrika/actions/workflows/release.yml) to succeed, check the package visibility, then resolve the version from an authenticated consumer using the [install instructions](../README.md#install).
