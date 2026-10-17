# Rewind sessions

One Rewind recording, from the moment the user starts it to the moment it ends,
is a **session**. A session has a planned length chosen at start and ends on
its own at that length. Its note grows **while it runs**, as live entries
written from the audio uploaded so far ([echo-notes](echo-notes.md), Live
entries), and it is summarized **once, as a whole, after it ends**. Nothing is
summarized by the hour any more.

This replaces the earlier position that no recording boundary determines a
Note. The client already labels every sealed batch with the session it belongs
to (`SealedBatch.sessionId`, one UUID per start on iOS and Android, stored on
`listening_batches.session_id`); this contract gives that identity a lifecycle.

## Starting

The start control offers a length: **1, 2, 3 or 8 hours**. The chosen length
is the session's planned end: `plannedEndAt = startedAt + length`. There is no
open-ended session. The recording UI shows the absolute planned end in local
time. Lengths over an hour are part of **Impo Pro**
([plans and subscriptions](subscriptions.md)): a Free account registering a new
session longer than an hour (plus a minute of slack) receives 402
`subscription_required`, whatever the source. The iPhone app knows the plan
from the profile and shows the paywall when a Free user picks a longer length,
so the 402 is only a safety net; when it does arrive the client stops the
recording and says why rather than retrying.

The client sends `POST /api/v1/listening/sessions` with
`{sessionId, startedAt, plannedEndAt, timeZone, source?, batchIds?}` **before its first
batch, and waits for the 200**: the registration is the only way a session is
born, and a batch that names an unregistered session is refused with 409
`session_unknown` (the client registers, then uploads again). iOS and Android
register at capture start without a manifest, upload batches as they are
sealed, and iOS registers again on stop with the complete upload manifest in
`batchIds`; a recording session without a manifest adopts one from a repeat
with the same `startedAt` and `plannedEndAt`. The Watch registers at
start as well, with its own credential. The request is idempotent on `sessionId`;
a repeat with different values returns 409 `session_conflict`.

## Sources

A session's `source` says where the sound comes from: `phone` (the iPhone or
Android microphone, the default), `watch`, `desktop` (the Mac app: what plays
on the machine mixed with its microphone, below), or `network`, any process
that speaks this API, such as a meeting bot or the repository's simulator
(`npm run test:rewind`, `server/test/rewind-source.integration.ts`). The
server treats every source the same: one session, numbered parts, one end.
The source only tells the reader where a Rewind came from, and gives tests a
way to drive the whole pipeline without a device.

## Recording on the Mac

The Desktop app records a meeting the way the person hears it. Its macOS
helper (`Impo Computer Use`, the process that holds Screen Recording) takes
the system audio stream through ScreenCaptureKit — the mix sent to the output
device, so headphones change nothing — adds the microphone, and writes
16 kHz mono AAC parts of a minute (`desktop/mac/computer-use/Sources/AudioCapture.swift`).
The Electron main process is the device (`desktop/src/rewind.ts`): it
registers the session with `source: "desktop"` before the first part, uploads
each finished part as one batch with ids that stay the same until the receipt,
stops the recorder at the planned end, and sends `/end` once every part has
its receipt. Sign-out and quit stop the recorder and leave the session to the
abandonment timer; parts still on disk go up as late batches when the next
session starts on that Mac. There is no manifest: the Mac is online while it
records. The Rewind page in the Desktop app offers the same lengths as the
iPhone and opens the live note while it records; the browser has no recorder.

## Device credentials

A device that records on its own, today the Apple Watch, holds a credential
of its own rather than a signed-in session: the signed-in app mints one with
`POST /api/v1/devices/credentials` `{device: "watch"}` (201, the secret
`impo-device-…` is returned once and only its hash is stored) and hands it to
the device once, over the device's own channel. The device presents it as
`Authorization: Bearer impo-device-…` on every route and is the account. A
device credential cannot mint or revoke credentials (403). Sign-out revokes
them (`DELETE /api/v1/devices/credentials?device=watch`), account deletion
removes them, and a revoked or unknown credential is 401.

## Ending

A session ends at the earliest of:

- the planned end (`reason: "duration"`);
- the user's stop (`reason: "manual"`).

Pause, interruption, recorder replacement and resume keep the session and its
planned end. Starting again after a stop is a new session with a new ID; a
session is never reopened.

The phone ends the session locally with the existing timer and capture-health
checks, uploads its completed files, then sends
`POST /api/v1/listening/sessions/{id}/end` with `{endedAt, reason}` after every
declared part has a durable server receipt. The call is idempotent; a later call
with a different `endedAt` is ignored and returns the stored record.

**Abandonment.** A session the server has not been told to end ends itself:
the session's workflow (below) holds a timer at `plannedEndAt + 10 minutes`
and, when it fires without an end call, ends the session with
`endedAt` = the last accepted item's `endedAt` (or `startedAt` when there is
none) and `reason: "abandoned"`. An hour of recording is therefore processed
within an hour and ten minutes, whatever the phone does. A manifest session
whose declared parts are still missing ends the same way; the parts upload
later as late batches and reopen the summary, and the phone's eventual `/end`
returns the stored record.

## The workflow

One Rewind session is one Temporal workflow, `impo/echo-session/<sessionId>`,
and its lifecycle is the session's. Nothing in the Worker scans for sessions:

- **Birth.** `POST /listening/sessions` starts it (signal-with-start, so a
  repeated start only wakes it). Nothing else creates a session or starts its
  workflow; a batch for an unregistered session is refused.
- **Life.** Every write that changes the session wakes it with one signal,
  `echoSessionChanged`: the end call, a new batch accepted, a batch
  transcribed or failed (sent by the batch's own workflow), a recording
  deleted or its speakers reviewed. On
  each wake-up it reads the session and takes the next step: while
  `recording`, it advances the live entries ([echo-notes](echo-notes.md),
  Live entries) and sleeps until the next signal or the abandonment timer.
- **Tail.** Once ended, it waits for every recording to be terminal (at most a
  day: a recording still not transcribed then never finished uploading, and is
  marked `failed` with `upload_incomplete`; a later upload still transcribes it
  and rewrites the Note), flushes
  the live entries (`drained`), runs the speaker pass for the current revision
  (below), then the summary, and completes with the session's final status.
- **Rebirth.** A source change after the Note (a late batch, a deletion, a
  speaker review) marks the session dirty and wakes a new run of the same id,
  which takes the session through the tail again and rewrites the Note.

The workflow is the only writer of the session's entries and summary, so
`echo_sessions` holds product state only: status, the dirty flag, the live
cursor, the pass revision. It has no lease, token or attempt columns, and
nothing claims a row. Temporal owns every retry. Without Temporal the API
still records sessions, but nothing is summarized.

## Summary

Each session gets **at most one Note**, with the session's id
([echo-notes](echo-notes.md)). The session's workflow asks for the summary
when, and only when:

1. the session has ended (any reason), and
2. every recording of the session is terminal: `transcribed`, `failed` or `deleted`, and
3. the live entries are drained (or live entries are not configured), and
4. a recording changed since the last summary (or there has been none).

One call per run: the session's whole transcript goes to a fresh Agent Session
with no tools and comes back as the complete document. Nothing carries over
between sessions. A session whose recordings contain no speech produces no Note;
its status is `empty`. A batch that arrives after the summary (an offline phone
catching up), a speaker review, a deletion or a transcription retry marks the
session changed: its Note is hidden and a new run of the session's workflow
rewrites it in place. Failed transcription batches do not block the summary;
they are simply absent from it. A failed summary attempt is retried by Temporal,
three attempts in all; the workflow then marks the session `failed` until a
source changes.

## State

```text
EchoSession = { id: UUID, startedAt: timestamp, plannedEndAt: timestamp | null,
                source: "phone" | "watch" | "desktop" | "network",
                endedAt: timestamp | null, endReason: "duration" | "manual" | "abandoned" | null,
                status: "recording" | "ended" | "summarizing" | "summarized" | "empty" | "failed",
                recordingCount: integer, noteId: UUID | null, timeZone: string }
```

`status` moves `recording → ended → summarizing → summarized | empty | failed`.
`failed` means the summary's three attempts were spent (or the session is too
long for one call); a source change starts a fresh set of attempts. The iOS
list shows a pending status until the summary is ready.

| Endpoint | Result |
| --- | --- |
| `POST /api/v1/listening/sessions` | 200 `{session}`; 409 `session_conflict` |
| `POST /api/v1/listening/sessions/{id}/end` | 200 `{session}` |
| `GET /api/v1/listening/sessions/{id}` | 200 `{session}`; 404 for another account |
| `GET /api/v1/listening/sessions?limit=30&cursor=...` | `{sessions, nextCursor}`, newest first |

`noteId` is the session id while a current Note exists, else `null`.
`EchoRecord` gains `sessionId` (`null` only for a raw legacy upload). Note list
items and the Note detail carry `sessionId`. Deleting a session's last
recording removes its Note and marks the session `empty`; account deletion
removes sessions with the rest.

## Speakers: the session pass

Gemini labels speakers per request and keeps labels consistent for at most
30 minutes, so per-batch transcripts cannot say who spoke across a session.
Audio is therefore **retained** after transcription (`listening_batches.audio_source`;
deleted with the recording or the account), and once a session has ended with
every batch terminal and its live entries drained, the session's workflow runs
the pass for the current revision as its own steps (a pass that was `running`
when a run died is simply run again; every step is idempotent):

1. `planSessionPass` groups the session's batches, in capture order, into
   chunks of at most 15 minutes of speech;
2. per chunk, fanned out: `transcribeSessionChunk` joins the chunk's audio and
   sends it to Gemini with diarization once; then `embedSessionChunk` computes a
   duration-weighted mean voice embedding (ECAPA, ONNX, CPU) per chunk label
   from at most 60 seconds of its speech, skipping clips under one second;
3. `clusterSessionPass` clusters the chunk labels across the session
   (agglomerative, average link, cosine distance below 0.25) and writes the
   session transcript: every utterance with one session-wide speaker `S0…Sn`,
   its recording, and its capture time.

Activities are idempotent by (session, revision, chunk); the workflow only
orders them. A source change bumps the revision and restarts the pass. A pass
that cannot run — audio recorded before retention, a raw legacy upload, the
speaker model missing — is `failed`, and the Note uses the per-batch
transcripts instead; the Note's sources then carry per-recording labels as
before. The Note waits for the pass: a session is summarized once its pass is
`done` or `failed`. `GET /listening/sessions/:id` reports
`speakers: {status, count}`. Session speakers are not identities: `S2` is the
same voice throughout the session and nothing more. Measured on AMI and
AISHELL-4 meetings (2026-10-13): attribution within a chunk is 0.6–0.9, the
pass keeps that across the session with the right speaker count, and a
44-minute session completes in about 75 seconds on 2 vCPUs.

## Recording on iPhone and Apple Watch

The iPhone records locally and uploads **during** the session: it registers
the session at start and confirms that registration before the first part
goes up, seals every finished audio file into a batch and uploads it as soon
as it is sealed (Wi-Fi-only and offline rules unchanged), and polls
the session detail every five seconds while the recording screen is open so
the live entries and the transcription so far appear as they are written. On
stop, it drains the capture queue, finishes the last audio files, writes the
immutable list of every upload part ID of the session, registers that manifest
and uploads what is left before `/end`. Small files and signed S3 uploads
remain transport details; they do not create separate Rewinds in the UI. The
Watch records and uploads on its own (below).

`POST /api/v1/listening/sessions` accepts an optional `batchIds` array (0–3000
unique UUIDs) for these completed-device uploads. The array is immutable and
idempotent regardless of order. `/end` returns `409 session_incomplete` until every declared
part has a durable server receipt. Reserving metadata alone is insufficient:
`listening_batches.accepted_at` records durable workflow acceptance. An unexpected part or another account's
session returns `409 session_conflict`. Only then can the complete session be
summarized. A failed or interrupted upload retries the same IDs and bytes.

Session detail now includes `title`, `summary`, and, once every part is terminal,
`transcription`: the complete ordered speech, including uncited utterances.
`transcriptionIncomplete` identifies failed audio. Active or partially processed
sessions do not expose a partial transcription as a complete result; they carry
`live` instead ([echo-notes](echo-notes.md), Reading while live), whose
transcription stops at the watermark. Ownership and the source revision are
checked before returning the text.

The raw `POST /api/v1/listening/segments` ingestion endpoint is removed. Completed
sessions use the existing signed upload and batch receipt APIs. Historical
record reads, citation ownership, speaker edits and deletion still use the owned
record APIs; Android and Web also use those reads.

The Watch is a source of its own, as independent of the iPhone as the phone
is of it. It records with its own microphone into 30-second AAC parts, keeps
them on the watch, and speaks the API itself with its device credential
(Device credentials above): it registers the session (`source: "watch"`)
before the first part, uploads the parts in sequence order as it goes and
whenever it later has a connection, and ends the session once every part has
been acknowledged. Nothing is sent to the phone and nothing is imported by
the phone; the only thing the phone ever gives the watch is the credential,
once, over WatchConnectivity. Without a credential the watch keeps recording
and keeps the parts until it has one. While a Rewind records, the watch-face
complication shows the elapsed time.

The iOS and Android Rewind tabs list recording sessions. About you lives under the
agent profile. A session opens its summary, key points and chapter timeline, or
live chapters while it is recording and processing. Transcript opens a separate
reader containing all available speech, including uncited lines. Both readers
show speaker names and partial-transcription state. The note reader links to its
question conversations. There is no separate Notes destination.

Relevant checks: `npm run test:echo-notes`, `npm run test:echo-live`, `npm run test:listening`,
`npm run test:echo-session-pass`, `npm run test:swift`, the native iOS suite,
`EchoNotesUITests`, and `npm run test:watch -- --simulator <UDID>`.
Simulator checks do not establish physical Watch microphone quality, prolonged
wrist-down recording, battery duration or real paired-device background transfer.
