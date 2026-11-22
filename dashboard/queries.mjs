const minecraftReleases = ["1.20.1", "1.21.1", "1.21.4", "1.21.10", "1.21.11", "26.1", "26.1.2", "26.2", "26.3"];
const minecraftOrder = `CASE minecraft_version
    ${minecraftReleases.map((version, index) => `WHEN '${version}' THEN ${index}`).join("\n    ")}
    ELSE ${minecraftReleases.length}
  END`;

export const calendarQuery = "SELECT subtractDays(toStartOfDay(now(), 'UTC'), arrayJoin(range(90))) AS cut_at";

export const snapshotSettingGroups = ["experimental_features", "effect_flags", "effect_settings"];

export const snapshotGroupEntries = (group) => `SELECT config_version,
    concat('${group}.', tupleElement(entry, 1)) AS setting,
    tupleElement(entry, 2) AS value
  FROM (
    SELECT config_version, arrayJoin(JSONExtractKeysAndValuesRaw(snapshot_fields, '${group}')) AS entry
    FROM configured
  ) AS group_entries`;

const versionFields = ["minecraft_version", "loader", "mod_version"].map((field) =>
  `nullIf(JSONExtractString(snapshot_fields, '${field}'), '') AS ${field}`,
).join(",\n    ");

function distribution(dimensions, order) {
  const columns = dimensions.join(", ");
  const present = dimensions.map((dimension) => `${dimension} IS NOT NULL`).join(" AND ");
  return `SELECT ${columns}, count(*) AS installations
FROM versions
WHERE ${present}
GROUP BY ${columns}
ORDER BY ${order}
LIMIT 1000`;
}

export function dashboardQueries(projectId = "handycam") {
  if (!/^[a-z][a-z0-9_-]*$/.test(projectId)) throw new Error("Invalid project ID");

  const snapshots = `WITH snapshots AS (
  SELECT JSONExtractString(properties, 'installation_id') AS installation_id,
    timestamp AS received_at,
    toString(uuid) AS event_id,
    JSONExtractRaw(properties, 'fields') AS snapshot_fields
  FROM events
  WHERE event = 'telemetrika_snapshot'
    AND JSONExtractString(properties, 'project_id') = '${projectId}'
    AND JSONExtractString(properties, 'installation_id') != ''
    AND timestamp <= now()
)`;

  const current = `${snapshots}, ranked AS (
  SELECT snapshot_fields,
    row_number() OVER (PARTITION BY installation_id ORDER BY received_at DESC, event_id DESC) AS snapshot_rank
  FROM snapshots
  WHERE received_at > subtractDays(now(), 30)
), latest AS (
  SELECT snapshot_fields FROM ranked WHERE snapshot_rank = 1
)`;

  const versions = `${current}, versions AS (
  SELECT ${versionFields}
  FROM latest
)`;

  const settings = `${current}, configured AS (
  SELECT snapshot_fields, JSONExtractInt(snapshot_fields, 'config_version') AS config_version
  FROM latest
  WHERE JSONType(snapshot_fields, 'config_version') IN ('Int64', 'UInt64')
)`;

  const history = `${snapshots}, calendar AS (
  ${calendarQuery}
), history_source AS (
  SELECT * FROM snapshots
  WHERE received_at > subtractDays(toStartOfDay(now(), 'UTC'), 119)
), ranked AS (
  SELECT calendar.cut_at AS cut_at, history_source.snapshot_fields AS snapshot_fields,
    row_number() OVER (
      PARTITION BY calendar.cut_at, history_source.installation_id
      ORDER BY history_source.received_at DESC, history_source.event_id DESC
    ) AS snapshot_rank
  FROM history_source CROSS JOIN calendar
  WHERE history_source.received_at > subtractDays(calendar.cut_at, 30)
    AND history_source.received_at <= calendar.cut_at
), coverage AS (
  SELECT min(received_at) AS first_observed, count(*) AS known_reports FROM snapshots
)`;

  const coverageLabel = `CASE
    WHEN coverage.known_reports > 0 AND coverage.first_observed <= subtractDays(calendar.cut_at, 30) THEN 'complete'
    ELSE 'partial'
  END AS window_coverage`;

  return {
    "active-installations": `${current}
SELECT count(*) AS active_installations FROM latest`,
    "minecraft-versions": `${versions}
${distribution(["minecraft_version"], `${minecraftOrder}, minecraft_version`)}`,
    "loaders": `${versions}
${distribution(["loader"], "installations DESC, loader")}`,
    "mod-versions": `${versions}
${distribution(["mod_version"], "installations DESC, mod_version")}`,
    "minecraft-loader-pairs": `${versions}
${distribution(["minecraft_version", "loader"], `installations DESC, ${minecraftOrder}, minecraft_version, loader`)}`,
    "active-history": `${history}, daily AS (
  SELECT cut_at, count(*) AS active_installations
  FROM ranked
  WHERE snapshot_rank = 1
  GROUP BY cut_at
)
SELECT calendar.cut_at AS as_of_utc, ${coverageLabel},
  coalesce(daily.active_installations, 0) AS active_installations
FROM calendar LEFT JOIN daily ON calendar.cut_at = daily.cut_at
CROSS JOIN coverage
ORDER BY as_of_utc`,
    "mod-version-history": `${history}, version_history AS (
  SELECT cut_at, nullIf(JSONExtractString(snapshot_fields, 'mod_version'), '') AS mod_version
  FROM ranked
  WHERE snapshot_rank = 1
), daily AS (
  SELECT cut_at, mod_version, count(*) AS installations
  FROM version_history
  WHERE mod_version IS NOT NULL
  GROUP BY cut_at, mod_version
)
SELECT calendar.cut_at AS as_of_utc, ${coverageLabel}, daily.mod_version AS mod_version, daily.installations AS installations
FROM calendar INNER JOIN daily ON calendar.cut_at = daily.cut_at
CROSS JOIN coverage
ORDER BY as_of_utc, mod_version
LIMIT 10000`,
    "feature-flags": `${settings}, flag_values AS (
  SELECT config_version, 'effects_enabled' AS feature,
    JSONExtractRaw(snapshot_fields, 'effects_enabled') AS flag_value
  FROM configured
  UNION ALL
  ${snapshotGroupEntries("experimental_features")}
  UNION ALL
  ${snapshotGroupEntries("effect_flags")}
)
SELECT config_version, feature,
  sum(CASE WHEN flag_value = 'true' THEN 1 ELSE 0 END) AS enabled,
  sum(CASE WHEN flag_value = 'false' THEN 1 ELSE 0 END) AS disabled,
  count(*) AS reporting_installations,
  100.0 * sum(CASE WHEN flag_value = 'true' THEN 1 ELSE 0 END) / count(*) AS enabled_percent
FROM flag_values
WHERE flag_value IN ('true', 'false')
GROUP BY config_version, feature
ORDER BY config_version, feature
LIMIT 1000`,
    "master-intensity": `${settings}, intensity_samples AS (
  SELECT config_version, JSONExtractFloat(snapshot_fields, 'master_intensity') AS master_intensity
  FROM configured
  WHERE JSONType(snapshot_fields, 'master_intensity') IN ('Int64', 'UInt64', 'Double')
)
SELECT config_version, master_intensity, count(*) AS installations
FROM intensity_samples
GROUP BY config_version, master_intensity
ORDER BY config_version, master_intensity
LIMIT 1000`,
    "effect-settings": `${settings}, setting_values AS (
  ${snapshotGroupEntries("effect_settings")}
)
SELECT config_version, setting, value, count(*) AS installations
FROM setting_values
WHERE value NOT IN ('', 'null')
GROUP BY config_version, setting, value
ORDER BY config_version, setting, installations DESC, value
LIMIT 1000`,
  };
}
