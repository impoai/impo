# Chat day separators

Main Chat, Conversations and Gadget conversations use the same date rules on
iOS, Android and Web/Desktop. Web and Desktop share one React implementation;
SwiftUI and Compose each render native views. These rules do not change the
server API, message order, storage or conversation lifetime.

- Use each message's actual `createdAt`, converted to the device's current time
  zone and Gregorian calendar day. Today means the local calendar day, not the
  preceding 24 hours. Yesterday means the preceding local calendar day, including
  daylight-saving and year boundaries.
- Display `Today`, `Yesterday`, or an English abbreviated month/day/year such as
  `Oct 14, 2026`. A centered, muted, medium-weight label with subtle lines on both
  sides uses the existing Manus typography and semantic light/dark colors.
- Insert a separator before the first displayed message with a valid timestamp
  and when the next valid timestamp belongs to a different day. Missing or
  invalid timestamps display no invented date and do not reset the last known
  day. Preserve sequence order; do not sort or regroup messages by timestamps.
- A separator is presentation within its message row, not a message or activity.
  Keep message IDs, unread counts, search, streaming and accessibility intact.
  Expose the date as an accessibility heading without announcing decorative lines.
- Preserve timestamps through history, cache restoration and model conversion.
  Optimistic input uses its original local submission timestamp. A new streamed
  reply may use its first observed time until authoritative history arrives;
  subsequent chunks must not change that provisional timestamp.
- Older-page insertion must preserve the visible message body's pixel position,
  including when an existing first-row separator disappears after a same-day
  prepend. A concurrent live append must not pull a history reader to the bottom.
- Recompute relative labels at local midnight and on foreground/time-zone/time
  changes. Timers belong to the visible client and stop with it. Changing the
  date label must not replace messages, reset scrolling or count as new content.

`fixtures/chat-day-separators.json` holds cross-platform examples. The local
synthetic API supports `--day-history --long-history 120 --gadgets`, with optional
`--rich-history --history-delay-ms 1000`. Its last 50 messages span Yesterday and
Today; the next older page extends the same Yesterday group and reaches an older
date. Task and Gadget conversations also span days. `GET /fixture/chat-days`
returns the fixture's clock, zone, message IDs and timestamps for UI assertions.
No production user, model, credentials or device permission is involved.
