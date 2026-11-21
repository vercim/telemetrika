# Telemetrika receiver

The Cloudflare Worker handles `POST /v1/snapshots` for `handycam`. It accepts up to 4 KiB of UTF-8 JSON and checks the required UUID v4 and the three pilot field names. Reported versions are bounded strings and `loader` is one of `fabric`, `forge` and `neoforge`. A snapshot must report at least one field. Each field may be missing or explicitly `null`.

The example Cloudflare binding limits requests to 60 per minute per source at each Cloudflare location. The Worker returns `429` with `Retry-After: 60` when that binding rejects a request. Reserve a unique rate-limit namespace in your Cloudflare account before deploying.

The Worker assigns a timestamp at receipt and sends `telemetrika_snapshot` through [PostHog Capture v1](https://posthog.com/docs/api/capture-v1). The event carries a fresh UUID and uses `project_id:installation_id` as its distinct ID. Its `properties.fields` preserves the snapshot as received. The Worker returns `204` after the matching event receives an `ok` or `warning`. An unreachable service, timeout, or missing or negative acknowledgement returns `503`.

## Verify locally

Run from the `worker` directory with Node.js 24.

```powershell
npm ci
npm test
npm run check:worker
```

The workerd integration test sends the shared HandyCam fixture, inspects the captured event in a local PostHog substitute and exercises a downstream outage. The Java tests verify that the client serializer produces the same fixture.

To try the input validation by hand, run `npm run dev` in one terminal and send this request from another. It should return `400` with `invalid_snapshot`.

```powershell
curl.exe -i -H "Content-Type: application/json" --data-binary "{}" http://127.0.0.1:8787/v1/snapshots
```

## Connect a PostHog test project

Set `POSTHOG_REGION` to `eu` or `us` and supply `POSTHOG_PROJECT_TOKEN` as a Worker secret. For local development, both can be set in the ignored `.dev.vars` file. Pick the region of the project that issued the token.

The outgoing request uses a fresh set of headers. The source address is used only as the Cloudflare rate limit key; player headers and addresses are excluded from the event. The Worker sends `$geoip_disable: true` and disables person processing.

Before accepting player traffic, enable [Discard client IP data](https://posthog.com/docs/privacy/data-storage) in the PostHog project and verify a synthetic event in the project's event view. Confirm the fixture fields, server timestamp and absence of `$ip` and generated `$geoip_*` properties. PostHog can acknowledge a well-formed token that does not match a project, so confirm that the event is visible in the intended project as part of this check.
