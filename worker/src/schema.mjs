const UUID_V4 = /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/i;
const VERSION = /^[0-9][0-9A-Za-z.+_-]*(?: [0-9A-Za-z.+_-]+)*$/;
const isVersion = (value) => typeof value === "string"
  && value.length <= 64 && VERSION.test(value) && value === value.trim();

const projects = new Map([
  ["handycam", new Map([
    ["minecraft_version", isVersion],
    ["loader", (value) => ["fabric", "forge", "neoforge"].includes(value)],
    ["mod_version", isVersion],
  ])],
]);

const isObject = (value) => value !== null && typeof value === "object" && !Array.isArray(value);

export function validateSnapshot(payload) {
  if (!isObject(payload) || Object.keys(payload).length !== 3
      || !["project_id", "installation_id", "fields"].every((key) => Object.hasOwn(payload, key))) {
    return null;
  }
  const { project_id, installation_id, fields } = payload;
  const schema = projects.get(project_id);
  if (!schema || typeof installation_id !== "string" || installation_id.length !== 36
      || !UUID_V4.test(installation_id) || !isObject(fields)) {
    return null;
  }
  const entries = Object.entries(fields);
  if (entries.length === 0 || !entries.every(([key, value]) =>
    schema.has(key) && (value === null || schema.get(key)(value)))) {
    return null;
  }
  return { project_id, installation_id: installation_id.toLowerCase(), fields: Object.fromEntries(entries) };
}
