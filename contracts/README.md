# Impo client API

The Impo apps send authenticated commands to the hosted API and subscribe to
events for live replies. The clients own the interface, device permissions and
local capture. Browse the client implementations for request and response types,
stream handling and recovery.

Clients send commands as JSON under `/api/v1`. Replies use server-sent events.
Closing a subscription stops delivery to that client. A client can reconnect to
the same submission to recover its reply or send a separate cancel command.

| Client | API source |
| --- | --- |
| iPhone and Apple Watch | [InstantClient](../ios/Packages/InstantClient/Sources/InstantClient/) |
| Android | [Kotlin client](../android/client/src/main/kotlin/ai/impo/client/) |
| Web and Desktop | [Web API client](../web/src/api/) |

This directory also contains the [generated UI format](generated-ui/) and
[sample client payloads](fixtures/).
