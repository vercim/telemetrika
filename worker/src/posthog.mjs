import { readJson } from "./json.mjs";

const HOSTS = { eu: "eu.i.posthog.com", us: "us.i.posthog.com" };
const SDK = "telemetrika-worker/0.1.0";

function eventId(now) {
  const time = now.toString(16).padStart(12, "0");
  const random = crypto.randomUUID();
  return time.slice(0, 8) + "-" + time.slice(8) + "-7" + random.slice(15);
}

export async function capture(snapshot, env, send, receivedAt) {
  const { POSTHOG_REGION: region, POSTHOG_PROJECT_TOKEN: token } = env;
  if (!Object.hasOwn(HOSTS, region) || typeof token !== "string" || !/^phc_[!-~]+$/.test(token)) {
    return false;
  }
  const timestamp = new Date(receivedAt).toISOString();
  const uuid = eventId(receivedAt);
  const event = {
    event: "telemetrika_snapshot",
    uuid,
    distinct_id: snapshot.project_id + ":" + snapshot.installation_id,
    timestamp,
    options: { process_person_profile: false, disable_skew_correction: true },
    properties: {
      ...snapshot,
      $geoip_disable: true,
      ...(env.COUNT_IN_STATISTICS === true ? { authorized: true } : {}),
    },
  };

  const response = await send("https://" + HOSTS[region] + "/i/v1/analytics/events", {
    method: "POST",
    redirect: "manual",
    signal: AbortSignal.timeout(5000),
    headers: {
      Authorization: "Bearer " + token,
      "Content-Type": "application/json",
      "User-Agent": SDK,
      "PostHog-Sdk-Info": SDK,
      "PostHog-Request-Id": crypto.randomUUID(),
      "PostHog-Attempt": "1",
      "PostHog-Request-Timestamp": new Date().toISOString(),
    },
    body: JSON.stringify({ created_at: timestamp, batch: [event] }),
  });
  if (!response.ok) {
    void response.body?.cancel().catch(() => {});
    return false;
  }
  const ack = await readJson(response, 16384);
  const result = ack?.results?.[uuid]?.result;
  return result === "ok" || result === "warning";
}
