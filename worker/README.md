# Handycam snapshot receiver

This optional Cloudflare Worker accepts `POST /v1/snapshots` for `handycam`, checks the payload and forwards one event to PostHog. The [Java client](../docs/INTEGRATION.md) can also use your own HTTPS server.

[Run the tests](#verify-locally) · [Add a project](#add-a-project) · [Run Handycam](#run-handycam-locally) · [Test deployment](#deploy-a-hosted-test-worker-optional) · [Production](#deploy-the-handycam-production-receiver) · [Dashboard](../dashboard/README.md)

## Request and response

Send up to 4 KiB of uncompressed UTF-8 JSON with `Content-Type: application/json`. The top-level keys must be exactly `project_id`, `installation_id` (UUID v4) and `fields` (a nonempty object). Individual fields may be absent or explicitly `null`.

| HTTP status | Meaning |
| --- | --- |
| `204` | PostHog acknowledged this event UUID with `ok` or `warning` |
| `400` | Invalid JSON or a snapshot that fails the [project schema](src/schema.mjs) |
| `404`, `405` | Wrong path or method |
| `413`, `415` | Oversized body or unsupported media type or encoding |
| `429` | Rate limit reached. The Worker sends `Retry-After: 60` |
| `503` | Rate limiter unavailable, invalid analytics configuration or missing downstream acknowledgement |

The [rate limit binding](wrangler.jsonc) allows 60 requests per minute per source at each Cloudflare location. Reserve distinct namespace IDs in your Cloudflare account before deploying.

The [PostHog adapter](src/posthog.mjs) assigns the receipt time and a new event UUID. It sends `telemetrika_snapshot` via [Capture v1](https://posthog.com/docs/api/capture-v1) with `project_id:installation_id` as the distinct ID. `properties.fields` preserves the reported values.

**Keep valid test traffic away from production.** The production Worker marks every accepted snapshot with `properties.authorized: true`. This includes fixtures. Local and hosted test Workers omit the marker. Never set it on synthetic events sent directly to PostHog.

## Handycam fields

Client metadata includes `minecraft_version`, `mod_version` and `loader` (`fabric`, `forge` or `neoforge`).

Handycam reports `config_version` and camera settings from the loaded, migrated config. The receiver accepts integer config versions from 5 onward. A new version number alone requires no schema change. Add new telemetry fields to the receiver before shipping them in Handycam. `settings` contains `master_intensity`. `experimental_features` contains one object per feature (`walk_bob`, `bow_draw_tilt`, and `bow_crosshair_shrink`) with its `enabled` flag and any feature-specific parameters. The receiver validates the allowed keys, types, and numeric range of 0–1000. The collector reports `null` for out-of-range numbers. See the [complete test snapshot](../src/test/resources/test.json).

The receiver also accepts earlier version-only snapshots, legacy Boolean values in `experimental_features`, and the former top-level intensity and effect settings. The [legacy settings fixture](test/test.json) illustrates the old format. Its config version 4 is rejected.

## Add a project

In your own copy of [src/schema.mjs](src/schema.mjs), register a project in `projects`. This entry accepts the basic [theme example](../docs/INTEGRATION.md#receive-a-snapshot).

```js
projects.set("my-app", new Map([
  ["theme", value => value === "light" || value === "dark"],
]));
```

Place it after the `projects` declaration. `matchesFields` already accepts explicit `null` for known keys and rejects unknown keys. Add validators for every extra field and group before enabling them in the client.

1. Test allowed, missing, invalid and unknown fields in [worker.test.mjs](test/worker.test.mjs). Keep shared fixture IDs as `test` and substitute your project ID at the receiver boundary.
2. Run the [local checks](#verify-locally). Configure a separate PostHog test project for manual delivery.
3. Choose your own Worker names, rate-limit namespaces and regional settings in [wrangler.jsonc](wrangler.jsonc). Deploy to your account and give the client the final HTTPS URL including `/v1/snapshots`.
4. Check the event in PostHog before adapting the [dashboard](../dashboard/README.md) to your fields. Keep the production marker off in test environments.

## Verify locally

Run from the `worker` directory with Node.js 24.

```powershell
npm ci
npm test
npm run check:worker
```

The workerd integration test sets the shared fixture's `project_id` to `handycam`, sends it to the receiver, inspects the captured event in a local PostHog substitute and exercises a downstream outage. The Java tests compare the serializer output to the shared fixture.

For HTTP validation, run `npm run dev` in one terminal and send this request from another. Use the port printed after `Ready on`. It should return `400` with `invalid_snapshot`.

```powershell
curl.exe -i -H "Content-Type: application/json" --data-binary "{}" http://127.0.0.1:8787/v1/snapshots
```

## Connect a PostHog test project

Set `POSTHOG_REGION` to `eu` or `us` and supply `POSTHOG_PROJECT_TOKEN` as a Worker secret. For local development, both can be set in the ignored `.dev.vars` file. Pick the region of the project that issued the token.

The outgoing request uses a fresh set of headers. The source address is used only as the Cloudflare rate limit key; player headers and addresses are excluded from the event. The Worker sends `$geoip_disable: true` and disables person processing.

Before accepting player traffic, enable [Discard client IP data](https://posthog.com/docs/privacy/data-storage) in the PostHog project and verify a synthetic event in the project's event view. Confirm the fixture fields, server timestamp and absence of `$ip` and generated `$geoip_*` properties. PostHog can acknowledge a well-formed token that does not match a project, so confirm that the event is visible in the intended project as part of this check.

## Run Handycam locally

Use sibling checkouts of Telemetrika and a Handycam revision with telemetry support. Run `npm ci` in `worker/` with Node.js 24 on first setup. Place these files in `handycam/.gradle/telemetry-local/`.

- `loopback-key.pem` and `loopback.pem` — private key and certificate valid for IP `127.0.0.1`.
- `game-cacerts` — a copy of the game JDK's `lib/security/cacerts` with that certificate imported.

**Check the destination before starting.** Both local commands bind to loopback and omit `authorized`. Valid snapshots can still reach a cloud PostHog project. Set [test credentials](#connect-a-posthog-test-project) explicitly in `.dev.vars`.

| Command | Use | PostHog configuration |
| --- | --- | --- |
| `npm run dev` | HTTP validation with curl | Wrangler defaults, no explicit production file |
| `npm run dev:https` | HTTPS for Handycam | `.dev.vars` if present, otherwise `.env.production` if present |

1. In `telemetrika/worker`, run `npm run dev:https`. Wait for `Ready on https://127.0.0.1:8787`.
2. In Handycam, run `.\gradlew.bat runActiveClient` on Windows or `./gradlew runActiveClient` on macOS/Linux. Enable **General → Telemetry**. Gradle clients use the local receiver by default. Pass `-Ptelemetry=false` to skip delivery.
3. At the main menu, look for `Handycam telemetry snapshot sent (HTTP 204)` in `logs/latest.log`. Check the event in PostHog using the installation ID in `config/handycam-telemetry-test/telemetrika/*.properties`. A successful send starts a seven-day interval for that profile. Changing the port or URL preserves the schedule. A packaged endpoint without a JVM override uses `config/telemetrika/` instead.

Only run one receiver on port 8787. If Wrangler reports a different HTTPS port, replace `8787` in `-PtelemetryEndpoint=https://127.0.0.1:8787/v1/snapshots` and pass it to Gradle. Handycam's `verifyTelemetry` task uses its own temporary HTTPS server and does not require Wrangler.

## Test a Handycam JAR over local HTTPS

Reuse the HTTPS Worker above or start it manually with custom certificate paths.

In `worker/`, configure the PostHog destination for test data in the ignored `.dev.vars` file. Start the local Worker with a certificate for `127.0.0.1` that the game JVM trusts.

```powershell
npm run dev -- --local --port 8787 --local-protocol https --https-key-path path/to/localhost-key.pem --https-cert-path path/to/localhost.pem
```

`npm test` exercises the Worker with a local PostHog substitute. To check delivery from the game, add `-Dhandycam.telemetry.endpoint=https://127.0.0.1:8787/v1/snapshots` to a clean launcher profile's JVM arguments. To trust a local certificate for that launch, import it into a separate Java truststore and add `-Djavax.net.ssl.trustStore=path/to/test-truststore.p12` and `-Djavax.net.ssl.trustStorePassword=YOUR_PASSWORD`.

With telemetry enabled, wait at the main menu and use the installation ID under `config/handycam-telemetry-test/telemetrika/` to find the snapshot. Verify the reported settings and the absence of `authorized`.

## Deploy a hosted test Worker (optional)

The `test` environment deploys `telemetrika-receiver-test` to your account's public `workers.dev` subdomain. It uses the US PostHog region and rate-limit namespace `1002`. Check that the namespace is available in the Cloudflare account and use the token for the US test project with **Discard client IP data** enabled.

From `worker/`, put only `POSTHOG_PROJECT_TOKEN` in the Git-ignored `.dev.vars.test` file. Use the Cloudflare account with Workers write access. The deploy command sends the token as a Worker secret.

If Wrangler needs authorization, run `npx wrangler login --scopes account:read user:read workers_scripts:write` and grant Workers Scripts Write.

```powershell
npm run check:worker -- --env test
npx wrangler whoami
npx wrangler deploy --env test --secrets-file .dev.vars.test
```

Append `/v1/snapshots` to the URL printed by Wrangler. An empty snapshot should return `400` with `invalid_snapshot`.

```powershell
$testUrl = 'https://telemetrika-receiver-test.YOUR_SUBDOMAIN.workers.dev/v1/snapshots'
curl.exe -i -H 'Content-Type: application/json' --data-binary '{}' $testUrl
```

Launch Handycam in a fresh test profile with `-Dhandycam.telemetry.endpoint=HTTPS_URL` and the game's standard JVM truststore. At the main menu it should send a snapshot. Confirm the new `telemetrika_snapshot` in PostHog and check the version and loader fields, settings for the reported config version, and absence of IP and geolocation properties. [PostHog dashboard](#posthog-dashboard)

## Deploy the Handycam production receiver

1. Select the PostHog project for Handycam production and enable **Discard client IP data** in its project settings. The `production` Worker uses the US region by default. Set `env.production.vars.POSTHOG_REGION` to `eu` in `wrangler.jsonc` if the production project is in the EU. [PostHog data storage](https://posthog.com/docs/privacy/data-storage#discarding-ip-addresses-at-project-level)
2. In the `worker` directory, put the production project's token in the ignored `.dev.vars.production` file as `POSTHOG_PROJECT_TOKEN`. The production environment deploys `telemetrika-receiver` on the account's `workers.dev` subdomain. Reserve rate-limit namespace `1003` for production in the Cloudflare account.

   ```powershell
   npm ci
   npm test
   npm run check:worker -- --env production
   npx wrangler deploy --env production --secrets-file .dev.vars.production
   ```

3. Append `/v1/snapshots` to the production Worker URL. Send an empty request and expect `400` with `invalid_snapshot`. Send schema fixtures through the local Worker or the hosted test Worker.

   ```powershell
   $productionUrl = 'https://telemetrika-receiver.YOUR_SUBDOMAIN.workers.dev/v1/snapshots'
   curl.exe -i -H 'Content-Type: application/json' --data-binary '{}' $productionUrl
   ```

4. Set the `PRODUCTION_TELEMETRY_ENDPOINT` Actions secret in the Handycam repository to the verified HTTPS URL. The release workflow embeds this endpoint in each Handycam JAR.
5. When the first release snapshots arrive in the production PostHog project, confirm `authorized: true`, the expected version and settings fields, and the absence of `$ip` and `$geoip_*` properties.

Production application logs record the status and reason for receiver and ingestion failures. Automatic invocation logs and traces are disabled because request traces can include geolocation. [Cloudflare trace attributes](https://developers.cloudflare.com/workers/observability/traces/spans-and-attributes/)

## PostHog dashboard

[Generate the SQL and interpret the eight reports](../dashboard/README.md). Local and test events appear in the diagnostic count and are excluded from production reports.
