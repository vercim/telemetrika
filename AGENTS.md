# Telemetrika

- Keep the Java library compatible with Java 17 and free of runtime dependencies.
- Keep receiver schemas in `worker/` and analytics in `dashboard/`. Use `test` for fixture project IDs and check `src/test/resources/test.json` when changing the wire format.
- Follow [WORKFLOW.md](docs/WORKFLOW.md) for builds, tests, local runs, and releases.
