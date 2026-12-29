import test from "node:test";
import assert from "node:assert/strict";
import { setupRows } from "../src/main-chat-opening";

test("Personal offers Rewind and connection before group actions", () => {
  assert.deepEqual(
    setupRows({ connectors: [], canRecord: true, canCreate: true }).map((row) => row.id),
    ["rewind", "connect", "create", "join"],
  );
  assert.deepEqual(
    setupRows({ connectors: undefined, canRecord: false, canCreate: false }),
    [
      { id: "rewind", title: "Capture your day with Rewind", detail: "Record with the iPhone, Android or Mac app" },
      { id: "join", title: "Join with invite code" },
    ],
  );
});

test("the connection row reflects known Gmail and Calendar connections", () => {
  const connect = (connectors: Parameters<typeof setupRows>[0]["connectors"]) =>
    setupRows({ connectors, canRecord: true, canCreate: false }).find((row) => row.id === "connect")?.title;
  assert.equal(connect(undefined), undefined);
  assert.equal(connect([]), "Connect Gmail or Calendar");
  assert.equal(connect([{ toolkit: "gmail", status: "connected" }]), "Connect your calendar");
  assert.equal(connect([{ toolkit: "googlecalendar", status: "expired" }]), "Connect Gmail");
  assert.equal(connect([
    { toolkit: "gmail", status: "connected" },
    { toolkit: "googlecalendar", status: "connected" },
  ]), undefined);
});

test("the connect row carries only logos for apps that still need a connection", () => {
  const row = setupRows({
    connectors: [{ toolkit: "googlecalendar", status: "connected" }], canRecord: true, canCreate: false,
  }).find(({ id }) => id === "connect");
  assert.deepEqual(row?.toolkits, ["gmail"]);
});
