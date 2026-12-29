import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import type { DrawnLook } from "../src/spaces";
import {
  circleTab,
  circleDestination,
  groupTabs,
  inSpaceSettings,
  matchesGroup,
  spaceSettingsRoute,
} from "../src/wide-navigation";

test("circle tools live in details and preserve the account and member routes", () => {
  assert.deepEqual(groupTabs(false), ["/tasks", "/files", "/rewind", "/gadgets", "/agent"]);
  assert.deepEqual(groupTabs(true), ["/members", "/location", "/tasks", "/files", "/gadgets", "/agent", "/toymix"]);
  assert.equal(circleDestination(groupTabs(true)[0]), "/settings?space=1#family");
  assert.equal(circleDestination(groupTabs(false)[0]), "/tasks");
  for (const group of [false, true]) for (const tab of groupTabs(group)) {
    const url = new URL(circleDestination(tab), "https://example.test");
    assert.equal(circleTab(url.pathname, url.search, url.hash, group), tab);
  }
  for (const path of ["/", "/tasks/task-1", "/feed", "/rewind", "/more", "/files/abc", "/settings#agent",
    "/settings?space=1#create", "/settings?space=1&received=1#family", "/settings?space=1&create=1#family", "/settings?space=1#model"]) {
    const url = new URL(path, "https://example.test");
    assert.equal(circleTab(url.pathname, url.search, url.hash, true), undefined);
  }
  assert.equal(circleTab("/rewind", "?note=note-1", "", false), undefined);
  assert.equal(circleTab("/toymix", "", "", false), undefined);
});

test("space settings keep the Groups column and account settings open the settings index", () => {
  const create = new URL(spaceSettingsRoute("family", { create: "1" }), "https://example.test");
  assert.equal(create.pathname, "/settings");
  assert.equal(create.hash, "#family");
  assert.equal(create.searchParams.get("create"), "1");
  assert.equal(inSpaceSettings(create.search), true);
  assert.equal(inSpaceSettings(""), false);
});

test("search follows the shared fixtures for displayed Group and kept member names", () => {
  const fixtures = JSON.parse(readFileSync(new URL("../../contracts/fixtures/group-search.json", import.meta.url), "utf8")) as
    Array<{ query: string; name: string; people: string[]; matches: boolean }>;
  for (const { query, name, people, matches } of fixtures) {
    const look: DrawnLook = { kind: "family", people: people.map((name) => ({ name, imageUrl: null })), known: true };
    assert.equal(matchesGroup(query, name, look), matches, JSON.stringify({ query, name, people }));
  }
});
