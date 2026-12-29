# Virtual conversation list

Adapted from Rebyte `cctools/frontend/src/components/agent-loop/chat-message-list` at the user's request on 2026-10-08. The component and reducer retain Rebyte's measured-height virtualization, incremental prepend/append/update operations, stable item identity, initial bottom placement and streaming follow behavior. It uses MIT-licensed `react-virtuoso` 4.18.16.

Impo uses Astryx stacks for the structural wrappers and keeps the structural styles in `../styles.ts`. `../ConversationHistory.tsx` adapts Impo messages and paging to this view. The message controller remains the owner of history and live subscriptions.

Local adaptations preserve the first visible row and its pixel offset when an older page arrives, including a concurrent append that does not follow the bottom. Automatic older-page reads require reader interaction after initial bottom placement. The adapter uses a 1600-pixel rendering buffer (Rebyte uses 8192; see W16 in `docs/web-rendering.md`) and keeps rich message rendering unchanged.
