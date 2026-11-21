import { readdir } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { convertV4MiniflareOptions, Miniflare } from "miniflare";

const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));
const modules = ["worker.mjs", ...(await readdir(path("../src")))
  .filter((name) => name.endsWith(".mjs") && name !== "worker.mjs")];

export function createPilotRuntime({ https = false, limit = 3, printSnapshots = false } = {}) {
  return new Miniflare(convertV4MiniflareOptions({
    host: "127.0.0.1",
    port: 0,
    https,
    workers: [
      {
        name: "telemetrika",
        modulesRoot: path("../src"),
        modules: modules.map((name) => ({ type: "ESModule", path: path(`../src/${name}`) })),
        compatibilityDate: "2026-04-01",
        bindings: { POSTHOG_REGION: "eu", POSTHOG_PROJECT_TOKEN: "phc_test_only" },
        ratelimits: { SNAPSHOT_LIMIT: { namespace_id: "1", simple: { limit, period: 60 } } },
        outboundService: "posthog-stub",
      },
      {
        name: "posthog-stub",
        scriptPath: path("./posthog-stub.mjs"),
        modules: true,
        bindings: { PRINT_SNAPSHOTS: printSnapshots },
      },
    ],
  }));
}
