import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { createPilotRuntime } from "./pilot-runtime.mjs";

const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));
const fixture = await readFile(path("../../fixtures/handycam-v1.json"), "utf8");
const snapshot = JSON.parse(fixture);

test("runs the production entry point through workerd against a local PostHog substitute", { timeout: 20000 }, async () => {
  const app = createPilotRuntime({ limit: 5 });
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
    const snapshots = ["handycam", "dragit", "ticks"].map((project_id) => ({ ...snapshot, project_id }));
    for (const report of snapshots) {
      assert.equal((await post(JSON.stringify(report))).status, 204);
    }

    const captured = await (await posthog.fetch("https://test.local/captured")).json();
    assert.doesNotMatch(JSON.stringify(captured), /192\.0\.2\.77/);
    assert.deepEqual(captured.map(({ event }) => event.properties),
      snapshots.map((report) => ({ ...report, $geoip_disable: true })));
    assert.deepEqual(captured.map(({ event }) => event.distinct_id),
      snapshots.map(({ project_id, installation_id }) => `${project_id}:${installation_id}`));
    for (const { event, headers } of captured) {
      assert.equal(event.options.process_person_profile, false);
      assert.equal(headers["posthog-sdk-info"], "telemetrika-worker/0.1.0");
    }

    await posthog.fetch("https://test.local/stop-ingestion");
    assert.equal((await post(fixture)).status, 503);
    const limited = await post(fixture);
    assert.equal(limited.status, 429);
    assert.equal(limited.headers.get("Retry-After"), "60");
  } finally {
    await app.dispose();
  }
});
