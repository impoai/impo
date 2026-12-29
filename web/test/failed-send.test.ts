import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { OutgoingCommands } from "../src/api/outgoing-commands.ts";
import { ApiError } from "../src/api/client.ts";
import { Outbox, type PendingCommand, type StorageLike } from "../src/api/outbox.ts";
import { t } from "../src/i18n/runtime.ts";
import { failureReason, marksFailure } from "../src/outgoing-presentation.ts";

class Storage implements StorageLike {
  values = new Map<string, string>();
  getItem(key: string) { return this.values.get(key) ?? null; }
  setItem(key: string, value: string) { this.values.set(key, value); }
  removeItem(key: string) { this.values.delete(key); }
}
const command = (): PendingCommand => ({
  path: "/conversation/messages",
  createdAt: "2026-12-08T00:00:00Z",
  body: { clientMessageId: "c1", text: "Hello" },
});
const adapter = (storage: Storage) => new OutgoingCommands(new Outbox("alice", "main", storage), "alice:main", storage);
const receipt = { messageId: "u1", submissionId: "run" };
const standing = () => t("outgoingMessages.notSent");

test("a failed send keeps its reason on its own row: the mark says it, a reload keeps it, Retry drops it", async () => {
  const storage = new Storage();
  const sends = adapter(storage);
  sends.capture(command());
  assert.equal(marksFailure(sends.get(), "c1"), false, "a send that has not failed shows no mark");
  await assert.rejects(sends.dispatch("c1", async () => { throw new Error("This group can no longer take messages."); }));
  assert.equal(marksFailure(sends.get(), "c1"), true);
  assert.equal(marksFailure(sends.get(), "other"), false);
  assert.equal(failureReason(sends.get()[0]), "This group can no longer take messages.");

  const reopened = adapter(storage);
  assert.equal(reopened.get()[0].delivery.phase, "failed");
  assert.equal(failureReason(reopened.get()[0]), "This group can no longer take messages.", "the reason stays with the saved row");

  let reasonWhileSending: string | undefined = "unset";
  await reopened.dispatch("c1", async () => { reasonWhileSending = reopened.get()[0].reason; return receipt; });
  assert.equal(reasonWhileSending, undefined, "a new attempt starts without the old reason");
  assert.equal(reopened.get()[0].reason, undefined);
  assert.equal(marksFailure(reopened.get(), "c1"), false);
});

test("a failed row with no known reason says the standing sentence", async () => {
  const storage = new Storage();
  const sends = adapter(storage);
  sends.capture(command());
  await assert.rejects(sends.dispatch("c1", async () => { throw new Error("  "); }));
  assert.equal(failureReason(sends.get()[0]), standing());
  assert.equal(failureReason({ delivery: { failureCode: null } }), standing());
  const interrupted = new Storage();
  adapter(interrupted).capture(command());
  const reopened = adapter(interrupted);
  assert.equal(reopened.get()[0].delivery.phase, "failed", "a send that a reload interrupted is unconfirmed");
  assert.equal(failureReason(reopened.get()[0]), standing());
});

test("refused voice and missing local files keep actionable labels on the row", async () => {
  for (const [code, key] of [["empty_transcript", "outgoingMessages.noSpeechDetected"],
    ["local_upload_missing", "outgoingMessages.fileNoLongerOnDevice"]] as const) {
    const sends = adapter(new Storage());
    sends.capture(command());
    await assert.rejects(sends.dispatch("c1", async () => { throw new ApiError("Request refused", 422, code, false); }));
    assert.equal(failureReason(sends.get()[0]), t(key));
  }
});

test("a failed send changes nothing in the composer: its reason is on the row, and Retry and local Delete leave its notices alone", () => {
  const source = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
  const chat = source("../src/Chat.tsx");
  const failed = /!marksFailure\(deliveries\.get\(\), clientId\)\) setError\(e\);/;
  assert.match(chat, failed, "the composer says a send error only when no row shows the mark");
  const dispatch = chat.slice(chat.indexOf("function drain("), chat.indexOf("const uiDisabled"));
  assert.equal(dispatch.match(/setError\(e\)/g)?.length, 1, "one place raises a send error");
  assert.match(dispatch, /if \(!fromRow\) setError\(undefined\)/, "only a send from the composer clears the composer's error");
  assert.match(chat, /retryOutgoing=\{retryRow\}/);
  assert.match(chat, /const retryRow = useLatestCallback\(retryOutgoing\);/);
  const retry = chat.slice(chat.indexOf("function retryOutgoing("), chat.indexOf("useEffect(", chat.indexOf("function retryOutgoing(")));
  assert.match(retry, /deliveries\.retry\(row\.delivery\.clientId\)\) sent\(true\)/, "Retry queues the same message again from its row");
  assert.match(chat, /dismissOutgoing=\{deliveryRecovery \? undefined : dismissRow\}/);
  const dismiss = chat.slice(chat.indexOf("const dismissRow = "), chat.indexOf("[deliveries, controller]", chat.indexOf("const dismissRow = ")));
  assert.match(dismiss, /deliveries\.dismiss\(row\.delivery\.clientId\)/);
  assert.doesNotMatch(dismiss, /setError|setHoldNotice|setLiveNotice/, "Dismiss removes the row and nothing in the composer");
  const mark = source("../src/OutgoingMessages.tsx");
  assert.match(mark, /className="outgoing-failed-mark" aria-label=\{reason\}/, "the mark's label is the reason");
  assert.match(mark, /<small className="outgoing-failed-reason">\{reason\}<\/small>/, "the popover shows the reason");
});
