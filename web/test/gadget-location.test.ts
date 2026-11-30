import assert from "node:assert/strict";
import test from "node:test";
import { gadgetLocationLabel, gadgetMapLocation, gadgetMapRadius } from "../src/gadget-location.ts";
const city = { source: "ip" as const, city: "Shenzhen", region: "Guangdong", country: "CN", latitude: 22.5, longitude: 114.1, at: "2026-11-24T00:00:00Z" };
test("city line is approximate and absent locations have no placeholder", () => {
  assert.equal(gadgetLocationLabel(city), "Near Shenzhen, CN");
  assert.equal(gadgetLocationLabel(null), undefined);
  assert.equal(gadgetLocationLabel(undefined), undefined);
  assert.equal(gadgetLocationLabel({ ...city, city: " " }), undefined);
});
test("only valid city coordinates get an approximate pin, including offline locations", () => {
  assert.equal(gadgetMapLocation(city), city);
  for (const invalid of [{ ...city, latitude: 91 }, { ...city, longitude: NaN }, { ...city, city: "" }]) assert.equal(gadgetMapLocation(invalid), undefined);
  assert.equal(gadgetMapRadius, 25_000);
});
