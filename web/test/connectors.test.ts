import test from "node:test";
import assert from "node:assert/strict";
import { expiredCount, reconnectLabel, reconnectNotice, loadConnectorShelf } from "../src/connectors";
import { ImpoClient } from "../src/api/client";
import { queryKeysFor } from "../src/api/sync-logic";

test("the count of connections to reconnect is the server's", () => {
  assert.equal(expiredCount(undefined), 0);
  assert.equal(expiredCount({ expired: 0 }), 0);
  assert.equal(expiredCount({ expired: 2 }), 2);
  // A malformed answer never shows a badge.
  assert.equal(expiredCount({ expired: -1 }), 0);
  assert.equal(expiredCount({ expired: 1.5 }), 0);
  assert.equal(expiredCount({} as never), 0);
});

test("the notice and the sidebar label name the count", () => {
  assert.equal(reconnectNotice(1), "1 connection needs reconnecting");
  assert.equal(reconnectNotice(2), "2 connections need reconnecting");
  assert.equal(reconnectLabel("Connections", 1), "Connections, 1 needs reconnecting");
  assert.equal(reconnectLabel("Connections", 2), "Connections, 2 need reconnecting");
});

test("a connectors sync notice re-reads the list the sidebar and page share", () => {
  assert.deepEqual(queryKeysFor("connectors"), [["/connectors"], ["/connectors?include=custom_mcp"]]);
});


test("an older API keeps the legacy shelf while server failures do not trigger fallback", async () => {
  const paths: string[] = [];
  const api = new ImpoClient("alice", async () => "synthetic", async url => {
    paths.push(String(url));
    return String(url).includes("?") ? Response.json({ error: { code: "invalid_request", message: "Connector routes do not accept query parameters" } }, { status: 400 })
      : Response.json({ connectors: [{ toolkit: "gmail", name: "Gmail", status: "disconnected" }], expired: 0 });
  });
  const shelf = await loadConnectorShelf(api);
  assert.equal(shelf.connectors[0].toolkit, "gmail"); assert.ok(!shelf.customAvailable);
  assert.deepEqual(paths, ["/api/v1/connectors?include=custom_mcp", "/api/v1/connectors"]);
  let calls = 0;
  const unavailable = new ImpoClient("alice", async () => "synthetic", async () => {
    calls++; return Response.json({ error: { code: "unavailable", message: "Synthetic outage" } }, { status: 503 });
  });
  await assert.rejects(loadConnectorShelf(unavailable)); assert.equal(calls, 1);
});
