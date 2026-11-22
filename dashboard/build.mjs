import { mkdir, writeFile } from "node:fs/promises";
import { dashboardQueries } from "./queries.mjs";

const projectId = process.argv[2] ?? "handycam";
const queries = dashboardQueries(projectId);
const directory = projectId === "handycam" ? "build/" : `build/${projectId}/`;
const output = new URL(directory, import.meta.url);
await mkdir(output, { recursive: true });
await Promise.all(Object.entries(queries).map(([filename, query]) =>
  writeFile(new URL(`${filename}.sql`, output), `${query}\n`, "utf8"),
));
console.log(`Wrote ${Object.keys(queries).length} PostHog queries to dashboard/${directory}`);
