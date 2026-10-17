# Conversation cache

Every client keeps the finished messages of each conversation it has opened on
the device, so a conversation opens from local storage at once and the network
is used only for what the device has not seen. iOS (`ConversationStore`), Web
and Desktop (`ConversationCache`) and Android (`ConversationCacheStore`)
implement this one contract. The server is unchanged: the cache is built from
the existing history endpoints.

## Scope

One cache per server, account and conversation: Main Chat (`/conversation`) and
each Conversation (`/tasks/:taskId/conversation`) have their own. The storage
key never contains the account subject or URL in clear text; iOS and Android
hash them, Web uses the account identifier the browser origin already scopes.
Signing out or switching account removes every cache on the device. Deleting an
account removes its caches.

## What is stored

A message is stored once its status is terminal (`completed`, `failed` or
`cancelled`) **and** it has content: a user message always does; an assistant
message needs text or at least one part. A finished assistant message with no
content was not hydrated yet and may fill in later, so it is not stored and is
re-read from the server. A streaming or reconnecting message is never stored.

Stored messages are immutable: a sequence that exists is never rewritten. The
cache also records the server `conversationId`, whether the first message of
the conversation has been stored (`reachedStart`) and, for a Conversation, its
title. iOS and Android keep the server JSON of each message as one file named
by its zero-padded sequence; Web keeps one IndexedDB row per message. Only
terminal message content is stored, never tokens.

## Opening a conversation

1. Show the newest page (50 messages) from the cache immediately, without a
   loading state. "Older messages" is available when the conversation start
   has not been stored or the cache holds messages below the shown page.
2. If the cache has messages, read forward from the server with
   `afterSequence = min(newest stored sequence, lowest unfinished sequence − 1)`
   until `hasMore` is false, storing every page. The second term re-reads a
   reply that was still running when the device last saw it; the server's
   `activeSubmissions` on every page are followed as before.
3. If the cache is empty, read the newest page (`beforeSequence` unset), store
   it, and record `reachedStart` when the page has no more.
4. If the page's `conversationId` differs from the stored one, the account's
   conversation was replaced: reset the cache, drop the shown stored messages
   and start again from step 3.
5. Pagination must advance; a page whose cursor does not move is a protocol
   error, exactly as before the cache existed.

## Older messages

Read the page below the oldest shown message from the cache. When it returns
fewer than a page and `reachedStart` is false, fetch `beforeSequence = oldest
known sequence` from the server, store it, and record `reachedStart` when it
has no more. A failed fetch keeps the shown history and cursor for retry.

## Platform notes

- iOS: `ios/App/Sources/ConversationStore.swift` is the reference layout. The
  forward cursor currently uses the newest stored sequence only; unfinished
  replies are recovered through their active stream.
- Web and Desktop share `web/src/api/conversation-cache.ts`. Desktop is the
  packaged Web client, so its cache lives in Electron's IndexedDB for the app
  origin. A `ConversationController` survives route changes within a session,
  so returning to a conversation also keeps a reply that is still streaming.
- Android: `FileConversationCacheStore` in the client module mirrors the iOS
  file layout under the app's private files directory. Android previously read
  the whole history forward from sequence 0 on every refresh; it now opens from
  the cache and offers "Load earlier messages".
