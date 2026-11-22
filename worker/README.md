# Telemetrika receiver

The Cloudflare Worker handles `POST /v1/snapshots` for HandyCam (`handycam`). It accepts up to 4 KiB of UTF-8 JSON and requires a UUID v4. Client metadata includes `minecraft_version`, `mod_version`, and one of `fabric`, `forge` and `neoforge` as `loader`. A snapshot must report at least one field. Each field may be missing or explicitly `null`.

HandyCam schema 4 also reports `config_version`, `effects_enabled`, `master_intensity`, the Boolean `effect_flags` group and the numeric and enum `effect_settings` group. It sends camera settings from the loaded, migrated config. The collector reports `null` for numbers outside the accepted telemetry bounds of 0–1000 or 0–32 octaves. The receiver accepts earlier version-only snapshots and validates all reported settings against an explicit list of keys and types. See the [complete example](../fixtures/handycam-settings-v4.json).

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

## Run the HandyCam pilot locally

Run `npm run pilot:local` in `worker`. Keep the terminal open and copy the HTTPS address printed by the command. The receiver runs the Worker entry point on loopback, with a local PostHog substitute. It prints the fields of each accepted snapshot.

In a second PowerShell terminal, start in the Telemetrika root. Set the URL to the one printed for this run. Import the Worker certificate into a copy of the game JDK's truststore. The example uses the JDK on `PATH`.

```powershell
$pilotUrl = 'https://127.0.0.1:PORT/v1/snapshots'
$pilotFiles = New-Item -ItemType Directory "build/worker-pilot-$([guid]::NewGuid().ToString('N'))" -Force
$pilotCert = Join-Path $pilotFiles.FullName 'worker.pem'
$pilotTrust = Join-Path $pilotFiles.FullName 'cacerts'
$gameJdk = Split-Path (Split-Path (Get-Command java.exe).Source)
keytool -printcert -rfc -sslserver ([uri]$pilotUrl).Authority | Set-Content -Encoding ascii $pilotCert
Copy-Item (Join-Path $gameJdk 'lib/security/cacerts') $pilotTrust
keytool -importcert -noprompt -alias telemetrika-worker-pilot -file $pilotCert -keystore $pilotTrust -storepass changeit
curl.exe -i --cacert $pilotCert -H 'Content-Type: application/json' --data-binary '@fixtures/handycam-v1.json' $pilotUrl
```

The fixture should get `204` and print the three pilot fields. For the game check, launch the pilot branch in a clean profile with these JVM arguments. Use the actual values of `$pilotUrl` and `$pilotTrust`.

```text
-Dhandycam.telemetry.endpoint=HTTPS_URL
-Djavax.net.ssl.trustStore="PATH_TO_COPIED_CACERTS"
-Djavax.net.ssl.trustStorePassword=changeit
```

The main menu should trigger one `handycam` snapshot. Updated clients include the settings from schema 4 in that snapshot. Repeat with a separate clean profile and `"telemetryEnabled": false` in `config/handycam.json`. Expect no new snapshot and no `config/telemetrika` state. Use separate profiles because a successful upload schedules the next report seven days later.

For `runActiveClient`, set the JVM arguments in the same PowerShell terminal that launches Gradle. Build the core with `gradlew jar` first. Run the following from the HandyCam pilot checkout with `$pilotUrl` and `$pilotTrust` set as above.

```powershell
$previousJavaOptions = $env:JAVA_TOOL_OPTIONS
try {
    $env:JAVA_TOOL_OPTIONS = "$previousJavaOptions -Dhandycam.telemetry.endpoint=$pilotUrl `"-Djavax.net.ssl.trustStore=$pilotTrust`" -Djavax.net.ssl.trustStorePassword=changeit".Trim()
    .\gradlew.bat runActiveClient
} finally {
    $env:JAVA_TOOL_OPTIONS = $previousJavaOptions
}
```

## Connect a PostHog test project

Set `POSTHOG_REGION` to `eu` or `us` and supply `POSTHOG_PROJECT_TOKEN` as a Worker secret. For local development, both can be set in the ignored `.dev.vars` file. Pick the region of the project that issued the token.

The outgoing request uses a fresh set of headers. The source address is used only as the Cloudflare rate limit key; player headers and addresses are excluded from the event. The Worker sends `$geoip_disable: true` and disables person processing.

Before accepting player traffic, enable [Discard client IP data](https://posthog.com/docs/privacy/data-storage) in the PostHog project and verify a synthetic event in the project's event view. Confirm the fixture fields, server timestamp and absence of `$ip` and generated `$geoip_*` properties. PostHog can acknowledge a well-formed token that does not match a project, so confirm that the event is visible in the intended project as part of this check.

## Deploy the Cloudflare pilot

The `pilot` environment deploys `telemetrika-receiver-pilot` to your account's public `workers.dev` subdomain. It uses the US PostHog region and rate-limit namespace `1002`. Check that the namespace is available in the Cloudflare account and use the token for the US test project with **Discard client IP data** enabled.

From `worker/`, put only `POSTHOG_PROJECT_TOKEN` in the Git-ignored `.dev.vars.pilot` file. Use the Cloudflare account with Workers write access. The deploy command sends the token as a Worker secret.

If Wrangler needs authorization, run `npx wrangler login --scopes account:read user:read workers_scripts:write` and grant Workers Scripts Write.

```powershell
npm run check:worker -- --env pilot
npx wrangler whoami
npx wrangler deploy --env pilot --secrets-file .dev.vars.pilot
```

Append `/v1/snapshots` to the URL printed by Wrangler. An empty snapshot should return `400` with `invalid_snapshot`.

```powershell
$pilotUrl = 'https://telemetrika-receiver-pilot.YOUR_SUBDOMAIN.workers.dev/v1/snapshots'
curl.exe -i -H 'Content-Type: application/json' --data-binary '{}' $pilotUrl
```

Launch HandyCam in a fresh test profile with `-Dhandycam.telemetry.endpoint=HTTPS_URL` and the game's standard JVM truststore. At the main menu it should send a snapshot. Confirm the new `telemetrika_snapshot` in PostHog and check the version and loader fields, schema 4 settings, and absence of IP and geolocation properties. Use the dashboard guide to generate the matching insights. [PostHog dashboard](../README.md#posthog-dashboard)

## Deploy the HandyCam production receiver

1. Create a separate PostHog project for HandyCam production and enable **Discard client IP data** in its project settings. The `production` Worker uses the US region by default. Set `env.production.vars.POSTHOG_REGION` to `eu` in `wrangler.jsonc` if the production project is in the EU. [PostHog data storage](https://posthog.com/docs/privacy/data-storage#discarding-ip-addresses-at-project-level)
2. In the `worker` directory, put the production project's token in the ignored `.dev.vars.production` file as `POSTHOG_PROJECT_TOKEN`. The deployment creates `telemetrika-receiver-production` on the account's `workers.dev` subdomain. Reserve rate-limit namespace `1003` for production in the Cloudflare account.

   ```powershell
   npm ci
   npm test
   npm run check:worker -- --env production
   npx wrangler deploy --env production --secrets-file .dev.vars.production
   ```

3. Append `/v1/snapshots` to the production Worker URL. From `worker`, send an empty request and the schema 4 fixture. Expect `400` and `204`, respectively.

   ```powershell
   $productionUrl = 'https://telemetrika-receiver-production.YOUR_SUBDOMAIN.workers.dev/v1/snapshots'
   curl.exe -i -H 'Content-Type: application/json' --data-binary '{}' $productionUrl
   curl.exe -i -H 'Content-Type: application/json' --data-binary '@../fixtures/handycam-settings-v4.json' $productionUrl
   ```

4. Find the stored `telemetrika_snapshot` by the fixture's `installation_id` in the production PostHog project. Check the version fields, camera settings, timestamp and absence of `$ip` and `$geoip_*` properties. Generate the HandyCam SQL insights in that project. [PostHog dashboard](../README.md#posthog-dashboard)
5. Set `HANDYCAM_TELEMETRY_ENDPOINT` in the HandyCam GitHub repository's Actions variables to the verified HTTPS URL. The release workflow embeds this endpoint in each HandyCam JAR.

Production application logs record the status and reason for receiver and ingestion failures. Automatic invocation logs and traces are disabled because request traces can include geolocation. [Cloudflare trace attributes](https://developers.cloudflare.com/workers/observability/traces/spans-and-attributes/)
