# Handycam dashboard

The [receiver](../worker/README.md) forwards each accepted snapshot as a PostHog event named `telemetrika_snapshot`. These queries count installations by their random IDs. One user can have several installations, and copying a profile can duplicate its ID.

## Generate the queries

From the repository root with Node.js 24, run the tests and generate eight SQL files.

```sh
node --test dashboard/queries.test.mjs
node dashboard/build.mjs
```

Save the SQL files in `dashboard/build/` as PostHog SQL insights. Start with **Last 30 days** for the overview. Edit [queries.mjs](queries.mjs) and regenerate the files to change a query. Replace the saved SQL in PostHog after regeneration.

For another deployment, `node dashboard/build.mjs my-app` changes the project filter and overwrites the same output files. Adapt the Handycam-specific fields and filters to your schema.

## Read the results

Production reports require the JSON boolean `authorized: true` and the selected project ID. The Worker sets this marker based on its deployment. It does not authenticate the sender.

| SQL file | What it measures |
| --- | --- |
| `active-installations.sql` | Installations with at least one matching snapshot |
| `minecraft-versions.sql`, `loaders.sql`, `mod-versions.sql` | Installations by the reported version or loader, excluding missing values |
| `master-intensity.sql` | Mean Handycam slider position by `config_version` (0–200%, default 100%). Each numeric `settings.master_intensity` is scaled by 100 / 1.6, rounded to a whole percent and limited to the slider range before averaging. |
| `experimental-features.sql` | Installations per enabled feature. One installation can count in several segments. `All disabled` requires every reported feature to be explicitly off. |
| `active-history.sql` | Active installations in the preceding 30 days at each point |
| `unauthorized-snapshots.sql` | Diagnostic count of events without the boolean marker across **all** projects and dates, including local and test events |

**Overview.** Date and property filters apply before selecting each installation's latest matching snapshot. If an installation reports Fabric on Monday and Forge on Friday, the unfiltered overview counts it once under Forge. A Fabric filter selects Monday's snapshot. Missing or `null` values in the selected snapshot stay missing.

Use bound property names such as `project_id`, `installation_id`, `fields.loader`, `fields.minecraft_version` and `fields.mod_version`. If a dashboard filter has no binding, add it to `snapshotPropertyBindings` and regenerate the queries.

**History.** Use a bounded date range. Each point is labeled by the start of its UTC interval. A completed day counts installations seen during that day and the preceding 29 days. An event at midnight belongs to the new day. The last point counts the 30 days up to the selected end time or now, whichever comes first. The window can include events before the displayed range.

The first marked snapshot for the project determines coverage independently of property filters. A `partial` point has less than 30 days of known history. An installation that stops reporting ages out of the window.

**Diagnostics.** Use `unauthorized-snapshots.sql` as a number insight. Add an explicit `timestamp` condition to limit the time range. To verify a test delivery, inspect the event by installation ID in PostHog.
