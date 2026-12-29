import assert from "node:assert/strict";
import { test } from "node:test";
import { ChinaSmsError, ChinaSmsUnavailable, addChinaPhone, chinaSignInTicket, isChinaMobile, sendChinaSignInCode } from "../src/china-sms";

const answer = (status: number, body: unknown, seen?: (url: string, init: RequestInit) => void): typeof fetch =>
  (async (url: string, init: RequestInit) => {
    seen?.(url, init);
    return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
  }) as typeof fetch;

test("only mainland mobile numbers take the China route", () => {
  assert.equal(isChinaMobile("+8613912345678"), true);
  for (const phone of ["+14155550100", "+8612912345678", "+85291234567", "+861391234567"]) assert.equal(isChinaMobile(phone), false);
});

test("sign-in sends no session and returns the ticket", async () => {
  let seen: [string, RequestInit] | undefined;
  assert.equal(await chinaSignInTicket("+8613912345678", "123456", answer(200, { ticket: "t", created: false }, (url, init) => (seen = [url, init]))), "t");
  assert.equal(seen![0], "/api/v1/sign-in/china-sms/tickets");
  assert.equal((seen![1].headers as Record<string, string>).Authorization, undefined);
  assert.deepEqual(JSON.parse(String(seen![1].body)), { phone: "+8613912345678", code: "123456" });
});

test("adding a phone sends the session token", async () => {
  let auth: string | undefined;
  await addChinaPhone("+8613912345678", "123456", "tok", answer(200, { phone: "+8613912345678" }, (_, init) => (auth = (init.headers as Record<string, string>).Authorization)));
  assert.equal(auth, "Bearer tok");
});

test("a server without China SMS falls back; other refusals carry the server's message", async () => {
  await assert.rejects(sendChinaSignInCode("+8613912345678", answer(503, { error: { code: "china_sms_unavailable", message: "x" } })), ChinaSmsUnavailable);
  await assert.rejects(sendChinaSignInCode("+8613912345678", answer(404, { error: { code: "not_found", message: "x" } })), ChinaSmsUnavailable);
  await assert.rejects(sendChinaSignInCode("+8613912345678", answer(429, { error: { code: "rate_limited", message: "Wait a minute before asking for another code." } })),
    (error: unknown) => error instanceof ChinaSmsError && error.code === "rate_limited" && error.message === "Wait a minute before asking for another code.");
});
