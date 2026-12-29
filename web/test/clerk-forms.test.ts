import assert from "node:assert/strict";
import test from "node:test";
import { withoutGoogle, withoutPhone } from "../src/clerk-forms";

test("Clerk's own form takes email only while it is on the page", () => {
  const phone_number = { enabled: true, used_for_first_factor: true, first_factors: ["phone_code"] };
  const clerk = { __internal_environment: { userSettings: { attributes: { phone_number } } } };
  const restore = withoutPhone(clerk);
  assert.deepEqual(phone_number, { enabled: false, used_for_first_factor: false, first_factors: ["phone_code"] });
  restore();
  assert.deepEqual(phone_number, { enabled: true, used_for_first_factor: true, first_factors: ["phone_code"] });
  withoutPhone({})();
  withoutPhone({ __internal_environment: null, clerkjs: null })();
});

test("Clerk's own form leaves only Google out while a Chinese sign-in shows it", () => {
  const social = { oauth_apple: { enabled: true }, oauth_google: { enabled: true } };
  const clerk = { __internal_environment: { userSettings: { attributes: {}, social } } };
  const restore = withoutGoogle(clerk);
  assert.deepEqual(social, { oauth_apple: { enabled: true }, oauth_google: { enabled: false } });
  restore();
  assert.deepEqual(social, { oauth_apple: { enabled: true }, oauth_google: { enabled: true } });
  withoutGoogle({})();
  withoutGoogle({ __internal_environment: null })();
});

test("an email account's phone code is not another method", () => {
  const hooks: ((request: unknown, answer?: unknown) => void)[] = [];
  const clerk = { clerkjs: { __internal_onAfterResponse: (hook: (typeof hooks)[number]) => void hooks.push(hook) } };
  withoutPhone(clerk)();
  withoutPhone(clerk)();
  assert.equal(hooks.length, 1);
  const offered = (identifier: string | null, place: (attempt: object) => object) => {
    const attempt = { identifier, supported_first_factors: [{ strategy: "email_code" }, { strategy: "phone_code" }] };
    hooks[0]!({}, { payload: place(attempt) });
    return attempt.supported_first_factors.map((factor) => factor.strategy);
  };
  for (const place of [
    (attempt: object) => ({ response: attempt }),
    (attempt: object) => ({ response: { sign_in: attempt } }),
    (attempt: object) => ({ response: null, client: { sign_in: attempt } }),
    (attempt: object) => ({ response: null, meta: { client: { sign_in: attempt } } }),
  ]) {
    assert.deepEqual(offered("alice@example.com", place), ["email_code"]);
    assert.deepEqual(offered("+14155550100", place), ["email_code", "phone_code"]);
    assert.deepEqual(offered(null, place), ["email_code", "phone_code"]);
  }
  hooks[0]!({});
  hooks[0]!({}, { payload: null });
});
