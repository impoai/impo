import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { reduceDelivery, projectDelivery, canRetryDelivery, type OutgoingDelivery } from "../src/api/outgoing-delivery.ts";
const fixture = JSON.parse(readFileSync(new URL("../../contracts/outgoing-delivery.v1.json", import.meta.url), "utf8"));
assert.equal(fixture.contract, "agent-outgoing-delivery/v1");
assert.equal(fixture.version, 1);
assert.equal(fixture.lifecycleCases.length, 20);
assert.equal(fixture.projectionCases.length, 10);
assert.deepEqual(fixture.lifecycleCases.map((value: {id: string}) => value.id), ["SEND-C01-preparing-visible", "SEND-C02-start-before-network", "SEND-C03-failure-retained", "SEND-C04-retry-same-intent", "SEND-C05-duplicate-retry-ignored", "SEND-C06-receipt-before-history", "SEND-C07-history-before-receipt", "SEND-C08-persistence-does-not-prove-admission", "SEND-C09-late-failure-after-receipt", "SEND-C10-old-attempt-failure-ignored", "SEND-C11-foreign-identity-ignored", "SEND-C12-same-text-is-not-correlation", "SEND-C13-assistant-is-not-user-echo", "SEND-C14-restore-unconfirmed", "SEND-C15-restore-accepted", "SEND-C16-dismiss-and-ignore-late-failure", "SEND-C17-permanent-failure-not-retried", "SEND-C18-accepted-cannot-retry", "SEND-C19-older-attempt-success-is-definitive", "SEND-C20-legacy-receipt-mapping"]);
assert.deepEqual(fixture.projectionCases.map((value: {id: string}) => value.id), ["SEND-P01-immediate-local", "SEND-P02-failed-local", "SEND-P03-accepted-history-gap", "SEND-P04-echo-replaces-local", "SEND-P05-failed-admission-on-canonical", "SEND-P06-two-identical-messages", "SEND-P07-receipt-replaces-legacy-row", "SEND-P08-run-receipt-mapping", "SEND-P09-another-scope-not-visible", "SEND-P10-assistant-not-correlation"]);
for (const value of fixture.lifecycleCases) test(value.id, () => {
  let state: OutgoingDelivery | null = value.initial;
  for (const event of value.events) state = reduceDelivery(state, event);
  let actual: unknown = null;
  if (state) { const { retryable, ...normalized } = state; actual = { ...normalized, canRetry: canRetryDelivery(state) }; }
  assert.deepEqual(actual, value.expected);
});
for (const value of fixture.projectionCases) test(value.id, () =>
  assert.deepEqual(projectDelivery(value.activeScope, value.outgoing, value.canonical), value.expected));
test("unknown delivery events fail even after dismissal", () => {
  assert.throws(() => reduceDelivery(null, { type: "unknown" } as never));
});
