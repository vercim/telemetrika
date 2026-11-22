# Telemetrika

- Keep the Java library compatible with Java 17 and free of runtime dependencies.
- Keep receiver schemas in `worker/` and analytics in `dashboard/`. Use `test` for fixture project IDs and check `src/test/resources/test.json` when changing the wire format.

## Checks

- Run `./gradlew test -PtestJava=17` and `./gradlew test -PtestJava=25` to test the built JAR on both versions. On Windows use `.\gradlew.bat`.
- For Worker changes, run `npm ci` and `npm test` in `worker/` with Node.js 24. For dashboard changes, run `node --test dashboard/queries.test.mjs` from the repository root.

## Release

Set the version in `gradle.properties` and in the README dependency example. A matching `v<version>` tag on the release commit starts [the GitHub Packages workflow](.github/workflows/publish.yml).
