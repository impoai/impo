import assert from "node:assert/strict";
import { test } from "node:test";
import {
  avatarURL,
  personalAgentName,
  personalAgentReference,
} from "../src/personal-agent";

test("The agent is Impo", () => {
  assert.equal(personalAgentName(), "Impo");
  assert.equal(personalAgentReference(), "Impo");
});

test("The Impo logo follows appearance", () => {
  assert.equal(avatarURL(), "/app/assets/avatar-impo.png");
  assert.equal(avatarURL("light"), "/app/assets/avatar-impo.png");
  assert.equal(avatarURL("dark"), "/app/assets/avatar-impo-dark.png");
});
