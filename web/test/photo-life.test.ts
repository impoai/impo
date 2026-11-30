import assert from "node:assert/strict";
import test from "node:test";
import { shownPhotoLife, type PhotoLife } from "../src/photo-life";

const coverage = { indexed: 1840, total: 5400, photos: 1820, videos: 20, screenshots: 0, oldest: "2024-08-01", newest: "2026-11-14", scope: "recent", access: "limited", people: false, places: false, complete: false } as const;
const view = (overrides: Partial<PhotoLife["profile"]> = {}, sources: PhotoLife["sources"] = [{ id: "S1", deviceId: "D1", status: "open", epoch: 3, sequence: 7, revision: "r", coverage, syncedAt: "2026-11-15T01:00:00.000Z" }]): PhotoLife => ({
  sources,
  profile: { status: "ready", stale: false, generatedAt: "2026-11-15T01:01:00.000Z", hidden: 0,
    summary: { text: "Your photos show tennis and a trip to Tokyo.", evidence: [{ source: "S1", item: "city:tokyo|jp", hash: "01" }] },
    fields: { home: null, places: null, travel: [{ text: "You spent nine days in Tokyo.", evidence: [{ source: "S1", item: "city:tokyo|jp", hash: "01" }, { source: "S1", item: "gone", hash: "02" }] }],
      interests: [{ text: "You play tennis.", evidence: [{ source: "S1", item: "interest:tennis", hash: "03" }] }], food: null, routines: null, pets: null, social: null, recent: null },
    ...overrides },
  evidence: { S1: { "city:tokyo|jp": { kind: "place", title: "Tokyo, JP", text: "Tokyo, JP: 212 photos on 9 days", photos: 212, hash: "01" }, "interest:tennis": { kind: "interest", title: "Tennis", text: "Tennis: 14 days with photos", photos: 37, hash: "03" } } },
});

test("the profile is shown as statements with the text of their evidence, in the shared order", () => {
  const shown = shownPhotoLife(view(), "en-US");
  assert.deepEqual(shown.sections.map((section) => [section.key, section.title]), [["travel", "Travel"], ["interests", "Interests"]]);
  assert.deepEqual(shown.sections[0]!.statements, [{ text: "You spent nine days in Tokyo.", evidence: ["Tokyo, JP: 212 photos on 9 days"] }]);
  assert.deepEqual(shown.summary, { text: "Your photos show tennis and a trip to Tokyo.", evidence: ["Tokyo, JP: 212 photos on 9 days"] });
  assert.equal(shown.count, 2);
  assert.equal(shown.empty, false);
  assert.equal(shown.state, null);
  // This client holds no index: it says what the iPhone covers and when it last synced, never that it is current.
  assert.deepEqual(shown.sources, ["Your iPhone · 1,840 photos indexed · recent photos only · only the photos you selected · indexing is not finished · last synced Nov 15, 2026"]);
});

test("the state line says when the profile is being written, older than the photos, failed or partly hidden", () => {
  const none = { summary: null, fields: {} };
  assert.equal(shownPhotoLife(view({ status: "running", ...none })).state, "Impo is writing your profile.");
  assert.equal(shownPhotoLife(view({ status: "pending" })).state, "Impo is updating this with newer photos.");
  assert.equal(shownPhotoLife(view({ status: "failed" })).state, "The last update failed. What you see is from before.");
  assert.equal(shownPhotoLife(view({ status: "failed", ...none })).state, "Impo couldn't write your profile. Try again in Impo on iPhone.");
  assert.equal(shownPhotoLife(view({ stale: true })).state, "Your photos changed since this was written. An update is on its way.");
  assert.equal(shownPhotoLife(view({ hidden: 1 })).state, "1 statement is hidden because the photos behind it changed.");
  assert.equal(shownPhotoLife(view({ hidden: 3 })).state, "3 statements are hidden because the photos behind them changed.");
});

test("without an open source there is nothing to show; a tombstone is not a source", () => {
  const withdrawn = shownPhotoLife(view({ status: "none", summary: null, fields: {} }, [{ id: "S1", deviceId: "D1", status: "withdrawn", epoch: 4, sequence: 7, revision: null, coverage: null, syncedAt: null }]));
  assert.deepEqual([withdrawn.empty, withdrawn.sources, withdrawn.sections, withdrawn.summary], [true, [], [], null]);
  assert.equal(shownPhotoLife(view({ status: "none", summary: null, fields: {} }, [])).empty, true);
  const two = shownPhotoLife(view({}, [
    { id: "S1", deviceId: "D1", status: "open", epoch: 1, sequence: 1, revision: "r", coverage: { ...coverage, scope: "all", access: "full", complete: true, indexed: 1 }, syncedAt: null },
    { id: "S2", deviceId: "D2", status: "open", epoch: 1, sequence: 0, revision: null, coverage: null, syncedAt: null },
  ]));
  assert.deepEqual(two.sources, ["iPhone 1 · 1 photo indexed · not synced yet", "iPhone 2 · no photos sent yet · not synced yet"]);
});
