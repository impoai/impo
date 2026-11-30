import test from "node:test";
import assert from "node:assert/strict";
import { deviceId, type DeviceStorage } from "../src/device-id.ts";

function memory(initial: Record<string, string> = {}) {
  const data = new Map(Object.entries(initial));
  const storage: DeviceStorage = {
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => void data.set(key, value),
  };
  return { storage, data };
}

test("the device id is random, kept and used again", () => {
  const { storage, data } = memory();
  const first = deviceId(storage, () => "0F8FAD5B-D9CB-469F-A165-70867728950E");
  assert.equal(first, "0f8fad5b-d9cb-469f-a165-70867728950e");
  assert.match(first, /^[A-Za-z0-9_-]{8,128}$/);
  assert.equal(data.get("impo:device-id"), first);
  assert.equal(
    deviceId(storage, () => {
      throw new Error("a kept id is not made again");
    }),
    first,
  );
});

test("a stored value that is not an id is replaced", () => {
  const { storage, data } = memory({ "impo:device-id": "not an id" });
  const id = deviceId(storage, () => "11111111-1111-4111-8111-111111111111");
  assert.equal(id, "11111111-1111-4111-8111-111111111111");
  assert.equal(data.get("impo:device-id"), id);
});

test("without storage the id stays the same while the page lives", () => {
  const broken: DeviceStorage = {
    getItem: () => {
      throw new Error("denied");
    },
    setItem: () => {
      throw new Error("denied");
    },
  };
  const first = deviceId(broken, () => "22222222-2222-4222-8222-222222222222");
  const second = deviceId(broken, () => "33333333-3333-4333-8333-333333333333");
  assert.equal(first, "22222222-2222-4222-8222-222222222222");
  assert.equal(second, first);
  assert.equal(deviceId(undefined, () => "44444444-4444-4444-8444-444444444444"), first);
});
