# Rewind speaker names

The iOS Rewind reader places a **People** row above the Note and Transcription.
Tap an anonymous label, enter a name or choose a saved name. The sheet includes
a short excerpt to help identify the voice. Removing a name restores the label
in this Rewind and leaves the name available for reuse.

Names belong to the account. They are manually assigned to voices in one Rewind,
not automatically matched across recordings. Naming a voice does not confirm
the user's voice, change Memory exclusions, or enroll a voice identity.

## API

- `GET /api/v1/listening/speaker-names?q=...` returns `{names: [{id, name}]}`.
  Search is an optional case-insensitive substring, limited to 160 characters.
  Results are sorted by normalized name and limited to 50; search reaches names
  outside the initial result set.
- Session detail adds optional `speakerLabels: {revision, passRevision, items}`.
  Each item contains `speaker` (the original `S0`, `S1`, etc.), `sample`,
  `displayName` (the assigned name, or the placeholder `Speaker N` where `S0`
  is Speaker 1), and optional `nameId` and `name`. Generated prose and
  transcript headers show `displayName` for every label, assigned or not, so
  no reader ever sees a raw `S0` or `spk:0`; clients render speaker mentions
  as badges. Labels are available only for the current,
  successful session-wide speaker pass. Unknown voices and recording-local
  fallback labels cannot be named as whole-session identities.
- `PATCH /api/v1/listening/sessions/:id/speaker-names` accepts
  `{speaker, name, revision, passRevision}` and returns `{session: ...}`.
  A string creates or reuses a saved name; `null` removes this assignment.
  Names are normalized with NFKC, trimmed and whitespace-collapsed, limited to
  80 Unicode code points, and reject control/format characters. An account's
  case-insensitive normalized name is unique; existing display spelling wins.
  The client uses that returned spelling.

Unknown/other-account sessions return 404. Invalid fields return 400. Stale
revisions or unavailable/unknown voices return `409 speaker_names_changed`.
Updates lock the owned session and advance the independent naming revision.
Clients refresh before retrying a stale edit. Account deletion removes the
library and assignments. The library is never stored in device preferences.

## Presentation and provenance

Session and Note titles, summaries and generated prose are projected using the
current names on read, including nested bullets, headings, legacy paragraphs
and shared plain text. Citation and transcription sources keep their original
`speaker` and add optional `speakerName`. Spoken words and citation IDs remain
unchanged; generated headers in coarsened citations receive the display names.
Older clients can ignore these additive fields.

Assignments are bound to the session pass revision. New audio, deletion or
reprocessing invalidates the assignments when it changes that revision; saved
names remain available for a new manual choice. Naming alone does not change
that revision, dirty the Note, call an agent, alter archived text, or change
retained audio. The summarizer uses exact supplied session labels so later
display-name changes do not require generation.

`echo_speaker_names` stores the deduplicated account library. `echo_sessions`
stores the label-to-name-ID map and both revisions. Drizzle entities define the
additive schema; apply through the normal schema-push workflow before deploying
the new API. Do not create a migration history.

Validation: `npm run test:echo-notes`, `npm run test:accounts`, server unit tests,
Swift client tests, `EchoNamesModelTests`, and `EchoNotesUITests`. Synthetic UI
checks do not establish real conversation diarization accuracy or physical
microphone/background behavior.
