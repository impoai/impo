import assert from "node:assert/strict";
import test from "node:test";
import { browserPosition, changeGroupLocation, groupLocationLine } from "../src/group-location";

const position = {
  coords: { latitude: 34, longitude: 114, accuracy: 20 }, timestamp: 0,
} as GeolocationPosition;

test("turning sharing on locates first and saves after permission is granted", async () => {
  const order: string[] = [];
  const result = await changeGroupLocation(true, async (on) => {
    order.push(`save ${on}`);
    return on;
  }, async () => {
    order.push("request location");
    return position;
  });
  assert.deepEqual(order, ["request location", "save true"]);
  assert.deepEqual(result, { sharing: true, position });
});

test("a denied location request keeps sharing off and points to settings", async () => {
  const denied = {
    getCurrentPosition: (_success: PositionCallback, fail?: PositionErrorCallback | null) => {
      fail?.({ code: 1 } as GeolocationPositionError);
    },
  };
  await assert.rejects(changeGroupLocation(true, async () => {
    assert.fail("a denied location request must never save sharing as on");
  }, () => browserPosition(denied)), /browser or system settings/);
});

test("turning sharing off and changing it from Desktop use no device position", async () => {
  const save = async (on: boolean) => on;
  assert.deepEqual(await changeGroupLocation(false, save, async () => {
    assert.fail("turning sharing off must never request location");
  }), { sharing: false, position: undefined });
  assert.deepEqual(await changeGroupLocation(true, save), { sharing: true, position: undefined });
});

test("the visible sharing lines describe their current state", () => {
  assert.equal(groupLocationLine(false), "Nobody in the group sees where you are");
  assert.equal(groupLocationLine(true), "Everyone in the group sees you on the map");
});
