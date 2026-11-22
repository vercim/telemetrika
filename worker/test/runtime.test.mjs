import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { createTestRuntime } from "./runtime.mjs";

const snapshot = JSON.parse(await readFile(new URL("../../fixtures/test-project-v1.json", import.meta.url), "utf8"));
snapshot.project_id = "handycam";
const fixture = JSON.stringify(snapshot);

test("runs the production entry point through workerd against a local PostHog substitute", { timeout: 20000 }, async () => {
  const app = createTestRuntime();
  try {
    const receiver = await app.getWorker("telemetrika");
    const posthog = await app.getWorker("posthog-stub");
    const ip = "192.0.2.77";
    const post = (body) => receiver.fetch("https://telemetrika.test/v1/snapshots", {
      method: "POST", body,
      headers: { "Content-Type": "application/json", "CF-Connecting-IP": ip, "X-Forwarded-For": ip },
    });
    const bad = JSON.stringify({ ...snapshot, installation_id: null });
    assert.equal((await post(bad)).status, 400);
    assert.equal((await post(fixture)).status, 204);

    const [captured, ...extra] = await (await posthog.fetch("https://test.local/captured")).json();
    assert.equal(extra.length, 0);
    assert.doesNotMatch(JSON.stringify(captured), /192\.0\.2\.77/);
    assert.deepEqual(captured.event.properties, { ...snapshot, $geoip_disable: true });
    assert.equal(captured.event.options.process_person_profile, false);
    assert.equal(captured.headers["posthog-sdk-info"], "telemetrika-worker/0.1.0");

    await posthog.fetch("https://test.local/stop-ingestion");
    assert.equal((await post(fixture)).status, 503);
    const limited = await post(fixture);
    assert.equal(limited.status, 429);
    assert.equal(limited.headers.get("Retry-After"), "60");
  } finally {
    await app.dispose();
  }
});
