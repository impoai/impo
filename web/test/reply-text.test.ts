import test from "node:test";
import assert from "node:assert/strict";
import { IMPO_AGENT_NAME } from "../../contracts/main-chat-mentions";
import { replyDraft, traceLine, usageLine } from "../src/reply-text.ts";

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

test("An agent reply adds the mention before the original draft", () => {
  assert.equal(replyDraft("One\ntwo", "  Draft\nAnother line", IMPO_AGENT_NAME),
    "> One\n> two\n\n@impo   Draft\nAnother line");
  assert.equal(replyDraft("Hi", "", IMPO_AGENT_NAME), "> Hi\n\n@impo ");
});

test("the trace line shows the Rebyte Turn id, or the run when Rebyte never accepted it", () => {
  assert.deepEqual(traceLine({ turnId: "turn_abc", submissionId: "sub_1" }), {
    text: "turn_abc",
    copy: "turn_abc",
  });
  assert.deepEqual(traceLine({ turnId: null, submissionId: "sub_1" }), {
    text: "Not sent to Rebyte · sub_1",
    copy: "sub_1",
  });
});
