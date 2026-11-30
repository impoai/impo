import assert from "node:assert/strict";
import { test } from "node:test";
import {
  avatars,
  avatarURL,
  personalAgentName,
  personalAgentReference,
} from "../src/personal-agent";

test("The agent is impo", () => {
  assert.equal(personalAgentName(), "impo");
  assert.equal(personalAgentReference(), "impo");
});

test("Frosted looks retain every stored index and use the Impo tile by default", () => {
  assert.deepEqual(avatars, ["moss", "mist", "tide", "impo", "stone", "dusk"]);
  for (const index of [0, 1, 2, 3, 4, 5])
    assert.equal(avatarURL(index), `/app/assets/avatar-${avatars[index]}.png`);
  assert.equal(avatarURL(), "/app/assets/avatar-impo.png");
  assert.equal(avatarURL(undefined), "/app/assets/avatar-impo.png");
  for (const index of [-1, 6, 100, 1.5])
    assert.equal(avatarURL(index), undefined);
});
