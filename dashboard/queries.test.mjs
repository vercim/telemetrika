import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { calendarQuery, dashboardQueries, experimentalFeatureEntries, historyPropertyFilters, snapshotFilters } from "./queries.mjs";

const asOf = "2026-06-01T10:00:00.000Z";
const midnight = (timestamp) => `${timestamp.slice(0, 10)}T00:00:00.000Z`;
const subtractDays = (timestamp, days) => new Date(Date.parse(timestamp) - days * 86_400_000).toISOString();
const queries = dashboardQueries("test");

function jsonType(value) {
  if (value === null || value === undefined) return "Null";
  if (typeof value !== "number") return typeof value;
  if (!Number.isInteger(value)) return "Double";
  return value < 0 ? "Int64" : "UInt64";
}

function runQueries(t, rows, propertyFilter = "1") {
  const db = new DatabaseSync(":memory:");
  t.after(() => db.close());
  db.exec(`CREATE TABLE events (event TEXT, timestamp TEXT, uuid TEXT, properties TEXT);
    CREATE TABLE utc_buckets (bucket_start TEXT, next_bucket TEXT, range_end TEXT);`);
  const addEvent = db.prepare("INSERT INTO events VALUES (?, ?, ?, ?)");
  for (const [index, row] of rows.entries()) {
    const { timestamp, id, fields, event = "telemetrika_snapshot", projectId = "test", uuid = `${index}` } = row;
    const authorized = Object.hasOwn(row, "authorized") ? row.authorized : true;
    addEvent.run(event, timestamp, uuid, JSON.stringify({ project_id: projectId, installation_id: id, fields, authorized }));
  }
  const addBucket = db.prepare("INSERT INTO utc_buckets VALUES (?, ?, ?)");
  for (let day = 0; day < 90; day++) {
    addBucket.run(subtractDays(midnight(asOf), day), subtractDays(midnight(asOf), day - 1), asOf);
  }

  db.function("now", () => asOf);
  db.function("least", (a, b) => a < b ? a : b);
  db.function("toStartOfDay", (timestamp, _zone) => midnight(timestamp));
  db.function("subtractDays", subtractDays);
  db.function("toString", (value) => String(value));
  const jsonFunction = (name, convert) => db.function(name, (json, key) => convert(JSON.parse(json || "{}")?.[key]));
  jsonFunction("JSONExtractRaw", (value) => JSON.stringify(value) ?? "");
  jsonFunction("JSONExtractString", (value) => typeof value === "string" ? value : "");
  jsonFunction("JSONExtractInt", (value) => Number.isInteger(value) ? value : 0);
  jsonFunction("JSONExtractFloat", (value) => typeof value === "number" ? value : 0);
  jsonFunction("JSONType", jsonType);

  // Translate ClickHouse array expansion to SQLite.
  const sqliteFeatures = `SELECT installation_id, entry.key AS feature,
      entry.json -> entry.fullkey AS value
    FROM configured
    CROSS JOIN json_each(nullIf(JSONExtractRaw(snapshot_fields, 'experimental_features'), '')) AS entry`;
  return (key) => {
    const query = queries[key]
      .replace(calendarQuery, "SELECT * FROM utc_buckets")
      .replace(snapshotFilters, `timestamp > subtractDays(now(), 30) AND (${propertyFilter})`)
      .replace(historyPropertyFilters, propertyFilter)
      .replace(experimentalFeatureEntries, sqliteFeatures);
    return db.prepare(query).all().map((row) => ({ ...row }));
  };
}

test("groups installations by reported experimental feature states", (t) => {
  const run = runQueries(t, [
    { id: "a", timestamp: asOf, fields: { config_version: 4, experimental_features: { walk_bob: false, bow_draw_tilt: false } } },
    { id: "b", timestamp: asOf, fields: { config_version: 4, experimental_features: {
      walk_bob: { enabled: true, intensity: 0 }, bow_draw_tilt: { enabled: true },
    } } },
    { id: "c", timestamp: asOf, fields: { config_version: 4, experimental_features: {
      walk_bob: { enabled: false }, bow_draw_tilt: { enabled: null },
    } } },
    { id: "d", timestamp: asOf, fields: { config_version: 4, effect_flags: { idle_enabled: true } } },
    { id: "e", timestamp: asOf, fields: { config_version: 4, experimental_features: {
      walk_bob: { enabled: false, intensity: 1 }, bow_crosshair_shrink: { enabled: false, amount: 0.75 },
    } } },
    { id: "f", timestamp: asOf, fields: { config_version: 4, experimental_features: {
      walk_bob: { intensity: 1 }, bow_crosshair_shrink: { enabled: "true" },
    } } },
    { id: "g", timestamp: asOf, fields: { config_version: 4, experimental_features: { walk_bob: true } } },
  ]);
  assert.deepEqual(run("experimental-features"), [
    { segment: "All disabled", installations: 1 },
    { segment: "bow_draw_tilt", installations: 1 },
    { segment: "walk_bob", installations: 1 },
  ]);
});

test("averages rounded Handycam slider positions within the 0–200 range", (t) => {
  const run = runQueries(t, [0, 1, 3.2, 4, "1.6", null].map((master_intensity, index) => ({
    id: String(index), timestamp: asOf, fields: { config_version: 6, settings: { master_intensity } },
  })));
  assert.deepEqual(run("master-intensity"), [
    { config_version: 6, average_master_intensity_percent: 115.8 },
  ]);
});

test("groups intensity by the latest config version for each installation", (t) => {
  const run = runQueries(t, [
    { id: "updated", timestamp: subtractDays(asOf, 1), fields: { config_version: 5, settings: { master_intensity: 1 } } },
    { id: "updated", timestamp: asOf, fields: { config_version: 6, settings: { master_intensity: 2 } } },
    { id: "steady", timestamp: asOf, fields: { config_version: 5, settings: { master_intensity: 1.6 } } },
  ]);
  assert.deepEqual(run("master-intensity"), [
    { config_version: 5, average_master_intensity_percent: 100 },
    { config_version: 6, average_master_intensity_percent: 125 },
  ]);
});

test("uses the last complete snapshot for each installation and keeps settings separated by schema", (t) => {
  const run = runQueries(t, [
    { id: "updated", timestamp: "2026-05-20T00:00:00.000Z", fields: { minecraft_version: "1.21.4", mod_version: "2.0", config_version: 3, effects_enabled: true, master_intensity: 1.4 } },
    { id: "updated", timestamp: "2026-05-30T00:00:00.000Z", fields: { minecraft_version: "1.21.10", loader: "fabric", mod_version: "2.1", config_version: 4, master_intensity: 9, settings: { master_intensity: 0 }, experimental_features: { pan: null, sway: false } } },
    { id: "steady", timestamp: "2026-05-28T00:00:00.000Z", fields: { minecraft_version: "1.21.4", loader: "forge", mod_version: "2.0", config_version: 4, settings: { master_intensity: 1.2 }, experimental_features: { walk_bob: { enabled: true }, bow_draw_tilt: { enabled: "true" } } } },
    { id: "hidden", timestamp: "2026-05-20T00:00:00.000Z", fields: { minecraft_version: "26.3", loader: "neoforge", mod_version: "hidden", config_version: 4, effects_enabled: true, master_intensity: 1.5 } },
    { id: "hidden", timestamp: "2026-05-29T00:00:00.000Z", fields: { minecraft_version: null, mod_version: null, config_version: 4, master_intensity: 9 } },
    { id: "expired", timestamp: subtractDays(asOf, 30), fields: { minecraft_version: "expired" } },
    { id: "unknown-schema", timestamp: asOf, fields: { minecraft_version: "custom", mod_version: "2.0", config_version: "4", settings: { master_intensity: 9 } } },
    { id: "tie", timestamp: asOf, uuid: "tie-b", fields: { minecraft_version: "1.21.10", loader: "fabric", mod_version: "2.1", config_version: 3, settings: { master_intensity: 2 } } },
    { id: "tie", timestamp: asOf, uuid: "tie-a", fields: { minecraft_version: "older-tie" } },
    { id: "null", timestamp: asOf, fields: { minecraft_version: null, loader: null, mod_version: null } },
    { id: "future", timestamp: "2026-06-01T10:00:00.001Z", fields: { minecraft_version: "future" } },
    { id: "other-project", timestamp: asOf, projectId: "test-2", fields: { minecraft_version: "other" } },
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
  assert.deepEqual(run("experimental-features"), [
    { segment: "walk_bob", installations: 1 },
  ]);
  assert.deepEqual(run("master-intensity"), [
    { config_version: 3, average_master_intensity_percent: 125 },
    { config_version: 4, average_master_intensity_percent: 37.5 },
  ]);
});

test("counts full UTC days before midnight and the current day through now", (t) => {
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
  assert.equal(day("2026-05-18").window_coverage, "partial");
  assert.equal(day("2026-05-19").window_coverage, "complete");
  assert.equal(day("2026-05-20").active_installations, 1);
  assert.equal(day("2026-05-20").window_coverage, "complete");
  assert.equal(day("2026-05-31").active_installations, 1);
  assert.equal(day("2026-06-01").active_installations, 2);
});

test("includes late reports on their own day and matches the live rolling count", (t) => {
  const run = runQueries(t, [
    { id: "expires", timestamp: subtractDays(asOf, 30) },
    { id: "late", timestamp: "2026-05-31T23:59:59.999Z" },
    { id: "today", timestamp: "2026-06-01T09:00:00.000Z" },
    { id: "now", timestamp: asOf },
    { id: "future", timestamp: "2026-06-01T11:00:00.000Z" },
  ]);
  const active = run("active-history");
  assert.equal(active.at(-2).active_installations, 2);
  assert.equal(active.at(-1).active_installations, 3);
  assert.equal(active.at(-1).active_installations, run("active-installations")[0].active_installations);
});

test("uses only explicitly authorized snapshots in every report", (t) => {
  const timestamp = "2026-05-31T00:00:00.000Z";
  const fields = { minecraft_version: "1.21.4", loader: "fabric", mod_version: "2.0", config_version: 4, settings: { master_intensity: 1 }, experimental_features: { walk_bob: { enabled: true } } };
  const live = { id: "live", timestamp, fields, authorized: true };
  const excluded = [undefined, false, null, "true", 1].map((authorized, index) => ({
    id: `unmarked-${index}`, timestamp, fields, authorized,
  }));
  const run = runQueries(t, [live, ...excluded,
    { ...live, timestamp: asOf, fields: { ...fields, mod_version: "test" }, authorized: undefined },
    { ...live, id: "old-test", timestamp: subtractDays(timestamp, 60), authorized: undefined },
  ]);
  const liveOnly = runQueries(t, [live]);
  const reports = Object.keys(queries).filter((report) => report !== "unauthorized-snapshots");
  for (const report of reports) assert.deepEqual(run(report), liveOnly(report), report);
});

test("filters activity properties while retaining the lookback and coverage", (t) => {
  const run = runQueries(t, [
    { id: "baseline", timestamp: "2026-04-01T00:00:00.000Z", fields: { loader: "forge" } },
    { id: "lookback", timestamp: "2026-04-25T00:00:00.000Z", fields: { loader: "fabric" } },
    { id: "filtered", timestamp: "2026-05-08T00:00:00.000Z", fields: { loader: "forge" } },
    { id: "visible", timestamp: "2026-05-09T00:00:00.000Z", fields: { loader: "fabric" } },
  ], "JSONExtractString(JSONExtractRaw(properties, 'fields'), 'loader') = 'fabric'");
  assert.deepEqual(run("active-installations"), [{ active_installations: 1 }]);
  assert.deepEqual(run("active-history").find(({ as_of_utc }) => as_of_utc.startsWith("2026-05-10")), {
    as_of_utc: "2026-05-10T00:00:00.000Z", active_installations: 2, window_coverage: "complete",
  });
});

test("counts unmarked snapshots across project IDs without including other events", (t) => {
  const timestamp = subtractDays(asOf, 60);
  const fields = { mod_version: "1.0.0" };
  const run = runQueries(t, [
    { id: "live", timestamp, fields, authorized: true },
    { id: "legacy", uuid: "1", timestamp, fields, authorized: undefined },
    { id: "false", uuid: "2", timestamp, fields, authorized: false, projectId: "test-2" },
    { id: "string", uuid: "3", timestamp, fields, authorized: "true" },
    { id: "other", timestamp, fields, authorized: undefined, event: "other" },
  ]);
  assert.deepEqual(run("unauthorized-snapshots"), [{ unauthorized_snapshots: 3 }]);
});

test("counts every unauthorized snapshot without a fixed SQL limit", (t) => {
  const run = runQueries(t, Array.from({ length: 1001 }, (_, index) => ({
    id: `unmarked-${index}`, timestamp: asOf, fields: {}, authorized: undefined,
  })));
  assert.deepEqual(run("unauthorized-snapshots"), [{ unauthorized_snapshots: 1001 }]);
});

test("returns zero when there are no unauthorized snapshots", (t) => {
  const run = runQueries(t, [{ id: "live", timestamp: asOf, fields: {}, authorized: true }]);
  assert.deepEqual(run("unauthorized-snapshots"), [{ unauthorized_snapshots: 0 }]);
});

test("marks every history window partial when the project has no authorized reports", (t) => {
  const run = runQueries(t, [{ id: "old-test", timestamp: asOf, fields: {}, authorized: undefined }]);
  const history = run("active-history");
  assert.equal(history.length, 90);
  assert.ok(history.every(({ window_coverage, active_installations }) => window_coverage === "partial" && active_installations === 0));
  assert.deepEqual(run("experimental-features"), []);
  assert.deepEqual(run("master-intensity"), []);
});
