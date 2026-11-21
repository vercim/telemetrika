import { createPilotRuntime } from "./pilot-runtime.mjs";

const app = createPilotRuntime({ https: true, limit: 60, printSnapshots: true });

try {
  const endpoint = new URL("/v1/snapshots", await app.ready);
  console.log(`Local Worker HTTPS receiver: ${endpoint}`);
  console.log("Accepted snapshots are printed here. Press Ctrl+C to stop.");
  await new Promise((resolve) => {
    process.once("SIGINT", resolve);
    process.once("SIGTERM", resolve);
  });
} finally {
  await app.dispose();
}
