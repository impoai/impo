import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { aiDisclosure, disclosureRecipients } from "../src/ai-disclosure";
import { loadCatalog } from "../src/i18n/catalog";

test("the data categories and account controls use the contract's disclosure text", () => {
  const contract = readFileSync(new URL("../../contracts/client-protocol.md", import.meta.url), "utf8")
    .replace(/\s*\n>\s*-?\s*/g, " ").replaceAll("**", "").replace(/\s+/g, " ");
  const lines = [aiDisclosure.title, aiDisclosure.intro, aiDisclosure.closing, ...aiDisclosure.sent];
  for (const line of lines) assert.ok(contract.includes(line), `Not in the contract: ${line}`);
});

test("English discloses Claude for Power and only GPT, Gemini and Grok as alternatives", async () => {
  const catalog = await loadCatalog("en-US");
  const rows = new Map(disclosureRecipients("en-US").map(([name, role]) => [catalog[name], catalog[role]]));
  assert.deepEqual([...rows.keys()], [
    "Rebyte", "DeepSeek", "Meta (Muse Video)", "Anthropic (Claude)", "Other models",
    "ByteDance (Seedream)", "ByteDance (Doubao)", "Google (Gemini)", "OpenAI",
  ]);
  assert.match(rows.get("Anthropic (Claude)")!, /default in Power mode/);
  assert.match(rows.get("DeepSeek")!, /animated stickers in all modes/);
  assert.doesNotMatch(rows.get("Anthropic (Claude)")!, /sticker/);
  assert.deepEqual(rows.get("Other models")!.match(/[^ ,]+ \([^)]+\)/g), [
    "OpenAI (GPT)", "Google (Gemini)", "xAI (Grok)",
  ]);
  assert.doesNotMatch([...rows].flat().join(" "), /Moonshot|Kimi|Zhipu|Alibaba/i);
});

for (const language of ["zh-CN", "zh-TW"] as const) {
  test(`${language} names the Pro service without exposing a model`, async () => {
    const rows = disclosureRecipients(language);
    const catalog = await loadCatalog(language);
    const disclosure = rows.map(([name, role]) => `${catalog[name]} ${catalog[role]}`).join(" ");
    assert.deepEqual(rows, [
      ["aIConsent.rebyte", "aIConsent.runsImpoSAgentPasses"],
      ["aIConsent.deepSeek", "aIConsent.balancedWork"],
      ["aIConsent.metaMuse", "aIConsent.metaVideo"],
      ["aIConsent.bytedanceSeedream", "aIConsent.makesImagesFreePlanThrough"],
      ["aIConsent.bytedanceDoubao", "aIConsent.turnsVoiceIntoTextWhen"],
      ["aIConsent.google", "aIConsent.googleServices"],
      ["aIConsent.openAi", "aIConsent.openAiProServices"],
      ["aIConsent.anthropic", "aIConsent.anthropicServices"],
    ]);
    assert.match(catalog["aIConsent.openAiProServices"], /Pro/);
    const sticker = language === "zh-TW" ? "貼圖" : "贴纸";
    assert.ok(catalog["aIConsent.balancedWork"].includes(sticker));
    assert.ok(!catalog["aIConsent.anthropicServices"].includes(sticker));
    assert.match(catalog["familyJoin.theyGoServicesThatRun"], /Pro/);
    assert.doesNotMatch(catalog["familyJoin.theyGoServicesThatRun"], /Kimi|GPT/);
    assert.doesNotMatch(disclosure, /Moonshot|Kimi|Claude|GPT|Grok|xAI|Zhipu|Alibaba/);
  });
}
