import test from "node:test";
import assert from "node:assert/strict";
import { replyDraft, usageLine } from "../src/reply-text.ts";

const usage = {
  model: "gpt-5.6-luna",
  inputTokens: 12_400,
  cachedInputTokens: 10_100,
  outputTokens: 850,
  reasoningTokens: 120,
  credits: 3,
  costUsd: 0.03,
};

test("the usage line matches the contract example", () => {
  assert.equal(
    usageLine(usage),
    "gpt-5.6-luna · 12.4k in (10.1k cached) · 850 out (120 reasoning) · 3 credits · $0.03",
  );
});

test("zero cached and reasoning parts and null credits are omitted", () => {
  assert.equal(
    usageLine({
      ...usage,
      model: null,
      inputTokens: 2_345_678,
      cachedInputTokens: 0,
      outputTokens: 999,
      reasoningTokens: 0,
      credits: null,
      costUsd: null,
    }),
    "2.3M in · 999 out",
  );
  assert.equal(
    usageLine({ ...usage, inputTokens: 999_960, credits: 1, costUsd: 0.01 }),
    "gpt-5.6-luna · 1.0M in (10.1k cached) · 850 out (120 reasoning) · 1 credit · $0.01",
  );
});

test("Reply quotes up to 1,500 characters ahead of the draft", () => {
  assert.equal(replyDraft("One\ntwo", "Draft"), "> One\n> two\n\nDraft");
  assert.equal(replyDraft("Hi", ""), "> Hi\n\n");
  const long = "👋🏽".repeat(1501);
  assert.equal(replyDraft(long, "x"), `> ${"👋🏽".repeat(1500)}\n> …\n\nx`);
});
