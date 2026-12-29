import test from "node:test";
import assert from "node:assert/strict";
import type { Message, Part } from "../src/api/types.ts";
import { MemoryConversationCache } from "../src/api/conversation-cache.ts";
import {
  eventAccessibleLabel,
  eventTime,
  gadgetLabel,
  gadgetOrigin,
  liveLabel,
  liveMinutes,
  quietReply,
  spokenCaption,
  unstartedReply,
  transcriptLine,
  voiceCaption,
} from "../src/gadget-conversation.ts";

const message = (
  role: string,
  text: string,
  parts: Part[] = [],
  status = "completed",
): Message => ({
  id: `${role}:${text}`,
  role,
  sequence: 1,
  text,
  status,
  createdAt: "2026-10-24T09:05:00Z",
  parts,
});
const gadget = (data: unknown): Part => ({ type: "data-impo-gadget", data });

test("gadget origins are read from the data-impo-gadget part", () => {
  assert.deepEqual(
    gadgetOrigin(message("user", "Set a timer", [gadget({ origin: "voice" })])),
    { origin: "voice" },
  );
  assert.deepEqual(
    gadgetOrigin(
      message("user", "Shaken", [
        { type: "text", text: "Shaken" },
        gadget({ origin: "event", name: "shaken", label: "Shaken" }),
      ]),
    ),
    { origin: "event", name: "shaken", label: "Shaken" },
  );
  assert.deepEqual(
    gadgetOrigin(
      message("user", "", [
        gadget({
          origin: "live_session",
          startedAt: "2026-10-24T09:00:00Z",
          endedAt: "2026-10-24T09:06:00Z",
          transcript: [
            { who: "person", text: "How long is left?" },
            { who: "robot", text: "dropped" },
            { who: "gadget", text: "Nine minutes." },
          ],
        }),
      ]),
    ),
    {
      origin: "live_session",
      startedAt: "2026-10-24T09:00:00Z",
      endedAt: "2026-10-24T09:06:00Z",
      transcript: [
        { who: "person", text: "How long is left?" },
        { who: "gadget", text: "Nine minutes." },
      ],
    },
  );
  assert.deepEqual(
    gadgetOrigin(message("assistant", "Okay", [gadget({ origin: "spoken" })])),
    { origin: "spoken" },
  );
});

test("unknown, malformed or misplaced origins render as ordinary messages", () => {
  for (const m of [
    message("user", "Hi"),
    message("user", "Hi", [gadget({ origin: "live_request" })]),
    message("user", "Hi", [gadget({ origin: "event", name: "shaken" })]),
    message("user", "Hi", [gadget({ origin: "spoken" })]),
    message("assistant", "Hi", [gadget({ origin: "voice" })]),
    message("user", "Hi", [gadget("voice")]),
  ])
    assert.equal(gadgetOrigin(m), undefined);
});

test("a Live session lasts whole minutes, at least one", () => {
  const at = (seconds: number) =>
    new Date(Date.parse("2026-10-24T09:00:00Z") + seconds * 1000).toISOString();
  assert.equal(liveMinutes(at(0), at(10)), 1);
  assert.equal(liveMinutes(at(0), at(89)), 1);
  assert.equal(liveMinutes(at(0), at(90)), 2);
  assert.equal(liveMinutes(at(0), at(360)), 6);
  assert.equal(liveMinutes("bad", at(360)), 1);
  assert.equal(liveLabel(at(0), at(360)), "Live · 6 min");
});

test("captions and lines name the gadget, or your gadget when it is not known", () => {
  assert.equal(voiceCaption("Desk companion"), "Said to Desk companion");
  assert.equal(voiceCaption(), "Said to your gadget");
  assert.equal(voiceCaption(" "), "Said to your gadget");
  // The reply's label names the gadget, so its caption does not.
  assert.equal(spokenCaption(), "Spoken aloud");
  assert.equal(gadgetLabel("Desk companion"), "Desk companion");
  assert.equal(gadgetLabel(), "Your gadget");
  assert.equal(
    transcriptLine({ who: "person", text: "Hi" }, "Desk companion"),
    "You: Hi",
  );
  assert.equal(
    transcriptLine({ who: "gadget", text: "Hello" }, "Desk companion"),
    "Desk companion: Hello",
  );
  assert.equal(
    transcriptLine({ who: "gadget", text: "Hello" }),
    "Your gadget: Hello",
  );
  assert.equal(
    eventAccessibleLabel("Desk companion", "Shaken", "09:05"),
    "Desk companion: Shaken, 09:05",
  );
  assert.equal(
    eventAccessibleLabel(undefined, "Shaken", "09:05"),
    "Your gadget: Shaken, 09:05",
  );
  assert.equal(eventTime(new Date(2026, 9, 24, 7, 4)), "07:04");
  assert.equal(eventTime(new Date(2026, 9, 24, 21, 30)), "21:30");
});

test("only a finished reply with nothing to show is quiet", () => {
  assert.equal(quietReply(message("assistant", "")), true);
  assert.equal(quietReply(message("assistant", "  ")), true);
  assert.equal(
    quietReply(
      message("assistant", "", [
        { type: "text", text: "" },
        { type: "data-instant-step", data: {} },
        {
          type: "dynamic-tool",
          toolName: "impo_gadget",
          state: "output-available",
          output: {},
        },
      ]),
    ),
    true,
  );
  // Running, failed and stopped replies keep their row and status.
  for (const status of [
    "streaming",
    "queued",
    "failed",
    "cancelled",
    "reconnecting",
  ])
    assert.equal(quietReply(message("assistant", "", [], status)), false);
  assert.equal(quietReply(message("assistant", "Hey")), false);
  assert.equal(quietReply(message("user", "")), false);
  assert.equal(
    quietReply(message("assistant", "", [{ type: "text", text: "Late text" }])),
    false,
  );
  assert.equal(
    quietReply(
      message("assistant", "", [
        {
          type: "data-instant-file",
          data: {
            schemaVersion: 1,
            fileId: "f",
            name: "notes.pdf",
            mediaType: "application/pdf",
          },
        },
      ]),
    ),
    false,
  );
  assert.equal(
    quietReply(
      message("assistant", "", [
        {
          type: "data-impo-products",
          data: { schemaVersion: 1, selectionId: "s" },
        },
      ]),
    ),
    false,
  );
});

test("the local cache keeps a Live session, whose text is empty", async () => {
  const cache = new MemoryConversationCache();
  const live = message("user", "", [
    gadget({
      origin: "live_session",
      startedAt: "2026-10-24T09:00:00Z",
      endedAt: "2026-10-24T09:06:00Z",
      transcript: [{ who: "person", text: "Hi" }],
    }),
  ]);
  await cache.store([live]);
  const [stored] = await cache.latest();
  assert.equal(gadgetOrigin(stored)?.origin, "live_session");
});

test("a running reply with nothing to show yet has no row; Thinking… stands for it", () => {
  for (const status of ["streaming", "queued", "in_progress"])
    assert.equal(unstartedReply(message("assistant", "", [], status)), true);
  assert.equal(unstartedReply(message("assistant", "  ", [{ type: "text", text: "" }], "streaming")), true);
  assert.equal(unstartedReply(message("assistant", "Hel", [], "streaming")), false, "the first text gives it a row");
  assert.equal(unstartedReply(message("assistant", "", [{ type: "data-instant-step", data: { title: "Searching the web", status: "running" } }], "streaming")), false,
    "a step is shown in the reply's own row");
  assert.equal(unstartedReply(message("assistant", "", [{ type: "data-instant-device-request", data: {} }], "streaming")), false);
  assert.equal(unstartedReply(message("assistant", "", [{ type: "data-instant-file", data: { schemaVersion: 1, fileId: "f", name: "notes.pdf" } }], "streaming")), false);
  for (const status of ["completed", "failed", "cancelled", "reconnecting"])
    assert.equal(unstartedReply(message("assistant", "", [], status)), false, `${status} keeps its own rule`);
  assert.equal(unstartedReply(message("user", "", [], "streaming")), false);
});
