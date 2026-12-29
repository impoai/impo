import assert from "node:assert/strict";
import test from "node:test";
import { copiedInvite } from "../src/family-join";
import { ApiError, ImpoClient } from "../src/api/client";
import { shortDate } from "../src/family";
import { groupInviteCopy, inviteContact, invitePhone, smsInviteURL, usableGroupCode } from "../src/group-invite";

const code = { value: "KMTQ-7H2C", link: "https://impo.ai/join/KMTQ-7H2C", expiresAt: "2026-12-10T12:00:00Z" };
const renewed = { ...code, value: "EBCD-FG23", link: "https://impo.ai/join/EBCD-FG23" };

test("an invite accepts an email or a valid phone number in the selected country", () => {
  assert.deepEqual(inviteContact(" mei@example.com ", "CN"), { email: "mei@example.com" });
  assert.deepEqual(inviteContact("138 0013 8000", "CN"), { phone: "+8613800138000" });
  assert.deepEqual(inviteContact("+886 912 345 678", "US"), { phone: "+886912345678" });
  assert.equal(inviteContact("1234", "TW"), undefined);
  assert.equal(inviteContact("mei@example", "TW"), undefined);
});

test("an active cached code stays visible during a refresh or a network failure", () => {
  const expiry = Date.parse(code.expiresAt);
  assert.equal(usableGroupCode(code, undefined, expiry - 1), code);
  assert.equal(usableGroupCode(code, new ApiError("Offline"), expiry - 1), code);
  assert.equal(usableGroupCode(renewed, undefined, expiry - 1), renewed);
  assert.equal(usableGroupCode(code, undefined, expiry), undefined);
  assert.equal(usableGroupCode({ ...code, link: renewed.link }, undefined, expiry - 1), undefined);
  assert.equal(usableGroupCode({ ...code, link: "https://example.org/" }, undefined, expiry - 1), undefined);
  assert.equal(usableGroupCode(code, new ApiError("Owner only", 403), expiry - 1), undefined);
});

test("owner code routes carry the active group and return the server's code", async () => {
  const requests: [string, string, RequestInit["body"], string | null][] = [];
  const api = new ImpoClient("person", async () => "token", async (input, init) => {
    const path = String(input);
    requests.push([path, init?.method ?? "GET", init?.body, new Headers(init?.headers).get("Impo-Owner")]);
    if (path.endsWith("/reset")) return Response.json({ code: renewed });
    return Response.json({ code: init?.method === "POST" ? code : null });
  }).forOwner("group");
  assert.equal(await api.groupCode(), null);
  assert.deepEqual(await api.ensureGroupCode(), code);
  assert.deepEqual(await api.resetGroupCode(), renewed);
  assert.deepEqual(requests, [
    ["/api/v1/family/code", "GET", undefined, "group"],
    ["/api/v1/family/code", "POST", "{}", "group"],
    ["/api/v1/family/code/reset", "POST", "{}", "group"],
  ]);
});

test("the server's owner-only error survives the group code wrapper", async () => {
  const api = new ImpoClient("person", async () => "token", async () =>
    Response.json({ error: { code: "family_owner_only" } }, { status: 403 }));
  await assert.rejects(api.ensureGroupCode(), (error: unknown) =>
    error instanceof ApiError && error.status === 403 && error.code === "family_owner_only");
});

test("the same invitation can be delivered as text or copied with a separate code", () => {
  const copy = groupInviteCopy("The Lins", code);
  assert.equal(copy.text, "Download or open Impo\nhttps://impo.ai/join/KMTQ-7H2C\nJoin “The Lins” with code KMTQ-7H2C");
  assert.equal(copy.detail, `Anyone with this code can join until ${shortDate(code.expiresAt)}.`);
  assert.equal(copiedInvite(copy.text), code.value);
  assert.equal(copiedInvite(groupInviteCopy("The Lins", renewed).text), renewed.value);
});

test("an SMS draft contains only the selected number and the encoded invitation", () => {
  const { text } = groupInviteCopy("A & B + #9", code);
  assert.equal(smsInviteURL("iPhone", text), "sms:&body=" + encodeURIComponent(text));
  assert.equal(smsInviteURL("Android", text, "+14155550100"), "sms:+14155550100?body=" + encodeURIComponent(text));
  assert.throws(() => smsInviteURL("Android", text, "••••0100"));
  assert.throws(() => smsInviteURL("Android", text, "+14155550100,+14155550101"));
});

test("a pending invite remembers a phone only for the current group and signed-in session", () => {
  const session = new AbortController();
  invitePhone(session.signal, "a", "member", "+14155550100");
  assert.equal(invitePhone(session.signal, "a", "member"), "+14155550100");
  assert.equal(invitePhone(session.signal, "b", "member"), undefined);
  assert.equal(invitePhone(new AbortController().signal, "a", "member"), undefined);
  session.abort();
  assert.equal(invitePhone(session.signal, "a", "member"), undefined);
});
