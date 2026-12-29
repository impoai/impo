import assert from "node:assert/strict";
import { test } from "node:test";
import { IMPO_AGENT_NAME } from "../../contracts/main-chat-mentions";
import { messageTextParts } from "../src/MessageText";
import { quotePreview, splitQuotedDraft } from "../src/quoted-draft";
import { replyDraft } from "../src/reply-text";

test("Reply splits its quote and text without changing the Markdown sent", () => {
  const draft = replyDraft("First line\n\nSecond line", "What about Friday?");
  const quoted = splitQuotedDraft(draft);
  assert.equal(quoted.quote, "First line\n\nSecond line");
  assert.equal(quoted.body, "What about Friday?");
  assert.equal(quoted.prefix + quoted.body, draft);
});

test("Discuss keeps bold text, and a quote alone can be sent", () => {
  const draft =
    "> **Sue's pitch list landed after the session started**\n> Sue wrote at 11:31 AM …\n\n";
  const quoted = splitQuotedDraft(draft);
  assert.equal(
    quoted.quote,
    "**Sue's pitch list landed after the session started**\nSue wrote at 11:31 AM …",
  );
  assert.equal(quoted.body, "");
  assert.equal(quoted.prefix + quoted.body, draft);
  assert.equal(
    quoted.prefix + "Can you reply to her?",
    draft + "Can you reply to her?",
  );
});

test("Text without a complete leading quote stays in the field", () => {
  for (const draft of [
    "",
    "Hello",
    "> typed, no empty line yet",
    "Hi\n> not at the start\n\nok",
    ">a\nb\n\nc",
  ])
    assert.deepEqual(splitQuotedDraft(draft), {
      prefix: "",
      quote: null,
      body: draft,
    });
});

test("The preview removes block and inline marks and uses one line", () => {
  assert.equal(
    quotePreview(
      "Hello — connected.\n## A little room\n\n- Review the Brief\n2. Walk\n> nested\n```swift\nlet a = 1",
    ),
    "Hello — connected. A little room Review the Brief Walk nested let a = 1",
  );
  assert.equal(
    quotePreview("**Sue's pitch list**\nSue wrote at 11:31 AM: [__roadmap__](https://example.com/a_(b)), *draft* and `notes`"),
    "Sue's pitch list Sue wrote at 11:31 AM: roadmap, draft and notes",
  );
});

test("Removing a quote keeps the text, including later quotes", () => {
  const quoted = splitQuotedDraft(
    replyDraft("A reply", "my note\n> another quote"),
  );
  assert.equal(quoted.body, "my note\n> another quote");
  assert.equal(splitQuotedDraft(quoted.body).quote, null);
});

test("Removing an Ask quote keeps the agent mention and the original draft", () => {
  const quoted = splitQuotedDraft(replyDraft("Earlier words", "What about Friday?", IMPO_AGENT_NAME));
  assert.equal(quoted.quote, "Earlier words");
  assert.equal(quoted.body, "@impo What about Friday?");
});

test("A Summon draft keeps the quoted member message separate from the question", () => {
  const { prefix } = splitQuotedDraft(replyDraft("Dinner is at seven.", ""));
  const sent = prefix + "What should we bring?";
  assert.deepEqual(messageTextParts(sent), { quote: "Dinner is at seven.", body: "What should we bring?" });
});
