# Watch voice questions

**Ask Impo** is a watch-face complication alongside **Rewind 1 hour**, an app button,
and a parameter-free Siri/Shortcuts action. Every entry opens straight into
microphone recording. There is no text field, dictation editor or keyboard step.
The question complication uses `impo://ask/record`; circular, corner, inline and rectangular
families are supported. The first use still requires system microphone permission.
Siri entry waits until the Watch app becomes active before taking the microphone.

Tap **Send** to stop and send; a two-minute limit also finishes the clip. Leaving
the screen or an audio interruption finishes and saves the recording. An active
Rewind is saved before Ask Impo takes the microphone. Replies appear in the existing
Main Chat on the phone. The Watch does not create a Rewind Note or separate Task.

The Watch captures mono AAC in M4A locally, independently of phone reachability.
It keeps **one latest recording**. Starting a new capture replaces older unsent
local audio and cancels its queued file transfer. A failed microphone/storage
preflight preserves the previous clip. After sending, only a small receipt remains.
Previously accepted Main Chat messages remain in conversation history; replacing
local audio cannot retract a request already being accepted by the server.

A start announcement advances the phone's account-scoped latest-recording pointer.
While the Watch app is active, a live handshake wakes the phone and refreshes its
account and delivery status. Audio travels in bounded 32 KiB messages; each reply
confirms a durable prefix, so an interrupted transfer can resume. The completed
file also queues as a WatchConnectivity background fallback, and the phone copies
its temporary URL synchronously before the delegate returns. Both paths share the
same immutable audio digest and request ID. Older announcements, out-of-order
files and late receipts cannot restore or clear the latest clip. The manifest is
atomic; cleanup of obsolete audio is repeated on launch. Readable interrupted clips
recover on launch. An unfinished M4A that cannot be decoded remains local until a
replacement capture; the UI does not claim it was sent.

The phone sends the audio through `POST /api/v1/conversation/voice-messages` with
`steer: true`. The server transcribes and admits it into the same Main Chat.
The UUID, audio bytes, creation time, time zone and registered phone device binding
remain fixed for retries. Only server acceptance changes **Saved on this watch**
to **Sent to Main Chat** and releases the local audio. The phone installs its
receiver and restores authentication during application initialization, including
a background launch without a visible scene. Phone delivery retries transient
failures and connection/foreground sync; WatchConnectivity background scheduling
is OS-managed. The Watch distinguishes phone transfer, server submission, sign-in,
connection failure and a recording with no recognized speech. A manual **Retry
send** reuses the same recording; terminal speech/rejection errors request a new
recording instead of retrying indefinitely.
There is no token or provider secret on the Watch.

The recording binds to the last known signed-in account. A recording made before
any account is known stays local and binds once on first connection. Already-owned
audio never switches accounts. A production cold launch cannot advertise the
local development identity before sign-in restores. The Watch also ignores that
invalid account context from older phone versions. Previously bound recordings
are not reassigned; record again after connecting the correct account. The phone
uses its account-bound token provider,
and another account cannot read or submit it. A newer Watch recording replaces the
older local clip even after an account change. The phone keeps per-account latest
metadata so delayed transfers cannot resurrect superseded clips. The earlier text
shortcut protocol is retired; its queued text does not enter this voice outbox.

`WatchQuestionTests` checks replacement, durable ownership, late acknowledgements,
out-of-order files, bounded immutable audio, receipt-loss retries and replacement
during admission, cold-launch identity, resumable chunks and delivery errors.
`EchoWatchUITests` checks immediate microphone capture, absent
text fields, repeated offline recordings and the original Rewind flow. Simulator
checks do not validate physical microphones, Siri handoff, watch-face installation
or background delivery between real paired devices.
