import assert from "node:assert/strict";
import test from "node:test";
import { insertSkillCommand, matchingSkillCommands, startsWithSkillCommand } from "../src/skill-commands";

test("skill command matching and insertion use the first word", () => {
  const meeting = { command: "/meeting-notes", description: "Summarize a meeting" };
  const script = { command: "/一起写剧本", description: "Write a script together" };
  const skills = [meeting, script, ...Array.from({ length: 5 }, (_, index) => ({
    command: `/skill-${index}`, description: "",
  }))];

  assert.deepEqual(matchingSkillCommands("/", 1, skills), skills.slice(0, 6));
  assert.deepEqual(matchingSkillCommands("/ME", 3, skills), [meeting]);
  assert.deepEqual(matchingSkillCommands("/MEETING typo", 3, skills), []);
  assert.deepEqual(matchingSkillCommands("/MEETING-TYPO", 3, skills), []);
  assert.deepEqual(matchingSkillCommands("/meeting-notes\n", 4, skills), []);
  assert.deepEqual(matchingSkillCommands("/一起", 3, skills), [script]);
  assert.deepEqual(matchingSkillCommands("/me ", 4, skills), []);
  assert.deepEqual(matchingSkillCommands("Try /me", 7, skills), []);
  assert.deepEqual(matchingSkillCommands("/", null, skills), []);
  assert.deepEqual(matchingSkillCommands("/", 1, []), []);

  assert.deepEqual(insertSkillCommand("/", script.command), { text: "/一起写剧本 ", caret: 7 });
  assert.deepEqual(insertSkillCommand("/MEETING from today", meeting.command), {
    text: "/meeting-notes from today", caret: 15,
  });

  assert.equal(startsWithSkillCommand("/MEETING-NOTES", skills), true);
  assert.equal(startsWithSkillCommand("/一起写剧本\n第三场", skills), true);
  assert.equal(startsWithSkillCommand("/meeting-notes-old", skills), false);
  assert.equal(startsWithSkillCommand(" /meeting-notes", skills), false);
});
