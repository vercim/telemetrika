import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { createWorker } from "../src/worker.mjs";

const snapshot = JSON.parse(await readFile(new URL("../../src/test/resources/test.json", import.meta.url), "utf8"));
snapshot.project_id = "handycam";
const fixture = JSON.stringify(snapshot);
const legacySnapshot = JSON.parse(await readFile(new URL("./test.json", import.meta.url), "utf8"));
legacySnapshot.project_id = snapshot.project_id;
const ip = "192.0.2.42";
const token = "phc_test_only";
const env = {
  POSTHOG_REGION: "eu",
  POSTHOG_PROJECT_TOKEN: token,
  SNAPSHOT_LIMIT: { limit: async () => ({ success: true }) },
};

function request(body = fixture, headers = {}) {
  return new Request("https://telemetrika.test/v1/snapshots", {
    method: "POST", body, headers: { "Content-Type": "application/json", ...headers },
    ...(typeof body === "string" ? {} : { duplex: "half" }),
  });
}

function noCapture() {
  assert.fail("Invalid requests must not reach PostHog");
}

function acknowledge(init, result = "ok") {
  const [event] = JSON.parse(init.body).batch;
  return Response.json({ results: { [event.uuid]: { result } } });
}

test("waits for the matching PostHog result and sends only the test properties", async () => {
  const before = Date.now();
  const entered = Promise.withResolvers();
  const release = Promise.withResolvers();
  const worker = createWorker(async (url, init) => {
    entered.resolve({ url, init });
    await release.promise;
    return acknowledge(init);
  });
  const incoming = request(fixture, {
    "CF-Connecting-IP": ip, "X-Forwarded-For": ip,
    "User-Agent": "player-agent", "Cookie": "player-cookie", "Authorization": "player-auth",
  });
  let finished = false;
  const pending = worker.fetch(incoming, {
    ...env, SNAPSHOT_LIMIT: { async limit({ key }) { return { success: key === ip }; } },
  }).then((response) => { finished = true; return response; });
  const { url, init } = await entered.promise;
  assert.equal(finished, false);
  assert.equal(url, "https://eu.i.posthog.com/i/v1/analytics/events");
  assert.equal(init.method, "POST");
  assert.equal(init.redirect, "manual");
  assert.equal(init.headers.Authorization, "Bearer " + token);
  assert.equal(init.headers["User-Agent"], "telemetrika-worker/0.1.0");
  assert.doesNotMatch(JSON.stringify(init.headers) + init.body, /192\.0\.2\.42|player-agent|player-cookie|player-auth/);

  const { batch, created_at } = JSON.parse(init.body);
  assert.equal(batch.length, 1);
  const [event] = batch;
  assert.equal(event.event, "telemetrika_snapshot");
  assert.match(event.uuid, /^[\da-f]{8}-[\da-f]{4}-7[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/);
  assert.equal(event.distinct_id, "handycam:" + snapshot.installation_id);
  assert.notEqual(event.uuid, snapshot.installation_id);
  assert.ok(Date.parse(event.timestamp) >= before && Date.parse(event.timestamp) <= Date.now());
  assert.equal(event.timestamp, created_at);
  assert.deepEqual(event.properties, { ...snapshot, $geoip_disable: true });
  assert.deepEqual(event.options, { process_person_profile: false, disable_skew_correction: true });
  release.resolve();
  assert.equal((await pending).status, 204);
});

test("adds the statistics marker only when explicitly enabled by the receiver", async () => {
  const properties = [];
  const worker = createWorker(async (_url, init) => {
    properties.push(JSON.parse(init.body).batch[0].properties);
    return acknowledge(init);
  });
  for (const enabled of [undefined, false, "true", true]) {
    assert.equal((await worker.fetch(request(), { ...env, COUNT_IN_STATISTICS: enabled })).status, 204);
  }
  const unmarked = { ...snapshot, $geoip_disable: true };
  assert.equal((await worker.fetch(request(JSON.stringify({ ...snapshot, authorized: true })), env)).status, 400);
  assert.deepEqual(properties, [unmarked, unmarked, unmarked, { ...unmarked, authorized: true }]);
});

test("preserves explicit null and absent fields", async () => {
  const fields = {
    minecraft_version: null,
    settings: { master_intensity: null },
    experimental_features: { walk_bob: { enabled: null, intensity: 0 }, bow_crosshair_shrink: null },
  };
  const worker = createWorker(async (_url, init) => {
    assert.deepEqual(JSON.parse(init.body).batch[0].properties.fields, fields);
    return acknowledge(init, "warning");
  });
  assert.equal((await worker.fetch(request(JSON.stringify({ ...snapshot, fields })), env)).status, 204);
});

test("preserves Handycam config versions from 5 onward and accepts partial snapshots", async () => {
  const { minecraft_version, loader, mod_version } = snapshot.fields;
  const { config_version, ...legacyFields } = legacySnapshot.fields;
  const samples = [
    { ...snapshot, fields: { minecraft_version, loader, mod_version } },
    snapshot,
    { ...snapshot, fields: { ...snapshot.fields, config_version: 6 } },
    { ...snapshot, fields: { ...snapshot.fields, config_version: 42 } },
    { ...legacySnapshot, fields: legacyFields },
    { ...snapshot, fields: { experimental_features: { walk_bob: false, feature_a: true } } },
  ];
  const captured = [];
  const worker = createWorker(async (_url, init) => {
    const [event] = JSON.parse(init.body).batch;
    captured.push(event.properties);
    return acknowledge(init);
  });
  for (const sample of samples) {
    assert.equal((await worker.fetch(request(JSON.stringify(sample)), env)).status, 204);
  }
  assert.deepEqual(captured, samples.map((sample) => ({ ...sample, $geoip_disable: true })));
});

test("rejects invalid setting values and undeclared settings", async () => {
  const worker = createWorker(noCapture);
  for (const fields of [
    { config_version: 4 }, { config_version: 5.5 }, { config_version: "5" },
    { config_version: Number.MAX_SAFE_INTEGER + 1 }, { telemetry_enabled: true },
    { settings: {} }, { settings: { intensity: 1 } }, { settings: { master_intensity: "1.6" } },
    { settings: { master_intensity: -1 } }, { settings: { master_intensity: 1001 } },
    { experimental_features: [] }, { experimental_features: { walk_bob: [] } },
    { experimental_features: { walk_bob: {} } }, { experimental_features: { walk_bob: { enabled: 1 } } },
    { experimental_features: { walk_bob: { intensity: 1001 } } },
    { experimental_features: { bow_crosshair_shrink: { amount: -1 } } },
    { experimental_features: { bow_draw_tilt: { amount: 1 } } },
    { experimental_features: { unknown_feature: { enabled: true } } },
    { effects_enabled: "false" }, { master_intensity: -1 }, { master_intensity: 1001 },
    { effect_flags: [] }, { effect_flags: {} }, { effect_flags: { idle_enabled: 1 } },
    { effect_flags: { unknown_flag: true } }, { effect_settings: { player_name: "Probe" } },
    { effect_settings: { noise_octaves: 2.5 } }, { effect_settings: { noise_octaves: 33 } },
    { effect_settings: { bow_recoil_decay: "9" } }, { effect_settings: { camera_sway_mode: "other" } },
    { effect_settings: { eat_sway_direction: { value: "left" } } },
  ]) {
    assert.equal((await worker.fetch(request(JSON.stringify({ ...snapshot, fields })), env)).status, 400);
  }
});

test("rejects missing and invalid installation IDs", async () => {
  const worker = createWorker(noCapture);
  for (const installation_id of [undefined, null, 7, "bad", snapshot.installation_id + "\n",
    "701c5de9-0753-1cb5-a26a-32817bbcb017", "701c5de9-0753-4cb5-726a-32817bbcb017"]) {
    const payload = JSON.stringify({ ...snapshot, installation_id });
    assert.equal((await worker.fetch(request(payload), env)).status, 400);
  }
});

test("rejects unknown projects, fields and invalid types", async () => {
  const worker = createWorker(noCapture);
  for (const value of [null, [], { ...snapshot, project_id: "__proto__" }, { ...snapshot, timestamp: 0 },
    ...[null, [], {}, { ip }, { loader: false }, { loader: "quilt" }, { mod_version: "1".repeat(65) },
      { minecraft_version: {} }].map((fields) => ({ ...snapshot, fields }))]) {
    assert.equal((await worker.fetch(request(JSON.stringify(value)), env)).status, 400);
  }
});

test("validates media type, UTF-8 and a byte limit even for streams", async () => {
  const worker = createWorker(noCapture);
  assert.equal((await worker.fetch(request(fixture, { "Content-Type": "text/plain" }), env)).status, 415);
  assert.equal((await worker.fetch(request(fixture, { "Content-Encoding": "gzip" }), env)).status, 415);
  assert.equal((await worker.fetch(request("{"), env)).status, 400);
  assert.equal((await worker.fetch(request(new Uint8Array([0xff])), env)).status, 400);
  assert.equal((await worker.fetch(request(fixture, { "Content-Length": "4097" }), env)).status, 413);

  const body = new ReadableStream({
    start(controller) {
      const chunk = new TextEncoder().encode("я".repeat(1050));
      controller.enqueue(chunk);
      controller.enqueue(chunk);
      controller.close();
    },
  });
  assert.equal((await worker.fetch(request(body), env)).status, 413);
});

test("limits requests and fails closed if the rate limiter is unavailable", async (t) => {
  const log = t.mock.method(console, "error", () => {});
  const worker = createWorker(noCapture);
  const rateLimited = await worker.fetch(request(), {
    ...env, SNAPSHOT_LIMIT: { limit: async () => ({ success: false }) },
  });
  assert.equal(rateLimited.status, 429);
  assert.equal(rateLimited.headers.get("Retry-After"), "60");
  assert.equal((await worker.fetch(request(), { ...env, SNAPSHOT_LIMIT: undefined })).status, 503);
  assert.deepEqual(log.mock.calls.map((call) => call.arguments), [[{ status: 503, error: "rate_limiter_unavailable" }]]);
});

test("rejects unknown routes and unsupported methods", async () => {
  const worker = createWorker(noCapture);
  assert.equal((await worker.fetch(new Request("https://telemetrika.test/other"), env)).status, 404);
  const wrongMethod = await worker.fetch(new Request("https://telemetrika.test/v1/snapshots"), env);
  assert.equal(wrongMethod.status, 405);
  assert.equal(wrongMethod.headers.get("Allow"), "POST");
});

test("never acknowledges timeouts, dropped or retryable events, and missing acknowledgements", async (t) => {
  const log = t.mock.method(console, "error", () => {});
  const sendFailures = [
    async () => { throw new DOMException("Timed out", "TimeoutError"); },
    async () => new Response(null, { status: 429 }),
    async () => new Response(null, { status: 307, headers: { Location: "https://other.test" } }),
    async () => new Response(null, { status: 500 }),
    async () => new Response("not-json"),
    async () => Response.json({ results: { unrelated: { result: "ok" } } }),
    async (_url, init) => acknowledge(init, "drop"),
    async (_url, init) => acknowledge(init, "retry"),
  ];
  for (const send of sendFailures) {
    assert.equal((await createWorker(send).fetch(request(), env)).status, 503);
  }
  const worker = createWorker(noCapture);
  assert.equal((await worker.fetch(request(), { ...env, POSTHOG_REGION: "other" })).status, 503);
  assert.equal((await worker.fetch(request(), { ...env, POSTHOG_PROJECT_TOKEN: undefined })).status, 503);
  assert.equal(log.mock.callCount(), sendFailures.length + 2);
  for (const call of log.mock.calls) {
    assert.deepEqual(call.arguments, [{ status: 503, error: "analytics_unavailable" }]);
  }
});
