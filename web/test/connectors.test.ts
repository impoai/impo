import test from "node:test";
import assert from "node:assert/strict";
import { connectorSections, expiredCount, reconnectLabel, reconnectNotice, loadConnectorShelf, searchConnectors } from "../src/connectors";
import type { Connector } from "../src/api/types";
import { ImpoClient } from "../src/api/client";
import { queryKeysFor } from "../src/api/sync-logic";
import { t } from "../src/i18n/runtime";

const apps: Connector[] = [
  { name: "Zoom", toolkit: "zoom", status: "expired", featured: true },
  { name: "Gmail", toolkit: "gmail", status: "disconnected", featured: true },
  { name: "Custom calendar", toolkit: "custom", kind: "custom_mcp", status: "disconnected" },
  { name: "Linear", toolkit: "linear", status: "pending", description: "Issue tracker" },
  { name: "Drive", toolkit: "googledrive", status: "disconnected", description: "Store files" },
];

test("the Apps shelf keeps active and featured disconnected apps in server order", () => {
  const { active, suggested } = connectorSections(apps);
  assert.deepEqual(active.map(app => app.toolkit), ["zoom", "custom", "linear"]);
  assert.deepEqual(suggested.map(app => app.toolkit), ["gmail"]);
});

test("Browse all searches the entire catalog by name, toolkit, and description", () => {
  assert.deepEqual(searchConnectors(apps, "", "en").map(app => app.name), ["Custom calendar", "Drive", "Gmail", "Linear", "Zoom"]);
  assert.deepEqual(searchConnectors(apps, "   FIRE   ", "en"), []);
  assert.deepEqual(searchConnectors(apps, " GOOGLE  ", "en").map(app => app.name), ["Drive"]);
  assert.deepEqual(searchConnectors(apps, "tracker", "en").map(app => app.name), ["Linear"]);
  assert.deepEqual(searchConnectors(apps, "ZOOM", "en").map(app => app.name), ["Zoom"]);
});

test("the count of connections to reconnect is the server's", () => {
  assert.equal(expiredCount(undefined), 0);
  assert.equal(expiredCount({ expired: 0 }), 0);
  assert.equal(expiredCount({ expired: 2 }), 2);
  // A malformed answer never shows a badge.
  assert.equal(expiredCount({ expired: -1 }), 0);
  assert.equal(expiredCount({ expired: 1.5 }), 0);
  assert.equal(expiredCount({} as never), 0);
});

test("the notice and the Apps navigation label name the reconnect count", () => {
  const label = t("app.connections");
  assert.equal(label, "Apps");
  assert.equal(reconnectNotice(1), "1 connection needs reconnecting");
  assert.equal(reconnectNotice(2), "2 connections need reconnecting");
  assert.equal(reconnectLabel(label, 1), "Apps, 1 needs reconnecting");
  assert.equal(reconnectLabel(label, 2), "Apps, 2 need reconnecting");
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
