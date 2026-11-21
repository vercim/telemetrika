import assert from "node:assert/strict";
import { readdir, readFile } from "node:fs/promises";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { convertV4MiniflareOptions, Miniflare } from "miniflare";

const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));
const fixture = await readFile(path("../../fixtures/handycam-v1.json"), "utf8");
const modules = ["worker.mjs", ...(await readdir(path("../src")))
  .filter((name) => name.endsWith(".mjs") && name !== "worker.mjs")];

test("runs the production entry point through workerd against a local PostHog substitute", { timeout: 20000 }, async () => {
  const app = new Miniflare(convertV4MiniflareOptions({
    workers: [
      {
        name: "telemetrika",
        modulesRoot: path("../src"),
        modules: modules.map((name) => ({ type: "ESModule", path: path(`../src/${name}`) })),
        compatibilityDate: "2026-04-01",
        bindings: { POSTHOG_REGION: "eu", POSTHOG_PROJECT_TOKEN: "phc_test_only" },
        ratelimits: { SNAPSHOT_LIMIT: { namespace_id: "1", simple: { limit: 3, period: 60 } } },
        outboundService: "posthog-stub",
      },
      {
        name: "posthog-stub",
        scriptPath: path("./posthog-stub.mjs"),
        modules: true,
      },
    ],
  }));
  try {
    const receiver = await app.getWorker("telemetrika");
    const posthog = await app.getWorker("posthog-stub");
    const ip = "192.0.2.77";
    const post = (body) => receiver.fetch("https://telemetrika.test/v1/snapshots", {
      method: "POST", body,
      headers: { "Content-Type": "application/json", "CF-Connecting-IP": ip, "X-Forwarded-For": ip },
    });
    const bad = JSON.stringify({ ...JSON.parse(fixture), installation_id: null });
    assert.equal((await post(bad)).status, 400);
    assert.equal((await post(fixture)).status, 204);

    const [captured, ...extra] = await (await posthog.fetch("https://test.local/captured")).json();
    assert.equal(extra.length, 0);
    assert.doesNotMatch(JSON.stringify(captured), /192\.0\.2\.77/);
    assert.deepEqual(captured.event.properties, { ...JSON.parse(fixture), $geoip_disable: true });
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
