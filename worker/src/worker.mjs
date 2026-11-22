import { BodyTooLarge, readJson } from "./json.mjs";
import { capture } from "./posthog.mjs";
import { validateSnapshot } from "./schema.mjs";

function error(status, code, headers) {
  if (status >= 500) console.error({ status, error: code });
  return Response.json({ error: code }, { status, headers });
}

export function createWorker(send = (url, init) => fetch(url, init)) {
  return {
    async fetch(request, env) {
      const receivedAt = Date.now();
      if (new URL(request.url).pathname !== "/v1/snapshots") return error(404, "not_found");
      if (request.method !== "POST") return error(405, "method_not_allowed", { Allow: "POST" });
      try {
        const key = request.headers.get("CF-Connecting-IP") || "unknown-source";
        if (!(await env.SNAPSHOT_LIMIT.limit({ key })).success) {
          return error(429, "rate_limited", { "Retry-After": "60" });
        }
      } catch {
        return error(503, "rate_limiter_unavailable");
      }

      const contentType = request.headers.get("content-type")?.split(";", 1)[0].trim().toLowerCase();
      const encoding = request.headers.get("content-encoding")?.trim().toLowerCase();
      if (contentType !== "application/json" || (encoding && encoding !== "identity")) {
        return error(415, "unsupported_media_type");
      }

      let payload;
      try {
        payload = await readJson(request, 4096);
      } catch (cause) {
        return cause instanceof BodyTooLarge ? error(413, "body_too_large") : error(400, "invalid_json");
      }
      const snapshot = validateSnapshot(payload);
      if (!snapshot) return error(400, "invalid_snapshot");

      try {
        if (await capture(snapshot, env, send, receivedAt)) return new Response(null, { status: 204 });
      } catch {
        return error(503, "analytics_unavailable");
      }
      return error(503, "analytics_unavailable");
    },
  };
}

export default createWorker();
