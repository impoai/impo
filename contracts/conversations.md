# Conversations and Triggers

The product vocabulary is **Main Chat**, **Conversation**, **Gadget** and **Trigger**.
Main Chat is the person's primary conversation. All other threads, including those
bound to gadgets, are Conversations. A reply can finish; its conversation remains
available. A Trigger starts work from a time or a device event. A trigger is separate
from the reply it starts.

iOS, Web and Desktop use this vocabulary. Existing API paths, database kinds, notification
category values and durable identifiers remain compatible. In particular, `taskId`
is an existing route identifier, not the database `conversationId`. Do not exchange
these two UUIDs. `/tasks/:taskId/conversation` and `/tasks/:taskId/messages` remain
the shared history and command endpoints. `/scheduled-tasks` retains the existing
[time-trigger contract](scheduled-tasks.md), including independent occurrence
conversations and Temporal coordination.

## Gadget binding

`GET /api/v1/gadgets` includes an optional `conversation: { taskId } | null` alongside
the device's online state, capabilities, event descriptions and maker instructions.
A missing field is compatible with an older server. A null field means that the
gateway has not opened this gadget's conversation yet. No client infers a binding
from a title, display name or the list of recent conversations.

`POST /api/v1/gadgets/pairings/:pairingId/conversation`, with an empty JSON body,
opens or resumes the gadget's conversation and returns `{ taskId }`. The server
uses the authenticated account subject; the client cannot supply a subject,
conversation ID, node ID or alternate owner. A missing pairing returns 404 and a
pairing that has not registered a gadget returns 409. Existing history/message
endpoints independently enforce ownership.

The gateway stores the binding with the registered gadget. Concurrent app/device
opens share one in-flight operation. It persists the opening command ID and text
before sending to the API, so uncertain retries reuse the same durable command.
Unpairing does not resurrect a removed binding even if creation was in flight.
The conversation remains in history after unpairing.

Gadget UI embeds the same Conversation view used elsewhere. Device messages and
events appear there, and its app composer submits to that conversation. Device
status and capability details remain beside the conversation. Offline status does
not disable cloud conversation access; the command gateway still requires an
online device for device actions. This change does not introduce a queue for
executing stale commands after reconnection or change native permission grants.

Desktop native functions currently use the separate device-invocation transport.
Unifying desktop presence and routing with gateway Gadgets remains a separate
implementation step; the iOS Gadget list does not imply that it is complete.

Web and Desktop expose Gadgets with Conversation and Device views. They use the
same account-owned list, open-conversation and removal endpoints as iOS; Bluetooth
provisioning remains on iPhone. The embedded composer uses the gadget's `taskId`,
so it cannot accidentally send to Main Chat or grant native desktop capabilities.
