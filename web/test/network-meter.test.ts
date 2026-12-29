import assert from "node:assert/strict";
import test from "node:test";
import { mergeNetworkSnapshots, meteredFetch, NetworkMeter, networkPath } from "../../contracts/network-meter";

test("network endpoint keys preserve methods and route words while removing identifiers and query strings", () => {
  assert.equal(networkPath("/api/v1/tasks/1c63fe9e-7612-42e9-91db-f7891d1352b2/conversation?afterSequence=15"), "/tasks/{id}/conversation");
  assert.equal(networkPath("/api/v1/stickers/made/0f1e2d3c4b5a69788796a5b4/file"), "/stickers/made/{id}/file");
  assert.equal(networkPath("/api/v1/listening/audio/a-secret.signed-token"), "/listening/audio/{id}");
  assert.equal(networkPath("wss://impo.ai/api/v1/voice/stream?token=secret"), "/voice/stream");
  assert.equal(networkPath("/api/v1/events?device=some-device"), "/events");
});

test("the meter keeps endpoint totals, cancellations and only the last 20 calls", () => {
  let now = 10;
  const meter = new NetworkMeter(() => now++);
  assert.equal(meter.begin("GET", "/profile"), undefined);
  meter.enable(true);
  for (let index = 0; index < 24; index++) {
    const call = meter.begin("GET", "/conversation", 5)!;
    call.status(index === 0 ? 401 : 200);
    call.received(10);
    call.finish(index === 23, index === 0 ? 15 : undefined);
  }
  meter.begin("POST", "/presence/{id}")!.finish();
  const snapshot = meter.snapshot();
  assert.equal(snapshot.requests, 25);
  assert.equal(snapshot.received, 245);
  assert.equal(snapshot.sent, 120);
  assert.equal(snapshot.cancelled, 1);
  assert.equal(snapshot.endpoints[0].path, "/conversation");
  assert.equal(snapshot.endpoints[0].calls.length, 20);
  assert.equal(snapshot.endpoints[0].calls[0].cancelled, true);
});

test("reset clears counts and a connected stream contributes its later bytes without a new request", () => {
  const browser = new NetworkMeter(() => 20);
  const desktop = new NetworkMeter(() => 20);
  browser.enable(true);
  desktop.enable(true);
  const stream = browser.begin("GET", "/events")!;
  stream.received(50);
  browser.reset(30);
  desktop.reset(30);
  assert.equal(browser.snapshot().received, 0);
  stream.received(3);
  stream.finish(true, 500);
  desktop.begin("GET", "/events")!.received(5);
  const snapshot = mergeNetworkSnapshots(30, [browser.snapshot(), desktop.snapshot()]);
  assert.equal(snapshot.requests, 1);
  assert.equal(snapshot.received, 8);
  assert.equal(snapshot.cancelled, 0);
  browser.enable(false);
  browser.streamBytes("/events", 4);
  assert.equal(browser.snapshot().received, 3);
});

test("each HTTP attempt keeps its status and streaming bytes, and prefers transfer size when available", async () => {
  const meter = new NetworkMeter();
  meter.enable(true);
  const unauthorized = await meteredFetch(meter, async () => new Response("no", { status: 401 }), "/api/v1/profile", {},
    { wireBytes: () => 20 });
  await unauthorized.body!.cancel();
  const response = await meteredFetch(meter, async () => new Response("done"), "/api/v1/profile", { method: "GET" },
    { wireBytes: () => 60 });
  assert.equal(await response.text(), "done");
  const [profile] = meter.snapshot().endpoints;
  assert.equal(profile.count, 2);
  assert.equal(profile.received, 80);
  assert.deepEqual(profile.calls.map((call) => call.status), [200, 401]);
  assert.equal(profile.cancelled, 1);
});
