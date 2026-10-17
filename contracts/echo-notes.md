# Rewind Notes

The iOS library has one **Recordings** list. A recording opens while it is
still running: its note grows as the conversation goes on, entry by entry, and
the summary and key points arrive when it ends. Each completed recording opens
its summary and key points, the chaptered timeline, and the full
**Transcription** in time order.
The Note schema remains the summary representation used by the other clients. A Note is the summary of one [Rewind session](echo-sessions.md)
and has the session's id: under one id hang the session's recordings with their
transcripts, and the one document written from them. Notes are read-only and
separate from personal memories and Feed. All speakers contribute, including
unconfirmed voices. A passage excluded from personal memory remains part of its
session; deleting the original recording removes it from the Note as well.

The iOS reader supports [manual speaker names](echo-speaker-names.md). Names
replace anonymous labels in generated prose and source labels on read, without
rewriting the underlying document or transcript.

## Live entries

A Note is written in two stages. While the session runs, the Worker appends
**entries** to its timeline; when the session has ended and its sources are
complete, one final call adds the overview, highlights, decisions, actions and
questions on top. The user sees the timeline grow during the meeting and finds
the same timeline, with the summary above it, afterwards.

**The unit.** An entry covers roughly two minutes of speech: zero to three short
bullets, each with citations, plus the capture range it covers. Entries are
appended in capture order and **never rewritten**; a wrong entry can be dropped
by the final pass, never edited. Entries never name speakers in their text;
the citations carry the speaker. Entries are grouped into **chapters**: an entry
opens a chapter with a heading when the conversation moved to a new topic.
Headings are provisional until the final pass, which may rename them or merge
consecutive chapters. Every utterance is summarized at most once: each entry's
range starts where the previous one ended.

**Watermark and window.** Batches transcribe in parallel and finish out of
order. The watermark is the capture start of the session's earliest batch that
is still `pending` or `transcribing`; when none is, it is the session's end
(or now, while recording). The window is every transcribed utterance from the
cut (the end of the last entry) up to the watermark, so the model only ever
sees contiguous text that will not change. An entry is attempted when the
window holds at least 45 seconds of speech for a session's first entry and
120 seconds after that, or when the session has ended
and every recording is terminal (the flush). A window is re-examined only
after another batch finishes, so a stalled transcription stalls the timeline
rather than producing an entry from a gap.

**Deciding the cut.** One call to the decision model (TypeSafe Jev,
`TYPESAFE_API_KEY`; `POST https://api.typesafe.ai/v1/systemone`) takes the
current chapter (heading and its last bullets) and the window's numbered
utterances, and answers, in one request: does the window open a new chapter;
at which line, if any, does the topic change later in the window; does the
window end in the middle of an unfinished thought, and from which line; and how
much of the window is worth noting. Code turns the answers into the cut:

1. a topic change at line k closes the entry at line k − 1, so an entry belongs
   to exactly one chapter; the lines from k on wait for the next window;
2. otherwise an unfinished tail of at most 90 seconds is carried into the next
   window; a longer tail is summarized now;
3. the flush, and a window above eight minutes of speech, always cut at the end;
4. a window the model rates as holding nothing worth noting advances the cut
   without an entry and without a writing call.

**Writing the entry.** One Gemini call (`ECHO_LIVE_MODEL`, default
`gemini-3.8-flash`, JSON output by schema, through the existing
`GEMINI_API_KEY`, no Rebyte Session) receives the chapter so far, whether this
entry opens a chapter, and the cut part of the window with utterance ids. It
returns the heading (only for a new chapter) and the bullets, each citing the
ids that support it. The server validates provenance exactly as for the
document: unknown ids are dropped, a bullet without a real citation is
dropped, an entry without bullets is not stored but still advances the cut.
Neither model runs inside an API request.

**Entry state.** `echo_note_entries` holds one row per entry (session, ordinal,
optional heading, capture range, bullets with citations, the recordings cited).
`echo_sessions` carries the live cursor: `live_status` (`pending`, `drained`,
`off`), `live_cut_at` and `live_evaluated_at`: product state only, no lease,
token or failure count. A session is `drained` once it has ended, every recording is terminal and the
flush has run; the final summary waits for that. Deleting a recording removes
its ids from every entry and drops bullets and entries left without a
citation; a speaker review changes nothing in entries, since they name no
speakers.

**The workflow.** Entries are a step of the session's own Temporal workflow,
`impo/echo-session/<sessionId>` ([echo-sessions](echo-sessions.md), The
workflow). Each time the workflow is woken by a transcribed batch it runs one
activity (advance up to twelve windows) and sleeps again on the next signal;
after the end it runs the flush the same way and the session drains. Nothing
scans for sessions. The workflow is the only writer of a session's entries, so
no row is claimed or fenced: each window commits its entry and the cut in one
transaction, and a retry continues from the committed cut. Temporal owns the
retries (eight attempts, 15 s to 5 min apart). When an activity's retries are
spent, a session still recording is tried again after five
minutes; an ended session is marked `drained` without the rest of its entries,
so the final summary still happens with what was written. Without
`TYPESAFE_API_KEY` the workflow skips entries, the final summary does not wait
for a flush, and the final pass writes the whole document as before, without
chapters; with the key but without Temporal the Worker refuses to start.

**Reading while live.** `GET /api/v1/listening/sessions/:id` carries `live`
while the session has no Note: `chapters` (the entries grouped by heading, in
the final document's chapter shape), `transcription` (the transcribed speech up
to the watermark, per-recording speaker labels) and `coveredUntil` (the cut).
Clients poll the detail every five seconds while a session is `recording`,
`ended` or `summarizing`, and render the chapters above the transcription;
a reader that opens later simply receives the latest state. The complete
`transcription` field still appears only when every recording is terminal.

## The summarizer

The session's workflow asks for the summary once the session is due: ended,
every recording terminal (`transcribed`, `failed` or `deleted`), the live
entries drained, the speaker pass done or failed, and changed since the last
summary. The summary activity marks the session `summarizing`, reads its whole
transcript, and makes **one call** to a fresh Agent Session with no tools,
whose instructions are only the Note format and the editorial rules. The
response is the complete document. Nothing carries over between sessions: no
persistent workspace, no catalog, no receipts, no merge or withdraw. The API
never calls a model; reading never starts generation.

Evidence comes from the session pass when it ran (`sessionId:sN`, one speaker
namespace for the whole session) and otherwise is one source per utterance
(`recordingId:uN`) with its recording-local speaker label,
confirmed-self flag, memory exclusion, text and capture range. Above 300,000
characters of evidence the session is sent per recording instead
(`recordingId:transcript`, speaker labels inline); above 1,000,000 characters it
is too long for one call and the session fails visibly. Transcribed silence
makes an `empty` session and no call.

The document and the session's state commit together, after checking that no
recording changed status or speaker revision since the activity read them; a
change discards the answer, leaves the session due, and the workflow runs the
summary again on the new sources. Each activity attempt is one try; Temporal
retries a failed attempt (three attempts, 15 s then 1 min apart), and the
workflow marks the session `failed` when they are spent. Evidence too long for
one call, or a creation the provider rejects, is not retried. A source change
gives a `failed` session a fresh set of attempts. An attempt that ends without
an answer leaves its run open: the next attempt reconciles an uncertain
provider creation from the run's metadata, or reuses a completed answer that
failed to store, before a second Session is made. An invalid answer closes the
run, so the next attempt starts a new one. Provider Sessions used by summaries
are recorded for account deletion.

## Document and sources

The document reads like a meeting summary, not prose: a `title`; `overview`
paragraphs (what the session was, who took part by role or label, what it was
about); `highlights`, two to six bullets with the outcomes; then, when the
session had live entries, `chapters`: the timeline in capture order, each
chapter with a `heading`, `startedAt`, `endedAt` and `items` that carry the
entry's `startedAt` and `endedAt` beside the usual bullet fields; then
`sections` by topic in importance order, each with a `heading`, a `kind`
(`topics`, `decisions`, `actions`, `questions`) and `items`. With chapters
present the final call writes no `topics` sections: the timeline is the
topic structure, and the call only adds the overview, the highlights and the
decision, action and question sections, and returns a final heading per
chapter (consecutive chapters given the same heading merge). The entries'
text is kept verbatim; their citations are mapped onto the session pass's
utterances by recording and capture-time overlap, and a bullet whose
citations all vanished is dropped. An item is a bullet: an
optional short bold `lead` ("项目进展", "Open question"), its `text`,
`sourceIds`, and up to one level of `children` sub-bullets. Decision, action and
question sections appear only when supported.

A section may also carry one **table** below its bullets, or a table alone:
`{ caption?, columns: string[], rows: cell[][] }`, where a cell is
`{ text, sourceIds }` and an empty `text` is an empty cell (clients show a
dash). The Agent writes a table only when several items share the same few
attributes and the reader would compare them: work items with their progress
and expected completion, tasks with owners and deadlines, options with their
pros and cons. Rows are the items and the first column names the row. The
validator keeps the table's shape: two to five columns, two to thirty rows,
one cell per column (extra cells dropped, missing ones empty), 60 characters
per column header and 400 per cell. A cell whose citations all vanished is
emptied, a row whose first cell is empty is dropped, and a table left with
fewer than two rows is dropped. With live chapters, a `topics` section
survives only as its table (its bullets are dropped): the timeline is the
topic structure, and a table compares across the whole session. Live entries
never write tables.

For readers written before items, every section also carries derived
`paragraphs` (lead and text joined, sub-bullets as their own paragraphs, and
one paragraph per table row: the first cell, then each filled column as
"column: text"); stored documents from before this shape are served the same
way with empty `highlights`. A reader that draws tables ignores the row
paragraphs.

Clients render native selectable text with inline citation markers: small
numbered superscripts after each paragraph, bullet or table cell, numbered in
first appearance order across the document, that open the cited source
(speaker, time, words, and the original Rewind) in place. No separate source
lists. Tables are native grids with a header row; a table wider than the
screen scrolls sideways. Each chapter of the timeline is a tinted heading chip
in one of five tones (green, pink, orange, blue, violet, by chapter index) with
a rail in that tone down the left of its bullets, the same hues on iOS,
Android, Web and Desktop. Web and Desktop use Astryx. No HTML execution or
editing is part of the format.

Every paragraph and item cites known sources. The validator checks provenance,
not coverage or the semantic truth of a paraphrase: a long session has
recordings the document rightly leaves out. Limits: 180 characters per title
or heading, 60 per lead, 6,000 per text, 100 items per section, 20 children
per item, 8 highlights, 40 citations per item, 24 sections, 50,000 characters
per document.

New multi-file transcription preserves each decoded file's media interval and
maps utterance offsets back into that file's capture interval. Removed silence
does not shift later clock times. Legacy or unmapped utterances use the original
recording range. The Agent never supplies clock times. Rewind audio is deleted
after successful transcription; Notes do not promise playback.

## Ownership, changes and storage

PostgreSQL stores the document, its cited source references, and the session's
summary state (`echo_sessions`, `echo_notes`, `echo_note_runs`). Original text
remains in the transcript archive; detail reads hydrate only the cited sources.
A recording's deletion or speaker review marks its session changed: the Note is
hidden at once and rebuilt by the next run. Deleting a session's last recording
makes it `empty` and removes the Note. Account deletion removes sessions, Notes
and runs, and the provider Sessions they used. Memory and Feed retain their
existing confirmed-self eligibility rules.

## HTTP API

All endpoints require the current Impo account:

| Endpoint | Result |
| --- | --- |
| `GET /api/v1/echo/notes?limit=30&cursor=...` | `notes` and opaque `nextCursor`; limit 1–100 |
| `GET /api/v1/echo/notes/:id` | `{ note }` with `document` and hydrated `sources`; `:id` is the session id |

List items contain `id`, `sessionId` (the same value), `status: "ready"`,
`title`, `summary`, `startedAt`, `endedAt` and `updatedAt`. Only sessions whose
Note reflects their current sources are returned; a changed session's Note is
hidden until rebuilt, including from pagination. Detail reads return 404 for any
unavailable or foreign note. Clients display no generation state and no retry
action; the former `/retry` endpoint is gone. All clients automatically append
earlier pages near the end of the list and preserve the visible notes. Page
failures pause automatic loading and offer an explicit network retry at the
bottom; no next cursor means no more requests. Sources open through the owned
`GET /api/v1/listening/segments?ids=...` route.

Apply the Drizzle schema with the root `npm run db:push` after the session
migration's `prepare` step and before its `sessions` step
([echo-sessions](echo-sessions.md), Migration); the live entry table and the
session's live columns are added the same way. Validate with
`npm run test:echo-notes`, `npm run test:echo-live`, `npm run test:background`, `npm run test:accounts`,
`npm run test:listening-batches` and `npm run test:server`.
`npm run test:echo-notes:live` checks a real Agent call with synthetic
evidence. Real transcription, physical capture, semantic model quality and
deployed accounts remain separate acceptance checks.
