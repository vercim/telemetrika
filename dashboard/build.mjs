import { mkdir, writeFile } from "node:fs/promises";
import { dashboardQueries } from "./queries.mjs";

const queries = dashboardQueries(process.argv[2]);
const output = new URL("./build/", import.meta.url);
await mkdir(output, { recursive: true });
await Promise.all(Object.entries(queries).map(([filename, query]) =>
  writeFile(new URL(`${filename}.sql`, output), `${query}\n`, "utf8"),
));
console.log(`Wrote ${Object.keys(queries).length} PostHog queries to dashboard/build/`);
