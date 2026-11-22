import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { calendarQuery, dashboardQueries, snapshotGroupEntries, snapshotSettingGroups } from "./queries.mjs";

const asOf = "2026-06-01T10:00:00.000Z";
const midnight = (timestamp) => `${timestamp.slice(0, 10)}T00:00:00.000Z`;
const subtractDays = (timestamp, days) => new Date(Date.parse(timestamp) - days * 86_400_000).toISOString();
const queries = dashboardQueries();

function jsonType(value) {
  if (value === null || value === undefined) return "Null";
  if (typeof value !== "number") return typeof value;
  if (!Number.isInteger(value)) return "Double";
  return value < 0 ? "Int64" : "UInt64";
}

function runQueries(t, rows) {
  const db = new DatabaseSync(":memory:");
  t.after(() => db.close());
  db.exec(`CREATE TABLE events (event TEXT, timestamp TEXT, uuid TEXT, properties TEXT);
    CREATE TABLE utc_cuts (cut_at TEXT);`);
  const addEvent = db.prepare("INSERT INTO events VALUES (?, ?, ?, ?)");
  for (const [index, row] of rows.entries()) {
    const { timestamp, id, fields, event = "telemetrika_snapshot", projectId = "handycam", uuid = `${index}` } = row;
    addEvent.run(event, timestamp, uuid, JSON.stringify({ project_id: projectId, installation_id: id, fields }));
  }
  const addCut = db.prepare("INSERT INTO utc_cuts VALUES (?)");
  for (let day = 0; day < 90; day++) addCut.run(subtractDays(midnight(asOf), day));

  db.function("now", () => asOf);
  db.function("toStartOfDay", (timestamp, _zone) => midnight(timestamp));
  db.function("subtractDays", subtractDays);
  db.function("toString", (value) => String(value));
  const jsonFunction = (name, convert) => db.function(name, (json, key) => convert(JSON.parse(json || "{}")[key]));
  jsonFunction("JSONExtractRaw", (value) => JSON.stringify(value) ?? "");
  jsonFunction("JSONExtractString", (value) => typeof value === "string" ? value : "");
  jsonFunction("JSONExtractInt", (value) => Number.isInteger(value) ? value : 0);
  jsonFunction("JSONExtractFloat", (value) => typeof value === "number" ? value : 0);
  jsonFunction("JSONType", jsonType);

  // Translate only ClickHouse's array expansion to SQLite table functions.
  const sqliteGroup = (group) => `SELECT config_version,
      '${group}.' || entry.key AS setting,
      entry.json -> entry.fullkey AS value
    FROM configured
    CROSS JOIN json_each(nullIf(JSONExtractRaw(snapshot_fields, '${group}'), '')) AS entry`;
  return (key) => {
    let query = queries[key].replace(calendarQuery, "SELECT cut_at FROM utc_cuts");
    for (const group of snapshotSettingGroups) query = query.replace(snapshotGroupEntries(group), sqliteGroup(group));
    return db.prepare(query).all().map((row) => ({ ...row }));
  };
}

test("reports HandyCam effect settings and counts explicit false flags", (t) => {
  const run = runQueries(t, [
    { id: "a", timestamp: asOf, fields: { config_version: 4, effect_flags: { idle_enabled: false }, effect_settings: { camera_sway_mode: "lead", idle_intensity: 0 } } },
    { id: "b", timestamp: asOf, fields: { config_version: 4, effect_flags: { idle_enabled: null }, effect_settings: { camera_sway_mode: "lead", idle_intensity: null } } },
  ]);
  assert.deepEqual(run("feature-flags"), [
    { config_version: 4, feature: "effect_flags.idle_enabled", enabled: 0, disabled: 1, reporting_installations: 1, enabled_percent: 0 },
  ]);
  assert.deepEqual(run("effect-settings"), [
    { config_version: 4, setting: "effect_settings.camera_sway_mode", value: '"lead"', installations: 2 },
    { config_version: 4, setting: "effect_settings.idle_intensity", value: "0", installations: 1 },
  ]);
});

test("uses the last complete snapshot for each installation and keeps settings separated by schema", (t) => {
  const run = runQueries(t, [
    { id: "updated", timestamp: "2026-05-20T00:00:00.000Z", fields: { minecraft_version: "1.21.4", mod_version: "2.0", config_version: 3, effects_enabled: true, master_intensity: 1.4 } },
    { id: "updated", timestamp: "2026-05-30T00:00:00.000Z", fields: { minecraft_version: "1.21.10", loader: "fabric", mod_version: "2.1", config_version: 4, effects_enabled: false, master_intensity: 0, experimental_features: { pan: null, sway: false } } },
    { id: "steady", timestamp: "2026-05-28T00:00:00.000Z", fields: { minecraft_version: "1.21.4", loader: "forge", mod_version: "2.0", config_version: 4, effects_enabled: true, master_intensity: 1.2, experimental_features: { pan: true, sway: "true" } } },
    { id: "hidden", timestamp: "2026-05-20T00:00:00.000Z", fields: { minecraft_version: "26.3", loader: "neoforge", mod_version: "hidden", config_version: 4, effects_enabled: true, master_intensity: 1.5 } },
    { id: "hidden", timestamp: "2026-05-29T00:00:00.000Z", fields: { minecraft_version: null, mod_version: null, config_version: 4, effects_enabled: null, master_intensity: null } },
    { id: "expired", timestamp: subtractDays(asOf, 30), fields: { minecraft_version: "expired" } },
    { id: "unknown-schema", timestamp: asOf, fields: { minecraft_version: "custom", mod_version: "2.0", config_version: "4", effects_enabled: true, master_intensity: 9 } },
    { id: "tie", timestamp: asOf, uuid: "tie-b", fields: { minecraft_version: "1.21.10", loader: "fabric", mod_version: "2.1", config_version: 3, effects_enabled: false, master_intensity: 2 } },
    { id: "tie", timestamp: asOf, uuid: "tie-a", fields: { minecraft_version: "older-tie" } },
    { id: "null", timestamp: asOf, fields: { minecraft_version: null, loader: null, mod_version: null } },
    { id: "future", timestamp: "2026-06-01T10:00:00.001Z", fields: { minecraft_version: "future" } },
    { id: "other-project", timestamp: asOf, projectId: "ticks", fields: { minecraft_version: "other" } },
    { id: "other-event", timestamp: asOf, event: "other", fields: { minecraft_version: "other" } },
    { id: "", timestamp: asOf, fields: { minecraft_version: "no-id" } },
  ]);
  assert.deepEqual(run("active-installations"), [{ active_installations: 6 }]);
  assert.deepEqual(run("minecraft-versions"), [
    { minecraft_version: "1.21.4", installations: 1 },
    { minecraft_version: "1.21.10", installations: 2 },
    { minecraft_version: "custom", installations: 1 },
  ]);
  assert.deepEqual(run("loaders"), [{ loader: "fabric", installations: 2 }, { loader: "forge", installations: 1 }]);
  assert.deepEqual(run("mod-versions"), [{ mod_version: "2.0", installations: 2 }, { mod_version: "2.1", installations: 2 }]);
  assert.deepEqual(run("minecraft-loader-pairs"), [
    { minecraft_version: "1.21.10", loader: "fabric", installations: 2 },
    { minecraft_version: "1.21.4", loader: "forge", installations: 1 },
  ]);
  assert.deepEqual(run("feature-flags"), [
    { config_version: 3, feature: "effects_enabled", enabled: 0, disabled: 1, reporting_installations: 1, enabled_percent: 0 },
    { config_version: 4, feature: "effects_enabled", enabled: 1, disabled: 1, reporting_installations: 2, enabled_percent: 50 },
    { config_version: 4, feature: "experimental_features.pan", enabled: 1, disabled: 0, reporting_installations: 1, enabled_percent: 100 },
    { config_version: 4, feature: "experimental_features.sway", enabled: 0, disabled: 1, reporting_installations: 1, enabled_percent: 0 },
  ]);
  assert.deepEqual(run("master-intensity"), [
    { config_version: 3, master_intensity: 2, installations: 1 },
    { config_version: 4, master_intensity: 0, installations: 1 },
    { config_version: 4, master_intensity: 1.2, installations: 1 },
  ]);
});

test("recomputes the rolling window at each UTC midnight, including version changes and expiry", (t) => {
  const run = runQueries(t, [
    { id: "expires", timestamp: "2026-04-20T00:00:00.000Z", fields: { mod_version: "expired" } },
    { id: "upgrades", timestamp: "2026-05-01T00:00:00.000Z", fields: { mod_version: "2.0" } },
    { id: "upgrades", timestamp: "2026-05-20T00:00:00.000Z", fields: { mod_version: "2.1" } },
    { id: "upgrades", timestamp: "2026-05-31T23:00:00.000Z", fields: { mod_version: null } },
    { id: "new", timestamp: "2026-06-01T00:00:00.000Z", fields: { mod_version: "2.2" } },
  ]);
  const active = run("active-history");
  assert.equal(active.length, 90);
  assert.equal(active[0].as_of_utc, subtractDays(midnight(asOf), 89));
  const day = (date) => active.find(({ as_of_utc }) => as_of_utc.startsWith(date));
  assert.equal(day("2026-05-19").active_installations, 2);
  assert.equal(day("2026-05-19").window_coverage, "partial");
  assert.equal(day("2026-05-20").active_installations, 1);
  assert.equal(day("2026-05-20").window_coverage, "complete");
  assert.equal(day("2026-06-01").active_installations, 2);

  const versions = run("mod-version-history");
  const versionsOn = (date) => versions.filter(({ as_of_utc }) => as_of_utc.startsWith(date)).map(({ mod_version }) => mod_version);
  assert.deepEqual(versionsOn("2026-05-19"), ["2.0", "expired"]);
  assert.deepEqual(versionsOn("2026-05-20"), ["2.1"]);
  assert.deepEqual(versionsOn("2026-06-01"), ["2.2"]);
});

test("marks every history window partial when the project has no stored reports", (t) => {
  const run = runQueries(t, []);
  const history = run("active-history");
  assert.equal(history.length, 90);
  assert.ok(history.every(({ window_coverage, active_installations }) => window_coverage === "partial" && active_installations === 0));
  assert.deepEqual(run("feature-flags"), []);
  assert.deepEqual(run("master-intensity"), []);
});
