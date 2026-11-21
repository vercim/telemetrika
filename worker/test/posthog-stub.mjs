const captured = [];
let available = true;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/captured") return Response.json(captured);
    if (url.pathname === "/stop-ingestion") {
      available = false;
      return new Response(null, { status: 204 });
    }
    if (!available) return new Response(null, { status: 503 });
    if (url.hostname !== "eu.i.posthog.com" || url.pathname !== "/i/v1/analytics/events"
        || request.method !== "POST"
        || request.headers.get("authorization") !== "Bearer phc_test_only") {
      return new Response(null, { status: 400 });
    }
    const { batch } = await request.json();
    const [event] = batch;
    captured.push({ event, headers: Object.fromEntries(request.headers) });
    if (env.PRINT_SNAPSHOTS) {
      console.log(`Accepted ${event.properties.project_id} snapshot: ${JSON.stringify(event.properties.fields)}`);
    }
    return Response.json({ results: { [event.uuid]: { result: "ok" } } });
  },
};
