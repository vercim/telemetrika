# Telemetrika dashboard in PostHog

Generate the SQL insights and run the acceptance fixtures from the Telemetrika root with Node.js 24.

```powershell
node dashboard/build.mjs
node --test dashboard/queries.test.mjs
```

The generated files are in `dashboard/build/`. The default project is `handycam`. To target another Telemetrika project with the same field names, pass its `project_id` to `dashboard/build.mjs`.

Open each SQL file in the [PostHog SQL editor](https://posthog.com/docs/data-warehouse/sql). Run it in the project that receives `telemetrika_snapshot`, save the result as an insight, then add it to the mod's dashboard.

| Section | SQL files and visualization |
| --- | --- |
| Versions and activity | Use `active-installations.sql` for the current total. Use `minecraft-versions.sql`, `loaders.sql` and `mod-versions.sql` for distributions. Use `minecraft-loader-pairs.sql` as a table ordered by installations. Use `active-history.sql` for the daily total and `mod-version-history.sql` for counts by mod version. |
| Feature flags | Use `feature-flags.sql` as a table by `config_version` and `feature`. Show `enabled_percent` alongside `reporting_installations`. It includes `effects_enabled` and explicitly reported Boolean keys under `effect_flags` and `experimental_features`. |
| Overall intensity | Use `master-intensity.sql` to plot installations by exact `master_intensity`, with a separate series or filter for each `config_version`. |
| Effect settings | Use `effect-settings.sql` for the distribution of each setting by config schema. The `value` column contains the JSON value of the setting. |

All insights select one whole snapshot per installation within `(T − 30 days, T]`. Snapshot order uses the Worker timestamp and the event UUID as a tie-breaker. Missing fields and explicit nulls still count towards active installations. Version and settings distributions only count the values reported in the latest snapshot. Settings insights use snapshots with a reported config schema version.

The history queries use 90 UTC midnights, including today's midnight. Display `window_coverage` with the result. `partial` means the earliest stored project snapshot is newer than the lower edge of that day's window, or the project has no snapshots. The `complete` label assumes the project's stored history is continuous from its earliest observed snapshot. The Minecraft distribution sorts known pilot releases in release order, with other version labels after that list. Update the list in `queries.mjs` as the pilot adds release targets.

The local tests execute the shared SQL against synthetic events using adapters for ClickHouse JSON and date functions. They cover version updates, omitted fields, explicit nulls, schema changes, ties and 30-day expiry. For live acceptance, also run the queries in PostHog against stored test events and verify the expected counts and coverage labels.
