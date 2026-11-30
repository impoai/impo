import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { aiDisclosure } from "../src/AIConsent.tsx";

test("the AI data disclosure is the contract's text, word for word", () => {
  const contract = readFileSync(new URL("../../contracts/client-protocol.md", import.meta.url), "utf8")
    .replace(/\s*\n>\s*-?\s*/g, " ").replaceAll("**", "").replace(/\s+/g, " ");
  const lines = [aiDisclosure.title, aiDisclosure.intro, aiDisclosure.closing, ...aiDisclosure.sent,
    ...aiDisclosure.recipients.map(([name, role]) => `${name} ${role}`)];
  for (const line of lines) assert.ok(contract.includes(line), `Not in the contract: ${line}`);
});
