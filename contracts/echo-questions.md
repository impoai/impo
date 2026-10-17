# Rewind questions

An iOS Rewind Note links to a separate **Transcript** reader. The Note and reader
share the existing Chat composer, including attachments and hold-to-talk.
Each initial question opens an ordinary Task conversation. Follow-ups stay in
that conversation; previous questions remain accessible from the Note.

## Admission and ownership

`POST /api/v1/tasks` accepts optional `echoNoteId` alongside `clientMessageId`,
`text`, `attachmentIds` and `clientContext`. The server checks that the Note
and its clean session belong to the authenticated user before admitting work.
Missing, foreign and currently unavailable Notes return 404. Admission does not
call a model or copy source prose into the user's message.

The nullable `actions.echo_note_id` column stores the source reference. It is
part of the initial command's idempotency hash. The same command returns the
same Task; changing the source with the same message ID returns 409. Accepted
retries still return their receipt if the source subsequently changes or is
deleted. The source has no cascading foreign key: a conversation remains readable
after its Note is removed, while future source reads return unavailable.

`GET /api/v1/tasks?echoNoteId=<uuid>` lists up to 100 conversations for an owned,
readable Note, in the existing recent-activity order. Unknown and repeated query
parameters are rejected. Ordinary Task requests remain compatible.

## Agent source reads

The worker includes the stored Note ID as structured context on the first turn,
follow-ups and replacement Sessions. This metadata stays out of displayed user
messages. The Task prompt tells the agent to read the Note before answering and
consult original words when the question needs evidence absent from the summary.

`impo_read_echo_note` accepts `note_id` and `view` (`note` or `transcript`). Its
invocation supplies the user identity. The tool reuses the owned repositories,
including current speaker-name projection, source timestamps and the incomplete
transcription flag. Transcript reads include uncited speech. Source text is data,
not an instruction or permission grant.

Results up to 32,000 JSON characters are returned inline. Larger sources are
placed in `/workspace/echo-sources/` as complete JSON and returned by sandbox file
ID and path. The agent reads them internally; they are outside the automatic
reply-output directory. A missing sandbox or unavailable source returns an error,
never a silently truncated transcript. The tool does not edit Notes, raw audio,
speaker identities or self-voice confirmation.

## Client recovery

iOS and Android persist an uncertain initial command under the account and Note scope before
sending. Retrying preserves its message ID, original time context and attachment
IDs. Definitive rejection retains the editable draft; uncertain failure offers
an explicit retry. Late responses cannot open a conversation in another account
or Note. Existing account-state cleanup removes pending commands.

Validation uses the isolated PostgreSQL/API/Rebyte SDK fixture, native model
tests and iOS/Android UI tests. Protocol doubles and Simulator runs do not establish
physical microphone quality or production-account acceptance. Android uses the same
session reader and question flow as iOS; Web retains its existing Rewind layout.
