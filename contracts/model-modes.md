# Model modes

The original native `mode` preference has two stable, case-sensitive values:
`Balanced` and `Power`. `GET /api/v1/profile` returns the signed-in account's
**effective** mode, defaulting to `Balanced`. `PATCH /api/v1/profile` accepts a
partial update such as `{"mode":"Power"}`. Unknown values, null and
caller-supplied ownership fields are rejected. Older clients can omit `mode`
without overwriting it.

Power is part of **Impo Pro** ([plans and subscriptions](subscriptions.md)).
Choosing it on a Free account returns 402 `subscription_required`; the iPhone
app shows the paywall instead of an error. The stored preference survives a
lapsed subscription, but every accept path runs a lapsed Power preference as
Balanced, and the profile reports `Balanced` until the plan is Pro again.

PostgreSQL `user_profiles.mode` is authoritative. The existing iOS `instant.mode`
key remains a device cache; Android stores the value in its account-scoped profile.
Both Settings screens expose the selector outside debug mode and show sync errors.
They display tier names and benefit descriptions, without provider or model names.
iOS changes its selected value after server acknowledgement; Android retains a
pending account-scoped patch for retry across restarts. Opening Settings refreshes
the server preference. Signing out clears the previous account's visible choice.

## Runtime behavior

`server/src/model-modes.ts` maps tiers to server-controlled Rebyte model IDs:

| Mode | Intended model | Rebyte ID |
| --- | --- | --- |
| Balanced | DeepSeek V4.1 Flash | `deepseek-flash` |
| Power | Claude Sonnet 5.5 | `claude-sonnet-5-5` |

Clients cannot submit arbitrary model IDs or provider credentials. Main Chat,
direct and delegated Tasks, scheduled occurrences and Brief all use the account
mode when accepting new execution. A scheduled plan reads the current mode when
it fires, rather than freezing the mode when the plan is created. Internal Memory
consolidation and audio transcription retain their dedicated server configuration.

Accepted input retains its immutable model snapshot, including idempotent retries.
Changing mode never restarts or changes a running task. An idle conversation
rotates its provider Session before the next input and retains its product history.
When overriding a Saved Agent model, Session creation resets inherited `reasoning`,
`service_tier` and `text` configuration to provider defaults. Instruction-only or
tool-only overrides preserve the Saved Agent's other settings. Explicit creation
rejections (HTTP 400/401/403/404/422) fail the submission, retire its binding and
allow a new user submission; input rejected before any remote Session exists stays
in the owned local history. Timeouts and ambiguous responses still require metadata
reconciliation and must never blindly create a second remote execution.

If the existing conversation still has queued or running work, new input returns
retryable `409 config_upgrade_pending` until that work ends. Brief creation records
the selected model before the remote request; recovery reconciles that same Session
regardless of subsequent preference edits.

## Availability

Power uses `claude-sonnet-5-5`. Deploy the matching Rebyte Agent catalog, adapter,
LiteLLM route and additive model-constraint migration before this Impo change.
Paid-model access and sufficient credits are required for Impo's Rebyte organization.
Verify both modes with `npm run test:model-modes:live` before deployment.
This configuration does not change billing entitlements.

Every profile response carries `mode`, and every client may change it; there is no versioned profile shape.

Run `npm run test:model-modes:live` before release. It verifies both inline execution and changes from a legacy GPT Saved Agent, using
synthetic prompts and deleting only its own Sessions and Agents. Offline validation is `npm run test:model-modes` plus native account/profile and interaction tests. Deploy the additive `user_profiles.mode` column and check before releasing API/Worker, then iOS build 55 and Android 0.1.9.
