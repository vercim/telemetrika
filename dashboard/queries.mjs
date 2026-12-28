const minecraftReleases = ["1.20.1", "1.21.1", "1.21.4", "1.21.10", "1.21.11", "26.1", "26.1.2", "26.2", "26.3"];
const minecraftOrder = `CASE minecraft_version
    ${minecraftReleases.map((version, index) => `WHEN '${version}' THEN ${index}`).join("\n    ")}
    ELSE ${minecraftReleases.length}
  END`;

const historyInterval = "{filters.interval('day')}";
const authorizedProperty = "JSONExtractRaw(properties, 'authorized')";
const snapshotPropertyBindings = `properties.project_id AS 'project_id',
      properties.installation_id AS 'installation_id',
      properties.authorized AS 'authorized',
      properties.fields AS 'fields',
      properties.fields.minecraft_version AS 'fields.minecraft_version',
      properties.fields.loader AS 'fields.loader',
      properties.fields.mod_version AS 'fields.mod_version',
      properties.fields.config_version AS 'fields.config_version',
      properties.fields.settings.master_intensity AS 'fields.settings.master_intensity',
      properties.$geoip_disable AS '$geoip_disable'`;
export const snapshotFilters = `{filters(
      timestamp AS timestamp,
      ${snapshotPropertyBindings}
    )}`;
export const historyPropertyFilters = `{filters(
      null AS timestamp,
      ${snapshotPropertyBindings}
    )}`;
const calendarSteps = {
  second: "addSeconds",
  minute: "addMinutes",
  hour: "addHours",
  week: "addWeeks",
  month: "addMonths",
  quarter: "addQuarters",
  year: "addYears",
};

const bucketAt = (index) => `CASE ${historyInterval}
    ${Object.entries(calendarSteps).map(([unit, fn]) => `WHEN '${unit}' THEN ${fn}(first_bucket, ${index})`).join("\n    ")}
    ELSE addDays(first_bucket, ${index})
  END`;

export const calendarQuery = `SELECT greatest(range_start, ${bucketAt("bucket_index")}) AS bucket_start,
  ${bucketAt("bucket_index + 1")} AS next_bucket, range_end
  FROM (
    SELECT range_start, range_end, first_bucket,
      arrayJoin(range(toInt(greatest(0, dateDiff(${historyInterval}, first_bucket, range_end) + 1)))) AS bucket_index
    FROM (
      SELECT toTimeZone({filters.dateRange.from}, 'UTC') AS range_start,
        toTimeZone(least(now(), {filters.dateRange.to}), 'UTC') AS range_end,
        toDateTime(dateTrunc(${historyInterval}, range_start, 'UTC'), 'UTC') AS first_bucket
    ) AS bounds
    WHERE range_start <= range_end
  ) AS buckets`;

export const experimentalFeatureEntries = `SELECT installation_id,
    tupleElement(entry, 1) AS feature,
    tupleElement(entry, 2) AS value
  FROM (
    SELECT installation_id,
      arrayJoin(JSONExtractKeysAndValuesRaw(snapshot_fields, 'experimental_features')) AS entry
    FROM configured
  ) AS feature_entries`;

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

  const snapshots = (filter = "") => `WITH snapshots AS (
  SELECT JSONExtractString(properties, 'installation_id') AS installation_id,
    timestamp AS received_at,
    toString(uuid) AS event_id,
    JSONExtractRaw(properties, 'fields') AS snapshot_fields,
    properties
  FROM events
  WHERE event = 'telemetrika_snapshot'
    AND ${authorizedProperty} = 'true'
    AND JSONExtractString(properties, 'project_id') = '${projectId}'
    AND JSONExtractString(properties, 'installation_id') != ''
    AND timestamp <= now()${filter}
)`;

  const current = `${snapshots(`\n    AND ${snapshotFilters}`)}, ranked AS (
  SELECT installation_id, snapshot_fields,
    row_number() OVER (PARTITION BY installation_id ORDER BY received_at DESC, event_id DESC) AS snapshot_rank
  FROM snapshots
), latest AS (
  SELECT installation_id, snapshot_fields FROM ranked WHERE snapshot_rank = 1
)`;

  const versions = `${current}, versions AS (
  SELECT ${versionFields}
  FROM latest
)`;

  const settings = `${current}, configured AS (
  SELECT installation_id, snapshot_fields, JSONExtractInt(snapshot_fields, 'config_version') AS config_version
  FROM latest
  WHERE JSONType(snapshot_fields, 'config_version') IN ('Int64', 'UInt64')
)`;

  const history = `${snapshots()}, buckets_utc AS (
  ${calendarQuery}
), calendar AS (
  SELECT bucket_start, least(next_bucket, range_end) AS cut_at,
    next_bucket <= range_end AS closed_bucket
  FROM buckets_utc
), history_source AS (
  SELECT installation_id, received_at, event_id FROM snapshots
  WHERE received_at >= subtractDays((SELECT min(cut_at) FROM calendar), 30)
    AND received_at <= (SELECT max(cut_at) FROM calendar)
    AND ${historyPropertyFilters}
), ranked AS (
  SELECT calendar.bucket_start AS bucket_start,
    row_number() OVER (
      PARTITION BY calendar.bucket_start, history_source.installation_id
      ORDER BY history_source.received_at DESC, history_source.event_id DESC
    ) AS snapshot_rank
  FROM history_source CROSS JOIN calendar
  WHERE (calendar.closed_bucket AND history_source.received_at >= subtractDays(calendar.cut_at, 30)
    AND history_source.received_at < calendar.cut_at)
    OR (NOT calendar.closed_bucket AND history_source.received_at > subtractDays(calendar.cut_at, 30)
    AND history_source.received_at <= calendar.cut_at)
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
    "active-history": `${history}, daily AS (
  SELECT bucket_start, count(*) AS active_installations
  FROM ranked
  WHERE snapshot_rank = 1
  GROUP BY bucket_start
)
SELECT calendar.bucket_start AS as_of_utc, ${coverageLabel},
  coalesce(daily.active_installations, 0) AS active_installations
FROM calendar LEFT JOIN daily ON calendar.bucket_start = daily.bucket_start
CROSS JOIN coverage
ORDER BY as_of_utc`,
    "master-intensity": `${settings}, intensity_sources AS (
  SELECT config_version,
    JSONExtractRaw(snapshot_fields, 'settings') AS reported_settings
  FROM configured
)
SELECT config_version,
  round(avg(CASE
    WHEN intensity <= 0 THEN 0
    WHEN intensity >= 3.2 THEN 200
    ELSE floor(intensity / 1.6 * 100 + 0.5)
  END), 1) AS average_master_intensity_percent
FROM (
  SELECT config_version, JSONExtractFloat(reported_settings, 'master_intensity') AS intensity
  FROM intensity_sources
  WHERE JSONType(reported_settings, 'master_intensity') IN ('Int64', 'UInt64', 'Double')
) AS numeric_settings
GROUP BY config_version
ORDER BY config_version`,
    "experimental-features": `${settings}, reported_features AS (
  ${experimentalFeatureEntries}
), feature_values AS (
  SELECT installation_id, feature,
    JSONExtractRaw(value, 'enabled') AS enabled
  FROM reported_features
), segments AS (
  SELECT feature AS segment, count(DISTINCT installation_id) AS installations
  FROM feature_values
  WHERE enabled = 'true'
  GROUP BY feature
  UNION ALL
  SELECT 'All disabled' AS segment, count(*) AS installations
  FROM (
    SELECT installation_id
    FROM feature_values
    GROUP BY installation_id
    HAVING min(CASE WHEN enabled = 'false' THEN 1 ELSE 0 END) = 1
  ) AS disabled_installations
)
SELECT segment, installations
FROM segments
WHERE installations > 0
ORDER BY installations DESC, segment`,
    "unauthorized-snapshots": `SELECT count(*) AS unauthorized_snapshots
FROM events
WHERE event = 'telemetrika_snapshot'
  AND ${authorizedProperty} != 'true'`,
  };
}
